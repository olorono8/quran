package com.example.qurancoach.model

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONArray
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp

/**
 * Wraps HisnLabs/tajweed-v2 (onnx/model-int8.onnx).
 *  inputs : mel     float32 [1, 80, frames]  (frames even, <= 3000)
 *           riwaya  int64   [1]              (0 = Hafs, 1 = Warsh)
 *  output : logprobs float32 [1, frames, 43] (20 ms per frame, index 0 = CTC blank, 1..42 = symbols)
 * Symbols come from assets/tajweed/symbols.json (see tools/export_symbols.py).
 */
class PhonemeModel(
    context: Context,
    modelAsset: String = "tajweed/model-int8.onnx",
    symbolsAsset: String = "tajweed/symbols.json",
) : AutoCloseable {

    class Heard(val symbols: List<String>, val probs: FloatArray, val times: FloatArray)

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    val symbols: List<String>

    init {
        val bytes = context.assets.open(modelAsset).use { it.readBytes() }
        session = env.createSession(bytes, OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) })
        val arr = JSONArray(context.assets.open(symbolsAsset).bufferedReader().use { it.readText() })
        symbols = List(arr.length()) { arr.getString(it) }
    }

    fun hear(mel: MelInput, riwaya: Long = 0L): Heard {
        val melT = OnnxTensor.createTensor(env, FloatBuffer.wrap(mel.data), longArrayOf(1, LogMel.N_MELS.toLong(), mel.frames.toLong()))
        val riwT = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(riwaya)), longArrayOf(1))
        try {
            session.run(mapOf("mel" to melT, "riwaya" to riwT)).use { result ->
                val out = result.get("logprobs").get() as OnnxTensor
                @Suppress("UNCHECKED_CAST")
                val lp = (out.value as Array<Array<FloatArray>>)[0]
                check(lp.isEmpty() || lp[0].size == symbols.size + 1) {
                    "Model emits ${lp[0].size} classes but symbols.json has ${symbols.size} (+1 blank)"
                }
                return ctcGreedy(lp)
            }
        } finally {
            melT.close(); riwT.close()
        }
    }

    /** Best-path decoding: argmax per frame, collapse repeats, drop blanks. Time = first frame of the run. */
    private fun ctcGreedy(lp: Array<FloatArray>): Heard {
        val syms = ArrayList<String>()
        val probs = ArrayList<Float>()
        val times = ArrayList<Float>()
        var prev = 0
        for (t in lp.indices) {
            val row = lp[t]
            var best = 0
            var bv = row[0]
            for (k in 1 until row.size) if (row[k] > bv) { bv = row[k]; best = k }
            if (best != 0 && best != prev) {
                syms += symbols[best - 1]
                probs += exp(bv)
                times += t * 0.02f
            }
            prev = best
        }
        return Heard(syms, probs.toFloatArray(), times.toFloatArray())
    }

    override fun close() = session.close()
}
