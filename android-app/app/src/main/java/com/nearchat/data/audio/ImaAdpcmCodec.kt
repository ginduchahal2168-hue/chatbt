package com.nearchat.data.audio

/**
 * Pure Kotlin IMA-ADPCM 4:1 speech codec for 8 kHz 16-bit mono PCM.
 * Encodes 320 PCM samples (640 bytes, 40 ms @ 8 kHz) into 164 bytes
 * (4-byte predictor/index state header + 160 bytes of 4-bit nibbles = ~32.8 kbps),
 * small enough to stream over Nearby Connections Bluetooth Payload.fromBytes packets.
 */
object ImaAdpcmCodec {

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    )

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    fun encode(pcm16LittleEndian: ByteArray, lengthBytes: Int = pcm16LittleEndian.size): ByteArray {
        val sampleCount = lengthBytes / 2
        if (sampleCount <= 0) return ByteArray(0)

        var predictor = ((pcm16LittleEndian[1].toInt() shl 8) or (pcm16LittleEndian[0].toInt() and 0xFF)).toShort().toInt()
        var index = 0
        var step = STEP_TABLE[index]

        val nibblesNeeded = sampleCount - 1
        val adpcmBytes = (nibblesNeeded + 1) / 2
        val out = ByteArray(4 + adpcmBytes)

        // 4-byte block header: little-endian predictor + index + reserved
        out[0] = (predictor and 0xFF).toByte()
        out[1] = ((predictor shr 8) and 0xFF).toByte()
        out[2] = index.toByte()
        out[3] = 0

        var outPos = 4
        var highNibble = false
        var packedByte = 0

        for (i in 1 until sampleCount) {
            val byteIdx = i * 2
            val sample = ((pcm16LittleEndian[byteIdx + 1].toInt() shl 8) or (pcm16LittleEndian[byteIdx].toInt() and 0xFF)).toShort().toInt()
            var diff = sample - predictor
            var code = 0
            if (diff < 0) {
                code = 8
                diff = -diff
            }

            var mask = 4
            var tempStep = step
            var delta = tempStep shr 3
            if (diff >= tempStep) {
                code = code or mask
                diff -= tempStep
                delta += tempStep
            }
            tempStep = tempStep shr 1
            mask = mask shr 1
            if (diff >= tempStep) {
                code = code or mask
                diff -= tempStep
                delta += tempStep
            }
            tempStep = tempStep shr 1
            mask = mask shr 1
            if (diff >= tempStep) {
                code = code or mask
                delta += tempStep
            }

            predictor = if ((code and 8) != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(-32768, 32767)
            index = (index + INDEX_TABLE[code]).coerceIn(0, 88)
            step = STEP_TABLE[index]

            if (!highNibble) {
                packedByte = code and 0x0F
                highNibble = true
            } else {
                packedByte = packedByte or ((code and 0x0F) shl 4)
                out[outPos++] = packedByte.toByte()
                highNibble = false
            }
        }
        if (highNibble && outPos < out.size) {
            out[outPos] = packedByte.toByte()
        }
        return out
    }

    fun decode(adpcm: ByteArray, expectedSamples: Int): ByteArray {
        if (adpcm.size < 4 || expectedSamples <= 0) return ByteArray(0)

        var predictor = ((adpcm[1].toInt() shl 8) or (adpcm[0].toInt() and 0xFF)).toShort().toInt()
        var index = (adpcm[2].toInt() and 0xFF).coerceIn(0, 88)
        var step = STEP_TABLE[index]

        val out = ByteArray(expectedSamples * 2)
        out[0] = (predictor and 0xFF).toByte()
        out[1] = ((predictor shr 8) and 0xFF).toByte()

        var sampleIdx = 1
        var byteIdx = 4
        var useHighNibble = false

        while (sampleIdx < expectedSamples && byteIdx < adpcm.size) {
            val rawByte = adpcm[byteIdx].toInt() and 0xFF
            val code = if (!useHighNibble) {
                useHighNibble = true
                rawByte and 0x0F
            } else {
                useHighNibble = false
                byteIdx++
                (rawByte shr 4) and 0x0F
            }

            var delta = step shr 3
            if ((code and 4) != 0) delta += step
            if ((code and 2) != 0) delta += step shr 1
            if ((code and 1) != 0) delta += step shr 2

            predictor = if ((code and 8) != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(-32768, 32767)

            index = (index + INDEX_TABLE[code]).coerceIn(0, 88)
            step = STEP_TABLE[index]

            val outByteIdx = sampleIdx * 2
            out[outByteIdx] = (predictor and 0xFF).toByte()
            out[outByteIdx + 1] = ((predictor shr 8) and 0xFF).toByte()
            sampleIdx++
        }
        return out
    }
}
