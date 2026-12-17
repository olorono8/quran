package com.example.qurancoach.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

const val SAMPLE_RATE = 16_000
const val CHUNK_MS = 100

/** Emits 100 ms chunks of 16 kHz mono PCM as floats in [-1, 1]. Needs RECORD_AUDIO permission. */
class AudioCapture {
    @SuppressLint("MissingPermission")
    fun chunks(): Flow<FloatArray> = callbackFlow {
        val chunk = SAMPLE_RATE * CHUNK_MS / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        // VOICE_RECOGNITION avoids most voice-call DSP. Try UNPROCESSED if the device supports it:
        // noise suppression can eat ghunnah / madd energy.
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, chunk * 2 * 4),
        )
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialise" }
        rec.startRecording()
        val reader = launch(Dispatchers.IO) {
            val pcm = ShortArray(chunk)
            while (isActive) {
                var got = 0
                while (got < chunk && isActive) {
                    val n = rec.read(pcm, got, chunk - got)
                    if (n < 0) {
                        close(IllegalStateException("AudioRecord error $n"))
                        return@launch
                    }
                    got += n
                }
                if (got == chunk) trySend(FloatArray(chunk) { pcm[it] / 32768f })
            }
        }
        reader.invokeOnCompletion { rec.release() } // only after read() has returned
        awaitClose { reader.cancel(); rec.stop() }
    }.buffer(Channel.UNLIMITED) // never drop audio while the model is busy
}

/**
 * Placeholder energy VAD that cuts the stream into phrases at pauses.
 * Replace with a Quran-aware segmenter later (generic VADs can mis-handle long madd / sakt pauses).
 */
class PhraseSegmenter(
    private val minRms: Float = 0.006f,
    private val endSilenceMs: Int = 700,
    private val maxPhraseMs: Int = 28_000, // model limit is 30 s
) {
    enum class Event { IDLE, START, SPEECH, END }

    private var inSpeech = false
    private var silenceMs = 0
    private var phraseMs = 0
    private var floor = 0.003f // background noise estimate: drops at once, rises slowly

    fun push(chunk: FloatArray): Event {
        val ms = chunk.size * 1000 / SAMPLE_RATE
        var acc = 0.0
        for (x in chunk) acc += x * x
        val rms = sqrt(acc / chunk.size).toFloat()
        floor = if (rms < floor) rms else floor * 1.01f + 0.00001f
        val voiced = rms > (floor * 3f).coerceIn(minRms, 0.05f)
        if (!inSpeech) {
            if (!voiced) return Event.IDLE
            inSpeech = true; silenceMs = 0; phraseMs = ms
            return Event.START
        }
        phraseMs += ms
        silenceMs = if (voiced) 0 else silenceMs + ms
        if (silenceMs >= (if (phraseMs > 15_000) 300 else endSilenceMs) || phraseMs >= maxPhraseMs) {
            inSpeech = false
            return Event.END
        }
        return Event.SPEECH
    }
}
