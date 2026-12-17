package com.example.qurancoach.align

import com.example.qurancoach.data.RefWord
import com.example.qurancoach.model.PhonemeModel.Heard

enum class Op { MATCH, SUB, DEL, INS }

/** ref = index into reference symbols (-1 for INS); heard = index into heard symbols (-1 for DEL). */
data class Step(val op: Op, val ref: Int, val heard: Int)

class Alignment(val steps: List<Step>, val cost: Int, val refStart: Int, val refEnd: Int)

object Align {
    /** Unit-cost edit alignment of [heard] against [ref], optionally with free reference start / end. */
    fun run(heard: List<String>, ref: List<String>, freeRefStart: Boolean, freeRefEnd: Boolean): Alignment {
        val h = heard.size
        val r = ref.size
        val dp = Array(h + 1) { IntArray(r + 1) }
        for (j in 0..r) dp[0][j] = if (freeRefStart) 0 else j
        for (i in 1..h) dp[i][0] = i
        for (i in 1..h) for (j in 1..r) {
            val sub = dp[i - 1][j - 1] + if (heard[i - 1] == ref[j - 1]) 0 else 1
            dp[i][j] = minOf(sub, dp[i - 1][j] + 1, dp[i][j - 1] + 1)
        }
        val endJ = if (freeRefEnd) (0..r).minByOrNull { dp[h][it] }!! else r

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
    fun evaluate(heard: Heard, window: List<RefWord>, final: Boolean, minProb: Float = 0.5f): Evaluation {
        val ref = ArrayList<String>()
        val wordOf = ArrayList<Int>()
        val wordLen = IntArray(window.size)
        window.forEachIndexed { w, rw -> wordLen[w] = rw.syms.size; for (s in rw.syms) { ref += s; wordOf += w } }

        val al = Align.run(heard.symbols, ref, freeRefStart = false, freeRefEnd = true)
        val quality = 1f - al.cost.toFloat() / maxOf(heard.symbols.size, 1)
        if (al.refEnd == 0) return Evaluation(List(window.size) { WordResult(WordStatus.PENDING) }, -1, quality)

        val lastWord = wordOf[al.refEnd - 1]
        val judgeUpTo = if (final) lastWord else lastWord - 1

        val perWord = Array(window.size) { ArrayList<Step>() }
        var cur = 0
        for (st in al.steps) {
            if (st.ref >= 0) cur = wordOf[st.ref]
            if (cur <= lastWord) perWord[cur] += st
        }
        val results = List(window.size) { w ->
            when {
                w > lastWord -> WordResult(WordStatus.PENDING)
                w > judgeUpTo -> WordResult(WordStatus.ACTIVE)
                else -> judge(wordLen[w], perWord[w], ref, heard, minProb)
            }
        }
        return Evaluation(results, lastWord, quality)
    }

    private fun judge(wordLen: Int, steps: List<Step>, ref: List<String>, h: Heard, minProb: Float): WordResult {
        if (steps.all { it.op == Op.MATCH }) return WordResult(WordStatus.OK)
        if (wordLen > 0 && steps.count { it.op == Op.DEL } == wordLen) {
            return WordResult(WordStatus.MISSED, listOf(Remark("Word skipped")))
        }
        fun rs(s: Step) = if (s.ref >= 0) ref[s.ref] else null
        fun hs(s: Step) = if (s.heard >= 0) h.symbols[s.heard] else null
        fun timeOf(s: Step) = if (s.heard >= 0) h.times[s.heard] else null

        val remarks = ArrayList<Remark>()
        val used = BooleanArray(steps.size)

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
                    if (nRef != nHeard) {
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
        var hard = false
        for ((i, s) in steps.withIndex()) {
            if (used[i] || s.op == Op.MATCH) continue
            val r = rs(s)
            val x = hs(s)
            val p = if (s.heard >= 0) h.probs[s.heard] else 1f
            when (s.op) {
                Op.INS -> if (p >= minProb) remarks += Remark("Extra sound: ${show(x!!)}", timeOf(s))
                Op.DEL -> {
                    remarks += Remark(describeMissing(r!!))
                    if (r !in TAJWEED) hard = true
                }
                Op.SUB -> {
                    val unsure = p < minProb
                    remarks += Remark((if (unsure) "Unsure: " else "") + describeSub(r!!, x!!), timeOf(s))
                    if (!unsure && r !in TAJWEED && x !in TAJWEED) hard = true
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
