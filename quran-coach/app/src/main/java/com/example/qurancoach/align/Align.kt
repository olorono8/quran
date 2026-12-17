package com.example.qurancoach.align

import com.example.qurancoach.data.RefWord
import com.example.qurancoach.model.PhonemeModel.Heard

enum class Op { MATCH, SUB, DEL, INS }

/** ref = index into reference symbols (-1 for INS); heard = index into heard symbols (-1 for DEL). */
data class Step(val op: Op, val ref: Int, val heard: Int)

class Alignment(val steps: List<Step>, val cost: Int, val refStart: Int, val refEnd: Int)

object Align {
    /** Cost of skipping a whole (4+ symbol) word; cheaper than deleting it symbol by symbol. */
    const val SKIP_COST = 3

    /**
     * Unit-cost edit alignment of [heard] against [ref], optionally with free reference start / end.
     * [wordStarts] (ref indices where words begin) enables the whole-word skip move, without it a long
     * skipped word costs more than explaining the next words' letters as substitutions.
     */
    fun run(
        heard: List<String>,
        ref: List<String>,
        freeRefStart: Boolean,
        freeRefEnd: Boolean,
        wordStarts: IntArray? = null,
    ): Alignment {
        val h = heard.size
        val r = ref.size
        // skipStart[j] = start index of the skippable word that ends at j, else -1
        val skipStart = IntArray(r + 1) { -1 }
        if (wordStarts != null) {
            for (k in wordStarts.indices) {
                val st = wordStarts[k]
                val en = if (k + 1 < wordStarts.size) wordStarts[k + 1] else r
                if (en - st > SKIP_COST) skipStart[en] = st
            }
        }
        val dp = Array(h + 1) { IntArray(r + 1) }
        for (j in 0..r) {
            dp[0][j] = if (freeRefStart) 0 else j
            if (j > 0 && skipStart[j] >= 0) dp[0][j] = minOf(dp[0][j], dp[0][skipStart[j]] + SKIP_COST)
        }
        for (i in 1..h) dp[i][0] = i
        for (i in 1..h) for (j in 1..r) {
            val sub = dp[i - 1][j - 1] + if (heard[i - 1] == ref[j - 1]) 0 else 1
            var best = minOf(sub, dp[i - 1][j] + 1, dp[i][j - 1] + 1)
            if (skipStart[j] >= 0) best = minOf(best, dp[i][skipStart[j]] + SKIP_COST)
            dp[i][j] = best
        }
        // Free end: cheapest end position. On ties prefer the LONGER reference span.
        var endJ = if (freeRefEnd) (0..r).minWithOrNull(compareBy({ dp[h][it] }, { -it }))!! else r

        // If the last sound heard is the last sound of that word, the word was finished (e.g. short final madd).
        if (freeRefEnd && wordStarts != null && h > 0 && endJ > 0) {
            val wordEnd = wordStarts.firstOrNull { it >= endJ } ?: r
            if (heard[h - 1] == ref[wordEnd - 1] && dp[h][wordEnd] <= dp[h][endJ] + 2) endJ = wordEnd
        }

        var i = h
        var j = endJ
        val steps = ArrayList<Step>()
        while (i > 0 || (j > 0 && !freeRefStart)) {
            val diag = if (i > 0 && j > 0) dp[i - 1][j - 1] + (if (heard[i - 1] == ref[j - 1]) 0 else 1) else Int.MAX_VALUE
            when {
                i > 0 && j > 0 && dp[i][j] == diag -> {
                    steps += Step(if (heard[i - 1] == ref[j - 1]) Op.MATCH else Op.SUB, j - 1, i - 1); i--; j--
                }
                i > 0 && dp[i][j] == dp[i - 1][j] + 1 -> { steps += Step(Op.INS, -1, i - 1); i-- }
                j > 0 && skipStart[j] >= 0 && dp[i][j] == dp[i][skipStart[j]] + SKIP_COST -> {
                    for (k in j - 1 downTo skipStart[j]) steps += Step(Op.DEL, k, -1)
                    j = skipStart[j]
                }
                else -> { steps += Step(Op.DEL, j - 1, -1); j-- }
            }
        }
        steps.reverse()
        return Alignment(steps, dp[h][endJ], j, endJ)
    }
}

enum class WordStatus { PENDING, ACTIVE, OK, REVIEW, WRONG, MISSED }
data class Remark(val text: String, val atSec: Float? = null)
data class WordResult(val status: WordStatus, val remarks: List<Remark> = emptyList())

/** reached = index (in the window) of the last word the reciter got to, -1 if none. */
class Evaluation(val words: List<WordResult>, val reached: Int, val quality: Float)

