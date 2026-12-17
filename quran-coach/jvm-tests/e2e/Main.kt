import android.content.Context
import com.example.qurancoach.align.WordStatus
import com.example.qurancoach.audio.CHUNK_MS
import com.example.qurancoach.data.*
import com.example.qurancoach.engine.RecitationEngine
import com.example.qurancoach.model.PhonemeModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.asFlow
import kotlin.random.Random

var fails = 0
fun check(n: String, ok: Boolean, extra: String = "") { println((if (ok) "PASS " else "FAIL ") + n + " " + extra); if (!ok) fails++ }

fun audio(vararg parts: Pair<Boolean, Int>): List<FloatArray> { // (speech?, ms)
    val rnd = Random(1); val out = ArrayList<FloatArray>()
    for ((speech, ms) in parts) repeat(ms / CHUNK_MS) { out += FloatArray(1600) { if (speech) (rnd.nextFloat() - 0.5f) * 0.2f else 0f } }
    return out
}

fun run(corpus: Corpus, index: AyahIndex, scripts: List<List<String>>, chunks: List<FloatArray>, surah: Int?, startWord: Int): RecitationEngine.UiState {
    val engine = RecitationEngine(corpus, index, PhonemeModel(scripts))
    val job = Job(); val scope = CoroutineScope(Dispatchers.Default + job)
    engine.start(scope, chunks.asFlow(), surah, startWord)
    runBlocking { job.children.toList().forEach { it.join() } }
    return engine.state.value
}

fun main() {
    val corpus = CorpusLoader.load(Context(), "mini.tsv")
    val index = AyahIndex(corpus.ayat)
    println("loaded ${corpus.ayat.size} ayat, surah1 words=${corpus.surahs[1]!!.words.size}")
    val a1 = corpus.ayat.first { it.surah == 1 && it.ayah == 1 }
    val a2 = corpus.ayat.first { it.surah == 1 && it.ayah == 2 }
    val s1 = corpus.surahs[1]!!
    val sp = true; val si = false

    // A) guided: recite ayah 1 correctly, pause, ayah 2 with one wrong symbol in word 2
    val bad = a2.syms.toMutableList()
    val wordIdx = 2; val symIdx = a2.wordOfSym.indexOfFirst { it == wordIdx }
    bad[symIdx] = "ZZ".substring(0,1)
    val st = run(corpus, index, listOf(a1.syms, bad), audio(si to 500, sp to 3500, si to 1200, sp to 3500, si to 1200), 1, 0)
    val r = st.results
    val f1 = s1.ayahFirstWord[0]; val f2 = s1.ayahFirstWord[1]
    val n1 = f2 - f1
    check("guided: ayah 1 all OK", (f1 until f2).all { r[it].status == WordStatus.OK }, "${(f1 until f2).map { r[it].status }}")
    check("guided: ayah 2 flagged word is WRONG", r[f2 + wordIdx].status == WordStatus.WRONG, "${r[f2 + wordIdx]}")
    check("guided: other ayah-2 words OK", (0 until a2.wordOfSym.max() + 1).filter { it != wordIdx }.all { r[f2 + it].status == WordStatus.OK })
    check("guided: cursor moved to ayah 3 start", st.cursor >= f2 + (a2.wordOfSym.max()) , "cursor=${st.cursor} f2=$f2 words2=${a2.wordOfSym.max()+1}")

    // B) auto: recite surah 2 ayah 3 only -> must detect surah 2 and mark its words
    val b3 = corpus.ayat.first { it.surah == 2 && it.ayah == 3 }
    val st2 = run(corpus, index, listOf(b3.syms), audio(si to 500, sp to 4000, si to 1200), null, 0)
    val s2 = corpus.surahs[2]!!
    val g1 = s2.ayahFirstWord[2]; val g2 = s2.ayahFirstWord[3]
    check("auto: detected surah 2", st2.surah == 2, "surah=${st2.surah} msg='${st2.message}'")
    check("auto: ayah 3 words OK", st2.surah == 2 && (g1 until g2).all { st2.results[it].status == WordStatus.OK }, "${if (st2.surah==2) (g1 until g2).map { st2.results[it].status } else listOf()}")
    val st3 = run(corpus, index, listOf(a1.syms, a1.syms, a2.syms), audio(si to 500, sp to 3500, si to 1200, sp to 3500, si to 1200, sp to 6000, si to 1200), 1, 0)
    check("repeat an ayah then continue", st3.message == "" && st3.cursor >= f2 + a2.wordOfSym.max(), "cursor=${st3.cursor} msg='${st3.message}'")
    println(if (fails == 0) "ALL PASS" else "$fails FAILED")
}
