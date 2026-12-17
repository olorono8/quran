package com.example.qurancoach.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** [data] is row-major [N_MELS][frames]. */
class MelInput(val data: FloatArray, val frames: Int)

/**
 * Whisper-compatible 80-bin log-mel (n_fft=400, hop=160, Slaney mel, center=True reflect padding,
 * last STFT frame dropped, log10 + clamp(max-8) + (x+4)/4), no 30 s padding.
 *
 * Incremental: complete frames are computed once as audio arrives, so a live re-decode every
 * ~500 ms only pays for the new frames. Only the last ~2 frames depend on right-edge reflection and
 * are computed in snapshot(final = true).
 *
 * VALIDATE against the Python reference (faster-whisper feature extractor / the model's inference.py)
 * on the same WAV before trusting any result. This is the first suspect if output looks wrong.
 */
class LogMel {
    companion object {
        const val SR = 16_000
        const val N_FFT = 400
        const val HOP = 160
        const val N_MELS = 80
        const val PAD = N_FFT / 2
        private const val N_FREQ = N_FFT / 2 + 1

        private val WINDOW = FloatArray(N_FFT) { (0.5 - 0.5 * cos(2.0 * PI * it / N_FFT)).toFloat() } // periodic Hann
        private val COS = Array(N_FREQ) { k -> FloatArray(N_FFT) { n -> cos(2.0 * PI * k * n / N_FFT).toFloat() } }
        private val SIN = Array(N_FREQ) { k -> FloatArray(N_FFT) { n -> sin(2.0 * PI * k * n / N_FFT).toFloat() } }
        private val FILTERS: Array<FloatArray> = melFilters()

        private fun melFilters(): Array<FloatArray> {
            val fSp = 200.0 / 3.0
            val logStep = ln(6.4) / 27.0
            fun hzToMel(f: Double) = if (f < 1000.0) f / fSp else 15.0 + ln(f / 1000.0) / logStep
            fun melToHz(m: Double) = if (m < 15.0) m * fSp else 1000.0 * exp(logStep * (m - 15.0))
            val fftFreqs = DoubleArray(N_FREQ) { it * SR.toDouble() / N_FFT }
            val melMax = hzToMel(SR / 2.0)
            val pts = DoubleArray(N_MELS + 2) { melToHz(melMax * it / (N_MELS + 1)) }
            return Array(N_MELS) { m ->
                val lo = pts[m]; val mid = pts[m + 1]; val hi = pts[m + 2]
                val enorm = 2.0 / (hi - lo) // Slaney area normalisation
                FloatArray(N_FREQ) { k ->
                    val f = fftFreqs[k]
                    val w = max(0.0, min((f - lo) / (mid - lo), (hi - f) / (hi - mid)))
                    (w * enorm).toFloat()
                }
            }
        }
    }

    private var x = FloatArray(SR * 8)
    private var n = 0
    private val frames = ArrayList<FloatArray>() // each: 80 values of log10(mel power)

    fun reset() { n = 0; frames.clear() }

    fun append(chunk: FloatArray) {
        if (n + chunk.size > x.size) x = x.copyOf(max(x.size * 2, n + chunk.size))
        System.arraycopy(chunk, 0, x, n, chunk.size)
        n += chunk.size
        if (n > PAD) {
            // frame t is "complete" (no right reflection needed) when 160*t <= n - 200
            while (frames.size <= (n - PAD) / HOP) frames.add(computeFrame(frames.size))
        }
    }

    fun snapshot(final: Boolean): MelInput? {
        if (n <= PAD) return null
        if (final) {
            val total = n / HOP // STFT gives 1 + n/HOP frames; Whisper drops the last one
            while (frames.size < total) frames.add(computeFrame(frames.size))
        }
        val t = frames.size - frames.size % 2 // model wants an even number of frames
        if (t < 2) return null
        var mx = -Float.MAX_VALUE
        for (f in 0 until t) for (m in 0 until N_MELS) mx = max(mx, frames[f][m])
        val floor = mx - 8f
        val out = FloatArray(N_MELS * t)
        for (f in 0 until t) for (m in 0 until N_MELS) out[m * t + f] = (max(frames[f][m], floor) + 4f) / 4f
        return MelInput(out, t)
    }

    private fun padded(i: Int): Float {
        val j = i - PAD
        return when {
            j < 0 -> x[-j]                // left reflect
            j >= n -> x[2 * n - 2 - j]    // right reflect
            else -> x[j]
        }
    }

    private fun computeFrame(t: Int): FloatArray {
        val base = t * HOP
        val seg = FloatArray(N_FFT) { WINDOW[it] * padded(base + it) }
        val power = FloatArray(N_FREQ)
        val even = FloatArray(N_FFT / 2) { if (it == 0) 0f else seg[it] + seg[N_FFT - it] }
        val odd = FloatArray(N_FFT / 2) { if (it == 0) 0f else seg[it] - seg[N_FFT - it] }
        for (k in 0 until N_FREQ) {
            var re = seg[0] + if (k % 2 == 0) seg[N_FFT / 2] else -seg[N_FFT / 2]
            var im = 0f
            val c = COS[k]; val s = SIN[k]
            for (i in 1 until N_FFT / 2) { re += even[i] * c[i]; im += odd[i] * s[i] }
            power[k] = re * re + im * im
        }
        val out = FloatArray(N_MELS)
        for (m in 0 until N_MELS) {
            var acc = 0f
            val f = FILTERS[m]
            for (k in 0 until N_FREQ) acc += f[k] * power[k]
            out[m] = log10(max(acc, 1e-10f))
        }
        return out
    }
}
