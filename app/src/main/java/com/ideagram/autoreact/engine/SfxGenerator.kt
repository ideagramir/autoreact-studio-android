package com.ideagram.autoreact.engine

import com.ideagram.autoreact.model.SfxType
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

object SfxGenerator {

    fun ensureSfxWav(cacheDir: File, type: SfxType, sampleRate: Int = 48000): File? {
        if (type == SfxType.NONE) return null
        val outFile = File(cacheDir, "sfx_${type.name.lowercase()}_$sampleRate.wav")
        if (outFile.exists() && outFile.length() > 1000) return outFile

        val dur = when (type) {
            SfxType.BOOM_WHIP -> 0.55
            SfxType.RISER_IMPACT -> 0.70
            SfxType.WHOOSH_WIPE -> 0.38
            SfxType.NONE -> return null
        }
        val len = (dur * sampleRate).roundToInt()
        val pcm = ShortArray(len * 2)

        var seed = 1337L
        var lpL = 0.0
        var lpR = 0.0
        var hpL = 0.0
        var hpR = 0.0
        var prevL = 0.0
        var prevR = 0.0
        var phase = 0.0

        fun nextRand(): Double {
            seed = (seed * 16807L) % 2147483647L
            return (seed / 1073741823.5) - 1.0
        }

        for (i in 0 until len) {
            val t = i.toDouble() / sampleRate
            var l = 0.0
            var r = 0.0
            when (type) {
                SfxType.BOOM_WHIP -> {
                    val we = if (t < 0.14) sin((t / 0.14) * PI) else 0.0
                    val nL = nextRand()
                    val nR = nextRand()
                    val a = 0.12 + 0.55 * (t / 0.14)
                    lpL += a * (nL - lpL)
                    lpR += a * (nR - lpR)
                    l = (nL - lpL) * we * 0.42
                    r = (nR - lpR) * we * 0.42
                    if (t >= 0.03) {
                        val bt = t - 0.03
                        val f = 145.0 * exp(-bt * 9.5) + 38.0
                        phase += (2.0 * PI * f) / sampleRate
                        val b = tanh(sin(phase) * 1.65) * min(1.0, bt / 0.006) * exp(-bt * 6.2) * 0.85
                        l += b
                        r += b
                    }
                }
                SfxType.RISER_IMPACT -> {
                    val hitT = 0.24
                    if (t < hitT) {
                        val rn = t / hitT
                        val nL = nextRand()
                        val nR = nextRand()
                        lpL += (0.04 + 0.5 * rn) * (nL - lpL)
                        lpR += (0.04 + 0.5 * rn) * (nR - lpR)
                        l = lpL * rn * rn * 0.75
                        r = lpR * rn * rn * 0.75
                    } else {
                        val bt = t - hitT
                        val f = 135.0 * exp(-bt * 8.0) + 32.0
                        phase += (2.0 * PI * f) / sampleRate
                        val b = tanh(sin(phase) * 1.9) * min(1.0, bt / 0.005) * exp(-bt * 4.8) * 0.9
                        val sp = nextRand() * exp(-bt * 16.0) * 0.35
                        l = b + sp
                        r = b + sp * 0.9
                    }
                }
                SfxType.WHOOSH_WIPE -> {
                    val norm = t / dur
                    val env = sin(norm * PI).pow(2)
                    val nL = nextRand()
                    val nR = nextRand()
                    val c = 0.05 + 0.48 * sin(norm * PI)
                    lpL += c * (nL - lpL)
                    lpR += c * (nR - lpR)
                    hpL = 0.94 * (hpL + lpL - prevL); prevL = lpL
                    hpR = 0.94 * (hpR + lpR - prevR); prevR = lpR
                    l = hpL * 1.6 * env
                    r = hpR * 1.6 * env
                }
                SfxType.NONE -> Unit
            }
            pcm[i * 2] = (l.coerceIn(-0.98, 0.98) * 32767.0).toInt().toShort()
            pcm[i * 2 + 1] = (r.coerceIn(-0.98, 0.98) * 32767.0).toInt().toShort()
        }

        writeStereoWav(outFile, pcm, sampleRate)
        return outFile
    }

    private fun writeStereoWav(file: File, pcm: ShortArray, sampleRate: Int) {
        val dataBytes = pcm.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(2)
            putInt(sampleRate)
            putInt(sampleRate * 4)
            putShort(4)
            putShort(16)
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()

        val body = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) body.putShort(s)

        FileOutputStream(file).use { fos ->
            fos.write(header)
            fos.write(body.array())
        }
    }
}
