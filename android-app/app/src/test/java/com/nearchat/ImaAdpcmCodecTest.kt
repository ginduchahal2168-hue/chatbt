package com.nearchat

import com.nearchat.data.audio.ImaAdpcmCodec
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ImaAdpcmCodecTest {

    @Test
    fun compresses40MsFrameFourToOneAndReconstructsWaveform() {
        val sampleCount = 320 // 40 ms @ 8 kHz
        val pcm = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val sample = (12000.0 * sin(2.0 * PI * 440.0 * i / 8000.0)).toInt().toShort()
            pcm[i * 2] = (sample.toInt() and 0xFF).toByte()
            pcm[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }

        val compressed = ImaAdpcmCodec.encode(pcm)
        // 4-byte state header + 160 bytes packed nibbles (~164 bytes vs 640 PCM bytes)
        assertEquals(164, compressed.size)

        val decoded = ImaAdpcmCodec.decode(compressed, sampleCount)
        assertEquals(pcm.size, decoded.size)

        // Verify mean absolute quantization error stays low on 440 Hz tone
        var totalError = 0L
        for (i in 0 until sampleCount) {
            val orig = ((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort().toInt()
            val rec = ((decoded[i * 2 + 1].toInt() shl 8) or (decoded[i * 2].toInt() and 0xFF)).toShort().toInt()
            totalError += abs(orig - rec)
        }
        val meanError = totalError.toDouble() / sampleCount
        assertTrue("Expected low ADPCM quantization error, got $meanError", meanError < 800.0)
    }
}