/**
 * Starter "rule engine": compares heard phoneme symbols with the expected ones per word and names
 * the difference (madd length, ghunnah length, ikhfa', qalqalah, wrong letter / vowel).
 * It is deliberately simple. The reference implementation (HisnLabs imam.py) also times 4-vs-6
 * madds, handles waqf, Warsh, etc.; port or call it for production use.
 */
/** TAJWEED = teacher (tajweed + makharij). FAST = words, letters and harakat only. */
enum class Mode { TAJWEED, FAST }

object WordTracker {
    private const val ALIF = "\u0627"
    private const val WAW_MADD = "\u06E5"
    private const val YAA_MADD = "\u06E6"
    private const val NOON = "\u0646"
    private const val MEEM = "\u0645"
    private const val NOON_IKHFA = "\u06BA"
    private const val MEEM_IKHFA = "\u06FE" // iqlab / meem ikhfa'
    private const val QALQALA = "\u0687"
    private const val SAKT = "\u06DC"

    private val MADD = setOf(ALIF, WAW_MADD, YAA_MADD)
    private val GHUNNA = setOf(NOON, MEEM, NOON_IKHFA, MEEM_IKHFA)
    private val TAJWEED = MADD + setOf(NOON_IKHFA, MEEM_IKHFA, QALQALA, SAKT)

    /**
     * @param window reference words starting at the reciter's current position
     * @param final  true once the phrase has ended; false while still speaking (the word being
     *               spoken is then shown as ACTIVE instead of being judged)
     */
    fun evaluate(heard: Heard, window: List<RefWord>, final: Boolean, minProb: Float = 0.5f, mode: Mode = Mode.TAJWEED): Evaluation {
        if (mode == Mode.FAST) {
            val k = plain(heard.symbols)
            val h = Heard(k.map { norm(heard.symbols[it]) }, FloatArray(k.size) { heard.probs[k[it]] }, FloatArray(k.size) { heard.times[k[it]] })
            val w = window.map { r -> RefWord(r.text, plain(r.syms).map { norm(r.syms[it]) }, r.endsAyah) }
            return core(h, w, final, minProb, true)
        }
        return core(heard, window, final, minProb, false)
    }

    private fun norm(s: String) = if (s == NOON_IKHFA) NOON else s

    /** Indices to keep so that madd / ghunnah length, qalqalah and sakt no longer matter. */
    private fun plain(s: List<String>): List<Int> {
        val out = ArrayList<Int>()
        var run = 0
        var prev = ""
        s.forEachIndexed { i, raw ->
            val x = norm(raw)
            if (x != QALQALA && x != SAKT) {
                run = if (x == prev) run + 1 else 1
                prev = x
                if (run <= if (x in MADD || x in GHUNNA) 1 else 2) out += i
            }
        }
        return out
    }

    private fun core(heard: Heard, window: List<RefWord>, final: Boolean, minProb: Float, fast: Boolean): Evaluation {
        val ref = ArrayList<String>()
        val wordOf = ArrayList<Int>()
        val wordLen = IntArray(window.size)
        window.forEachIndexed { w, rw -> wordLen[w] = rw.syms.size; for (s in rw.syms) { ref += s; wordOf += w } }

        val starts = IntArray(window.size)
        var acc = 0
        window.forEachIndexed { w, rw -> starts[w] = acc; acc += rw.syms.size }
        val al = Align.run(heard.symbols, ref, freeRefStart = false, freeRefEnd = true, wordStarts = starts)
        val quality = 1f - al.cost.toFloat() / maxOf(heard.symbols.size, 1)

        // Ignore unsure noise at the very end (breath, start of the next word): it must not make the
        // next, unspoken word look "reached" and wrong.
        var steps: List<Step> = al.steps
        while (steps.isNotEmpty()) {
            val last = steps.last()
            val noise = (last.op == Op.SUB || last.op == Op.INS) && heard.probs[last.heard] < minProb
            if (!noise) break
            steps = steps.dropLast(1)
        }
        val lastRef = steps.lastOrNull { it.ref >= 0 }?.ref ?: -1
        if (lastRef < 0) return Evaluation(List(window.size) { WordResult(WordStatus.PENDING) }, -1, quality)

        val lastWord = wordOf[lastRef]
        val judgeUpTo = if (final) lastWord else lastWord - 1

        val perWord = Array(window.size) { ArrayList<Step>() }
        var cur = 0
        for (st in steps) {
            if (st.ref >= 0) cur = wordOf[st.ref]
            if (cur <= lastWord) perWord[cur] += st
        }
        val results = List(window.size) { w ->
            when {
                w > lastWord -> WordResult(WordStatus.PENDING)
                w > judgeUpTo -> WordResult(WordStatus.ACTIVE)
                fast -> judgeFast(window[w], perWord[w], ref, heard)
                else -> judge(window[w], perWord[w], ref, heard, minProb)
            }
        }
        return Evaluation(results, lastWord, quality)
    }

