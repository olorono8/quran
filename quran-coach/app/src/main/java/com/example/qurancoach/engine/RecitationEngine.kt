package com.example.qurancoach.engine

import com.example.qurancoach.align.Evaluation
import com.example.qurancoach.align.Mode
import com.example.qurancoach.align.WordResult
import com.example.qurancoach.align.WordStatus
import com.example.qurancoach.align.WordTracker
import com.example.qurancoach.audio.CHUNK_MS
import com.example.qurancoach.audio.PhraseSegmenter
import com.example.qurancoach.data.AyahIndex
import com.example.qurancoach.data.Corpus
import com.example.qurancoach.data.Surah
import com.example.qurancoach.model.LogMel
import com.example.qurancoach.model.MelInput
import com.example.qurancoach.model.PhonemeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.min

/**
 * Listens, follows the reciter through a surah and produces per-word feedback.
 *  - guided mode: surah + start word given, alignment is anchored at the cursor
 *  - auto mode:   the first phrase is matched against all 6236 ayat to find where the reciter is
 * While a phrase is being spoken the growing buffer is re-decoded every ~500 ms (live highlight);
 * when a pause ends the phrase, the final decode is committed and the cursor moves on.
 */
class RecitationEngine(
    private val corpus: Corpus,
    private val index: AyahIndex,
    private val model: PhonemeModel,
) {
    data class UiState(
        val surah: Int = 1,
        val results: List<WordResult> = emptyList(),
        val cursor: Int = 0,
        val listening: Boolean = false,
        val message: String = "",
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var job: Job? = null
    private var surah: Surah = corpus.surahs.getValue(1)
    private var committed: Array<WordResult> = emptyArray()
    private var cursor = 0
    private var anchored = false
    private var auto = true
    private var mode = Mode.TAJWEED

    private companion object {
        const val WINDOW_WORDS = 120
        const val LIVE_EVERY_MS = 500
        const val MIN_QUALITY = 0.4f
        const val LOOK_BACK = 40
        const val REPEAT_BELOW = 0.8f
        const val REPEAT_GAIN = 0.15f
        const val DETECT_MIN_CONF = 0.6f
        const val DETECT_MIN_MARGIN = 0.05f
    }

    fun start(scope: CoroutineScope, audio: Flow<FloatArray>, surahNo: Int?, startWord: Int = 0, newMode: Mode = Mode.TAJWEED) {
        val previous = job
        stop()
        job = scope.launch(Dispatchers.Default) {
        previous?.join() // never let two sessions share the model and cursor
        mode = newMode
        auto = surahNo == null
        if (surahNo != null) {
            loadSurah(surahNo); cursor = startWord; anchored = true
        } else {
            anchored = false; cursor = 0
        }
        publish(null, if (auto) "Listening… recite any ayah" else "Listening…", listening = true)
            try {
                runLoop(audio) { isActive }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publish(null, "Error: ${e.message}", listening = false)
            }
        }
    }

    fun stop() {
        job?.cancel(); job = null
        _state.update { it.copy(listening = false) }
    }

    private suspend fun runLoop(audio: Flow<FloatArray>, active: () -> Boolean) {
        val fast = mode == Mode.FAST
        val seg = PhraseSegmenter(endSilenceMs = if (fast) 500 else 700)
        val baseMs = if (fast) 300 else LIVE_EVERY_MS
        var everyMs = baseMs
        val mel = LogMel()
        val preRoll = ArrayDeque<FloatArray>() // keep ~300 ms before speech starts so onsets aren't clipped
        var sinceLiveMs = 0
        audio.collect { chunk ->
            when (seg.push(chunk)) {
                PhraseSegmenter.Event.IDLE -> {
                    preRoll.addLast(chunk)
                    if (preRoll.size > 3) preRoll.removeFirst()
                }
                PhraseSegmenter.Event.START -> {
                    mel.reset()
                    preRoll.forEach { mel.append(it) }
                    preRoll.clear()
                    mel.append(chunk)
                    sinceLiveMs = 0
                }
                PhraseSegmenter.Event.SPEECH -> {
                    mel.append(chunk)
                    sinceLiveMs += CHUNK_MS
                    if (sinceLiveMs >= everyMs) {
                        sinceLiveMs = 0
                        val t0 = System.nanoTime()
                        mel.snapshot(final = false)?.let { process(it, false, active) }
                        // slower phones update less often instead of lagging further behind
                        everyMs = maxOf(baseMs, ((System.nanoTime() - t0) / 500_000).toInt())
                    }
                }
                PhraseSegmenter.Event.END -> {
                    mel.append(chunk)
                    mel.snapshot(final = true)?.let { process(it, true, active) }
                    mel.reset()
                }
            }
        }
    }

    private fun process(input: MelInput, final: Boolean, active: () -> Boolean) {
        val heard = model.hear(input)
        if (!active()) return // stopped while the model was running
        if (heard.symbols.size < 3) return

        if (!anchored && !detect(heard)) {
            publish(null, "Listening… identifying the ayah", listening = true)
            return
        }
        if (cursor >= surah.words.size) return
        // Only compare as much text as could have been said: much less work per update.
        fun at(start: Int): Evaluation {
            var end = start
            var n = 0
            while (end < min(start + WINDOW_WORDS, surah.words.size) && n < heard.symbols.size * 2 + 30) n += surah.words[end++].syms.size
            return WordTracker.evaluate(heard, surah.words.subList(start, end), final, mode = mode)
        }
        var ev = at(cursor)
        var from = cursor
        // Learners repeat and go back: if the cursor fits badly, try earlier starting words.
        if (ev.quality < REPEAT_BELOW) {
            for (s in cursor - 1 downTo maxOf(0, cursor - LOOK_BACK)) {
                val other = at(s)
                if (other.quality > ev.quality + REPEAT_GAIN) { ev = other; from = s }
            }
        }

        if (!final) {
            publish(ev, "", listening = true, from = from)
            return
        }
        if (ev.reached < 0 || ev.quality < MIN_QUALITY) {
            if (auto) anchored = false
            publish(
                null,
                if (auto) "Couldn't follow that. Listening for the ayah again…"
                else "That didn't match from the marked word. Recite from the highlighted position.",
                listening = true,
            )
            return
        }
        for (i in 0..ev.reached) committed[from + i] = ev.words[i]
        cursor = from + ev.reached + 1
        if (cursor >= surah.words.size) {
            publish(null, "End of surah", listening = true)
            cursor = surah.words.size - 1
        } else {
            publish(null, "", listening = true)
        }
    }

    /** Auto mode: lock onto an ayah only when the best match is clear (repeated refrains stay ambiguous). */
    private fun detect(heard: PhonemeModel.Heard): Boolean {
        val hits = index.search(heard.symbols)
        val best = hits.firstOrNull() ?: return false
        val second = hits.getOrNull(1)?.confidence ?: 0f
        if (best.confidence < DETECT_MIN_CONF || best.confidence - second < DETECT_MIN_MARGIN) return false
        if (best.ayah.surah != surah.number || committed.isEmpty()) loadSurah(best.ayah.surah)
        cursor = best.ayah.firstWord + best.startWord
        anchored = true
        return true
    }

    private fun loadSurah(no: Int) {
        surah = corpus.surahs.getValue(no)
        committed = Array(surah.words.size) { WordResult(WordStatus.PENDING) }
    }

    private fun publish(ev: Evaluation?, msg: String, listening: Boolean, from: Int = cursor) {
        val res = committed.toMutableList()
        if (ev != null) {
            ev.words.forEachIndexed { i, w ->
                if (w.status != WordStatus.PENDING && from + i < res.size) res[from + i] = w
            }
        }
        val shown = if (ev != null && ev.reached >= 0) from + ev.reached else cursor
        _state.value = UiState(surah.number, res, shown, listening, msg)
    }
}
