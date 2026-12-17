import com.example.qurancoach.align.*
import com.example.qurancoach.data.RefWord
import com.example.qurancoach.model.LogMel
import com.example.qurancoach.model.PhonemeModel.Heard
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun heard(s: List<String>) = Heard(s, FloatArray(s.size) { 0.95f }, FloatArray(s.size) { it * 0.05f })
val A = "\u0627"
fun w(text: String, vararg s: String) = RefWord(text, s.toList())
var fails = 0
fun check(name: String, ok: Boolean, extra: String = "") { println((if (ok) "PASS " else "FAIL ") + name + " " + extra); if (!ok) fails++ }

fun main() {
    // ---------- LogMel vs numpy/librosa ----------
    val raw = ByteBuffer.wrap(File("sig.f32").readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    val sig = FloatArray(raw.remaining()).also { raw.get(it) }
    val lm = LogMel()
    var pos = 0
    var midChecked = false
    while (pos < sig.size) {
        val end = minOf(pos + 1600, sig.size)
        lm.append(sig.copyOfRange(pos, end)); pos = end
        if (!midChecked && pos > 8000) { lm.snapshot(false); midChecked = true }  // live snapshot must not corrupt state
    }
    val out = lm.snapshot(true)!!
    val ref = ByteBuffer.wrap(File("ref_mel.f32").readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    val refArr = FloatArray(ref.remaining()).also { ref.get(it) }
    check("LogMel frame count", out.frames * 80 == refArr.size, "kotlin=${out.frames} ref=${refArr.size / 80}")
    if (out.data.size == refArr.size) {
        var maxd = 0f; var sum = 0.0
        for (i in refArr.indices) { val d = kotlin.math.abs(out.data[i] - refArr[i]); if (d > maxd) maxd = d; sum += d }
        check("LogMel max abs diff < 1e-3", maxd < 1e-3f, "max=$maxd mean=${sum / refArr.size}")
    }

    // ---------- Align / WordTracker ----------
    val win = listOf(
        w("w0", "b", "i", "s"),
        w("w1", "m", A, A, A, A, "n"),
        w("w2", "r", "a", "h", "m"),
        w("w3", "q", "ul"),
    )
    val flat = win.flatMap { it.syms }

    var ev = WordTracker.evaluate(heard(flat), win, final = true)
    check("perfect -> all OK", ev.words.all { it.status == WordStatus.OK } && ev.reached == 3, "${ev.words.map { it.status }} q=${ev.quality}")

    val shortMadd = flat.toMutableList().also { it.removeAt(4); it.removeAt(4) } // drop 2 alifs from w1
    ev = WordTracker.evaluate(heard(shortMadd), win, true)
    check("short madd -> REVIEW + remark", ev.words[1].status == WordStatus.REVIEW && ev.words[1].remarks.any { it.text.startsWith("Madd too short") }, "${ev.words[1]}")

    val sub = flat.toMutableList().also { it[10] = "z" } // letter in w2
    ev = WordTracker.evaluate(heard(sub), win, true)
    check("wrong letter -> WRONG", ev.words[2].status == WordStatus.WRONG, "${ev.words[2]}")

    val skip = flat.filterIndexed { i, _ -> i !in 3..8 } // whole w1 skipped
    ev = WordTracker.evaluate(heard(skip), win, true)
    check("skipped word -> MISSED", ev.words[1].status == WordStatus.MISSED, "${ev.words.map { it.status }}")

    ev = WordTracker.evaluate(heard(flat.take(9)), win, final = false) // spoke w0,w1 fully, nothing of w2 yet
    check("live: last word ACTIVE, earlier judged, later PENDING",
        ev.words[0].status == WordStatus.OK && ev.words[1].status == WordStatus.ACTIVE && ev.words[2].status == WordStatus.PENDING, "${ev.words.map { it.status }}")

    ev = WordTracker.evaluate(heard(flat.take(9)), win, final = true)
    check("final: words reached are judged OK, rest pending", ev.words[1].status == WordStatus.OK && ev.words[2].status == WordStatus.PENDING && ev.reached == 1, "${ev.words.map { it.status }}")

    val al = Align.run(listOf("b", "i", "s"), listOf("a", "b", "i", "s", "q"), freeRefStart = true, freeRefEnd = true)
    check("local alignment finds substring", al.refStart == 1 && al.refEnd == 4 && al.cost == 0, "start=${al.refStart} end=${al.refEnd} cost=${al.cost}")
    val al2 = Align.run(emptyList(), flat, false, true)
    check("empty heard", al2.refEnd == 0 && al2.cost == 0)

    // spurious trailing sound after a perfect phrase (low prob) must not condemn the next word
    val noisy = Heard(flat + listOf("z"), FloatArray(flat.size + 1) { if (it == flat.size) 0.2f else 0.95f }, FloatArray(flat.size + 1) { it * 0.05f })
    val win2 = win + listOf(w("w4", "k", "a"))
    ev = WordTracker.evaluate(noisy, win2, true)
    check("trailing unsure noise does not flag next word", ev.words[4].status == WordStatus.PENDING, "${ev.words.map { it.status }}")
    println("INFO trailing noise: " + ev.words.map { it.status } + " " + ev.words.last())
    // ikhfa: expected noon-ikhfa, heard plain noon
    val ikh = listOf(w("x", "a", "\u06BA", "\u06BA", "\u06BA", "t"))
    ev = WordTracker.evaluate(heard(listOf("a", "\u0646", "\u0646", "\u0646", "t")), ikh, true)
    println("INFO ikhfa: " + ev.words[0])
    check("ikhfa noon -> REVIEW", ev.words[0].status == WordStatus.REVIEW)
    // ghunnah too short (3 expected, 2 heard)
    ev = WordTracker.evaluate(heard(listOf("a", "\u06BA", "\u06BA", "t")), ikh, true)
    check("ghunnah short remark", ev.words[0].remarks.any { it.text.startsWith("Ghunnah too short") }, "${ev.words[0]}")
    // qalqalah missing
    val q = listOf(w("y", "a", "\u0687", "b"))
    ev = WordTracker.evaluate(heard(listOf("a", "b")), q, true)
    check("qalqalah missing -> REVIEW", ev.words[0].status == WordStatus.REVIEW, "${ev.words[0]}")

    // skip a short word (2 symbols) and a long word at the start; two consecutive skipped words
    val skipShort = flat.filterIndexed { i, _ -> i !in 13..14 }  // w3 (2 syms) missing at the end of ref
    ev = WordTracker.evaluate(heard(skipShort), win, true)
    println("INFO skip last short word: " + ev.words.map { it.status })
    // two consecutive skipped words, followed by a realistic-length continuation (the tiny 2-symbol tail is inherently ambiguous)
    val win3 = listOf(w("w0", "b", "i", "s"), w("w1", "m", A, A, A, A, "n"), w("w2", "r", "a", "h", "m"),
                      w("w3", "q", "ul", "k", "a", "t", "i", "l", "n", "d", "e", "f"))
    val flat3 = win3.flatMap { it.syms }
    val skipTwo = flat3.filterIndexed { i, _ -> i !in 3..12 }
    ev = WordTracker.evaluate(heard(skipTwo), win3, true)
    check("two skipped words (long tail)", ev.words[1].status == WordStatus.MISSED && ev.words[2].status == WordStatus.MISSED && ev.words[3].status == WordStatus.OK, "${ev.words.map { it.status }}")
    // a badly mispronounced long word must stay WRONG, not become MISSED
    val bad = flat.toMutableList().also { for (k in 3..8) it[k] = "z" }
    ev = WordTracker.evaluate(heard(bad), win, true)
    check("garbled word is not MISSED", ev.words[1].status == WordStatus.WRONG && ev.words[2].status == WordStatus.OK, "${ev.words.map { it.status }}")
    fun st(ref: RefWord, s: String) = WordTracker.evaluate(heard(s.map { "$it" }), listOf(ref), true).words[0].status
    check("dropped long vowel is WRONG", st(w("m", "m", "a", A, A, "l", "i", "k"), "malik") == WordStatus.WRONG)
    check("extra consonant is WRONG", st(w("m", "m", "a", "l", "i", "k"), "malikb") == WordStatus.WRONG)
    val end = RefWord("e", "r\u0627\u0627\u0627\u0627n".map { "$it" }, endsAyah = true)
    check("'arid with 2 counts is OK", st(end, "r\u0627\u0627n") == WordStatus.OK)
    check("'arid with 1 count is flagged", st(end, "r\u0627n") == WordStatus.REVIEW)
    check("self-repetition is not an error", st(w("s", "q", "a", "l", "u"), "qalqalu") == WordStatus.OK)
    fun both(name: String, ref: String, said: String, tajweed: WordStatus, fast: WordStatus) {
        fun go(m: Mode) = WordTracker.evaluate(heard(said.map { "$it" }), listOf(RefWord("t", ref.map { "$it" })), true, mode = m).words[0]
        val a = go(Mode.TAJWEED); val b = go(Mode.FAST)
        check("modes: $name", a.status == tajweed && b.status == fast, "${a.status}/${b.status} ${a.remarks.map { it.text }}")
    }
    val ok = WordStatus.OK; val rv = WordStatus.REVIEW; val no = WordStatus.WRONG
    both("short madd", "قَاااالَ", "قَاالَ", rv, ok)
    both("no ikhfa", "مِںںںقَ", "مِنقَ", rv, ok)
    both("no qalqalah", "قَبڇلِ", "قَبلِ", rv, ok)
    both("makhraj ha/haa", "حَمدُ", "هَمدُ", no, ok)
    both("wrong harakah", "قَبلِ", "قُبلِ", no, no)
    both("wrong letter", "قَبلِ", "قَمَلِ", no, no)
    println(if (fails == 0) "ALL PASS" else "$fails FAILED")
}