    private fun judge(word: RefWord, steps: List<Step>, ref: List<String>, h: Heard, minProb: Float): WordResult {
        val wordLen = word.syms.size
        if (steps.all { it.op == Op.MATCH }) return WordResult(WordStatus.OK)
        if (wordLen > 0 && steps.count { it.op == Op.DEL } == wordLen) {
            return WordResult(WordStatus.MISSED, listOf(Remark("Word skipped")))
        }
        fun rs(s: Step) = if (s.ref >= 0) ref[s.ref] else null
        fun hs(s: Step) = if (s.heard >= 0) h.symbols[s.heard] else null
        fun timeOf(s: Step) = if (s.heard >= 0) h.times[s.heard] else null

        val remarks = ArrayList<Remark>()
        val used = BooleanArray(steps.size)

        var hard = false
        // 1) Length of madd / ghunnah runs (the model writes one symbol per count).
        for (sym in MADD + GHUNNA) {
            fun touches(s: Step) = s.op != Op.SUB && (rs(s) == sym || hs(s) == sym)
            var i = 0
            while (i < steps.size) {
                if (!touches(steps[i])) { i++; continue }
                var j = i
                var nRef = 0
                var nHeard = 0
                while (j < steps.size && touches(steps[j])) {
                    if (rs(steps[j]) == sym) nRef++
                    if (hs(steps[j]) == sym) nHeard++
                    j++
                }
                if (sym in MADD || nRef >= 2) {
                    for (k in i until j) used[k] = true
                    if (nRef != nHeard && !(sym in MADD && arid(word, sym, nRef, nHeard))) {
                        if (nHeard == 0 && steps.none { it.op == Op.SUB && rs(it) == sym }) hard = true // the sound is gone entirely, not just short
                        val what = if (sym in MADD) "Madd" else "Ghunnah"
                        val dir = if (nHeard < nRef) "too short" else "too long"
                        val at = (i until j).firstNotNullOfOrNull { timeOf(steps[it]) }
                        remarks += Remark("$what $dir: heard about $nHeard counts, expected $nRef", at)
                    }
                }
                i = j
            }
        }

        // 2) Everything else.
        for (i in repeated(steps, h)) used[i] = true
        for ((i, s) in steps.withIndex()) {
            if (used[i] || s.op == Op.MATCH) continue
            val r = rs(s)
            val x = hs(s)
            val p = if (s.heard >= 0) h.probs[s.heard] else 1f
            when (s.op) {
                Op.INS -> {
                    // a vowel after the last sound of an ayah = reading on without stopping (wasl)
                    val wasl = word.endsAyah && x!! in VOWELS && steps.drop(i + 1).none { it.ref >= 0 }
                    if (p >= minProb && !wasl) {
                        remarks += Remark("Extra sound: ${show(x!!)}", timeOf(s))
                        if (p >= SURE && x !in TAJWEED && x !in GHUNNA) hard = true
                    }
                }
                Op.DEL -> {
                    remarks += Remark(describeMissing(r!!))
                    if (r !in TAJWEED) hard = true
                }
                Op.SUB -> {
                    val unsure = p < minProb
                    remarks += Remark((if (unsure) "Unsure: " else "") + describeSub(r!!, x!!) + makhraj(r, x), timeOf(s))
                    if (!unsure && !softPair(r, x)) hard = true
                }
                Op.MATCH -> {}
            }
        }
        val status = when {
            hard -> WordStatus.WRONG
            remarks.isNotEmpty() -> WordStatus.REVIEW
            else -> WordStatus.OK
        }
        return WordResult(status, remarks)
    }

    private const val SURE = 0.8f
    private val IDGHAM = setOf("ي", "و", "م", "ل", "ر", "ن")
    /** Letters that differ mainly in makhraj or heaviness: not reported in FAST mode. */
    private val NEAR = listOf("حه", "عء", "قك", "صس", "طت", "ضدظ", "ذزظ", "ثس")

    private val MAKHRAJ: Map<String, String> = listOf(
        "ءه" to "deepest part of the throat", "عح" to "middle of the throat", "غخ" to "top of the throat",
        "ق" to "back of the tongue against the soft palate", "ك" to "back of the tongue, a little forward of qaf",
        "جشي" to "middle of the tongue against the palate", "ض" to "side of the tongue against the upper molars",
        "ل" to "edge of the tongue against the front gums", "ن" to "tongue tip on the gum, just below lam",
        "ر" to "tongue tip and its top, near noon", "طدت" to "tongue tip against the roots of the upper front teeth",
        "صسز" to "tongue tip near the lower front teeth", "ظذث" to "tongue tip on the edges of the upper front teeth",
        "ف" to "inner lower lip on the upper front teeth", "بمو" to "the two lips",
    ).flatMap { (letters, place) -> letters.map { it.toString() to place } }.toMap()

