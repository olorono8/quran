package com.example.qurancoach.model
/** Test double: emits a growing prefix of a scripted symbol list; a smaller mel than last call = new phrase. */
class PhonemeModel(val scripts: List<List<String>>, val framesPerSymbol: Int = 6) {
    class Heard(val symbols: List<String>, val probs: FloatArray, val times: FloatArray)
    private var phrase = 0; private var last = 0
    fun hear(mel: MelInput, riwaya: Long = 0L): Heard {
        if (mel.frames < last) phrase++
        last = mel.frames
        val script = scripts[minOf(phrase, scripts.size - 1)]
        val k = minOf(script.size, mel.frames / framesPerSymbol)
        val s = script.take(k)
        return Heard(s, FloatArray(k) { 0.95f }, FloatArray(k) { it * 0.05f })
    }
}
