package com.example.qurancoach.data

import android.content.Context
import com.example.qurancoach.align.Align
import kotlin.math.min

/** One word: display text + the phoneme symbols a correct recitation should produce for it. */
data class RefWord(val text: String, val syms: List<String>, val endsAyah: Boolean = false)

class Surah(
    val number: Int,
    val words: List<RefWord>,
    val ayahOfWord: IntArray,     // 1-based ayah number per word
    val ayahFirstWord: IntArray,  // index into words, per ayah (ayah n -> [n-1])
)

class AyahRef(
    val surah: Int,
    val ayah: Int,
    val firstWord: Int,           // index inside the surah's word list
    val syms: List<String>,
    val wordOfSym: IntArray,      // word index inside this ayah, per symbol
)

class Corpus(val surahs: Map<Int, Surah>, val ayat: List<AyahRef>)

object CorpusLoader {
    private val MADD = setOf("\u0627", "\u06E5", "\u06E6") // alif, waw-madd, yaa-madd

    /**
     * The model writes at most 4 symbols for a madd (6-count madds are distinguished by timing),
     * so cap reference runs at 4 or every 6-count madd would be flagged "too short".
     */
    private fun capMadd(s: List<String>, max: Int = 4): List<String> {
        val out = ArrayList<String>(s.size)
        var run = 0
        var prev = ""
        for (x in s) {
            if (x == prev) run++ else { run = 1; prev = x }
            if (x in MADD && run > max) continue
            out += x
        }
        return out
    }

    private fun splitSyms(p: String): List<String> {
        val out = ArrayList<String>(p.length)
        var i = 0
        while (i < p.length) {
            val n = Character.charCount(p.codePointAt(i))
            out += p.substring(i, i + n)
            i += n
        }
        return out
    }

    /** assets/quran_hafs.tsv: `surah \t ayah \t word|phonemes \t word|phonemes ...` (tools/export_corpus.py). */
    fun load(ctx: Context, asset: String = "quran_hafs.tsv"): Corpus {
        class Acc {
            val words = ArrayList<RefWord>()
            val ayahOf = ArrayList<Int>()
            val first = ArrayList<Int>()
        }
        val acc = sortedMapOf<Int, Acc>()
        val ayat = ArrayList<AyahRef>()
        ctx.assets.open(asset).bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                val s = parts[0].toInt()
                val a = parts[1].toInt()
                val surah = acc.getOrPut(s) { Acc() }
                val firstWord = surah.words.size
                surah.first += firstWord
                val syms = ArrayList<String>()
                val wordOfSym = ArrayList<Int>()
                for ((wi, token) in parts.drop(2).withIndex()) {
                    val bar = token.indexOf('|')
                    val text = token.substring(0, bar)
                    val ph = capMadd(splitSyms(token.substring(bar + 1)))
                    surah.words += RefWord(text, ph, endsAyah = wi == parts.size - 3)
                    surah.ayahOf += a
                    for (p in ph) { syms += p; wordOfSym += wi }
                }
                ayat += AyahRef(s, a, firstWord, syms, wordOfSym.toIntArray())
            }
        }
        val surahs = acc.mapValues { (no, v) ->
            Surah(no, v.words, v.ayahOf.toIntArray(), v.first.toIntArray())
        }
        return Corpus(surahs, ayat)
    }
}

/** Finds which ayah a heard phoneme sequence belongs to: trigram vote, then edit-distance rerank. */
class AyahIndex(private val ayat: List<AyahRef>) {
    class Hit(val ayah: AyahRef, val confidence: Float, val startWord: Int)

    private val postings = HashMap<Int, IntArray>()

    init {
        val tmp = HashMap<Int, MutableList<Int>>()
        ayat.forEachIndexed { id, a ->
            for (g in trigrams(a.syms).toSet()) tmp.getOrPut(g) { ArrayList() }.add(id)
        }
        tmp.forEach { (k, v) -> postings[k] = v.toIntArray() }
    }

    private fun trigrams(s: List<String>): List<Int> =
        (0..s.size - 3).map { (s[it].hashCode() * 31 + s[it + 1].hashCode()) * 31 + s[it + 2].hashCode() }

    fun search(heard: List<String>, top: Int = 8): List<Hit> {
        if (heard.size < 12) return emptyList()
        val votes = IntArray(ayat.size)
        for (g in trigrams(heard).toSet()) postings[g]?.forEach { votes[it]++ }
        val candidates = votes.indices.filter { votes[it] > 0 }.sortedByDescending { votes[it] }.take(top)
        return candidates.map { id ->
            val a = ayat[id]
            // heard may start mid-ayah and stop early -> both ends of the reference are free
            val al = Align.run(heard, a.syms, freeRefStart = true, freeRefEnd = true)
            Hit(a, 1f - al.cost.toFloat() / heard.size, a.wordOfSym[min(al.refStart, a.syms.size - 1)])
        }.sortedByDescending { it.confidence }
    }
}