    private fun makhraj(r: String, x: String): String {
        val a = MAKHRAJ[r] ?: return ""
        if (x !in MAKHRAJ) return ""
        return ". Makhraj of $r: $a" + if (MAKHRAJ[x] == a) " (same place as $x, check the letter's quality)" else ""
    }

    private fun judgeFast(word: RefWord, steps: List<Step>, ref: List<String>, h: Heard): WordResult {
        if (word.syms.isNotEmpty() && steps.count { it.op == Op.DEL } == word.syms.size) {
            return WordResult(WordStatus.MISSED, listOf(Remark("Word skipped")))
        }
        val again = repeated(steps, h)
        val remarks = ArrayList<Remark>()
        for ((i, s) in steps.withIndex()) {
            if (s.op == Op.MATCH || i in again) continue
            val r = if (s.ref >= 0) ref[s.ref] else ""
            val x = if (s.heard >= 0) h.symbols[s.heard] else ""
            val p = if (s.heard >= 0) h.probs[s.heard] else 1f
            val text = when (s.op) {
                Op.SUB -> if (p < 0.7f || softPair(r, x) || NEAR.any { r in it && x in it }) null
                          else "Expected ${show(r)}, heard ${show(x)}"
                Op.INS -> {
                    val idgham = x == NOON && h.symbols.getOrNull(s.heard + 1) in IDGHAM
                    val wasl = word.endsAyah && (x in VOWELS || x == NOON) && steps.drop(i + 1).none { it.ref >= 0 }
                    if (p < SURE || idgham || wasl) null else "Extra sound: ${show(x)}"
                }
                else -> if (r in IDGHAM && s.ref > 0 && ref[s.ref - 1] == r) null else "Missing ${show(r)}"
            }
            if (text != null) remarks += Remark(text, if (s.heard >= 0) h.times[s.heard] else null)
        }
        return WordResult(if (remarks.isEmpty()) WordStatus.OK else WordStatus.WRONG, remarks)
    }
    private val VOWELS = setOf("\u064E", "\u064F", "\u0650")

    private fun softPair(r: String, x: String): Boolean {
        val p = setOf(r, x)
        return QALQALA in p || SAKT in p || p == setOf(NOON_IKHFA, NOON) ||
            p == setOf(MEEM_IKHFA, MEEM) || p == setOf(MEEM_IKHFA, NOON)
    }

    /** Madd before the final letter of an ayah ('arid lil-sukun): 2, 4 or 6 counts are all valid. */
    private fun arid(w: RefWord, sym: String, nRef: Int, nHeard: Int): Boolean {
        if (!w.endsAyah || nRef < 3 || nHeard !in 2..4) return false
        val tail = w.syms.drop(w.syms.lastIndexOf(sym) + 1).filter { it != QALQALA }
        return tail.size == 1 && tail[0] != "\u0621" // a hamza here means muttasil, which is obligatory
    }

    /** Indices of inserted steps that just say the neighbouring sounds again (self-repetition). */
    private fun repeated(steps: List<Step>, h: Heard): Set<Int> {
        val out = HashSet<Int>()
        var i = 0
        while (i < steps.size) {
            var j = i
            while (j < steps.size && steps[j].op == Op.INS) j++
            val n = j - i
            if (n >= 3) {
                val a = steps[i].heard
                val run = h.symbols.subList(a, a + n)
                val before = a >= n && h.symbols.subList(a - n, a) == run
                val after = a + 2 * n <= h.symbols.size && h.symbols.subList(a + n, a + 2 * n) == run
                if (before || after) out += (i until j)
            }
            i = maxOf(j, i + 1)
        }
        return out
    }

    private fun show(s: String) = when (s) {
        "\u064E" -> "fatha"
        "\u064F" -> "damma"
        "\u0650" -> "kasra"
        NOON_IKHFA -> "ikhfa' noon"
        MEEM_IKHFA -> "ikhfa'/iqlab meem"
        QALQALA -> "qalqalah"
        SAKT -> "sakt"
        else -> s
    }

    private fun describeSub(r: String, x: String) = when {
        r == NOON_IKHFA && x == NOON -> "Ikhfa': the noon was pronounced clearly; hide it with ghunnah"
        r == MEEM_IKHFA -> "Iqlab / meem ikhfa' not applied (heard ${show(x)})"
        r == QALQALA -> "Qalqalah missing (heard ${show(x)})"
        else -> "Expected ${show(r)}, heard ${show(x)}"
    }

    private fun describeMissing(r: String) = when (r) {
        QALQALA -> "Qalqalah (echo) missing"
        NOON_IKHFA, MEEM_IKHFA -> "Ikhfa' / iqlab sound missing"
        else -> "Missing ${show(r)}"
    }
}
