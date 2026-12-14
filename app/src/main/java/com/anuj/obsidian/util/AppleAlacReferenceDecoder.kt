package com.anuj.obsidian.util

/**
 * Exact Kotlin port of the hardened Apple Open Source ALAC Reference Decoder
 * (Apache License 2.0, derived from https://github.com/macosforge/alac:
 * ALACDecoder.cpp, ag_dec.c, dp_dec.c, matrix_dec.c, ALACBitUtilities.c).
 *
 * Supports:
 * - 16-bit, 20-bit (MSB-aligned in 24-bit PCM), 24-bit, and 32-bit lossless ALAC
 * - Mono (1ch), Stereo (2ch), and Multichannel (3..8ch) with WAVE/SMPTE channel remapping
 * - Variable/partial frame lengths, shift-off lower bytes, escape/uncompressed frames,
 *   adaptive Golomb-Rice zero-run decoding, both predictor modes (`mode == 0` and `mode != 0`),
 *   fill (`ID_FIL`) and data stream (`ID_DSE`) elements.
 * - Strict bounds checking on every bitstream read so corrupt/truncated packets fail cleanly.
 */
class AppleAlacReferenceDecoder private constructor(
    private val config: AlacSpecificConfig
) : AlacPacketDecoder {

    override val decoderName: String = "kotlin-apple-alac"
    override val sampleRate: Int = config.sampleRate
    override val numChannels: Int = config.numChannels
    override val sourceBitDepth: Int = config.bitDepth
    override val outputBitDepth: Int = config.outputPcmBitDepth
    override val bytesPerSample: Int = config.outputBytesPerSample
    override val maxFrameLength: Int = config.frameLength

    private val mixBufferU = IntArray(config.frameLength)
    private val mixBufferV = IntArray(config.frameLength)
    private val predictor = IntArray(config.frameLength)
    private val shiftBuffer = IntArray(config.frameLength * 2)
    private val coefsU = ShortArray(32)
    private val coefsV = ShortArray(32)
    private var paddedPacket = ByteArray(0)
    private val remapScratch = ByteArray(MAX_CHANNELS * 4)

    override fun decodePacket(
        packetData: ByteArray,
        packetLength: Int,
        outPcm: ByteArray,
        maxFrames: Int
    ): Int {
        if (packetLength <= 0 || packetLength > packetData.size || maxFrames <= 0) {
            return ERR_PARAM
        }
        val cappedFrames = minOf(maxFrames, config.frameLength)
        val requiredOutBytes = cappedFrames.toLong() * numChannels.toLong() * bytesPerSample.toLong()
        if (requiredOutBytes > outPcm.size.toLong()) {
            return ERR_PARAM
        }

        val neededPadded = packetLength + GUARD_PADDING_BYTES
        if (paddedPacket.size < neededPadded) {
            paddedPacket = ByteArray(neededPadded)
        }
        System.arraycopy(packetData, 0, paddedPacket, 0, packetLength)
        paddedPacket.fill(0, packetLength, neededPadded)

        val bits = BitCursor(paddedPacket, 0, 0, packetLength)
        var channelIndex = 0
        var numSamples = cappedFrames
        var outNumSamples = 0
        val pb = config.pb

        while (true) {
            if (bits.remainingBits() < 3L) {
                return ERR_PARAM
            }
            val tag = bits.readSmall(3)
            when (tag) {
                ID_SCE, ID_LFE -> {
                    if (channelIndex + 1 > numChannels) return ERR_PARAM
                    if (bits.remainingBits() < 20L) return ERR_PARAM

                    // elementInstanceTag (4 bits) + unusedHeader (12 bits)
                    bits.readSmall(4)
                    val unusedHeader = bits.read(12)
                    if (unusedHeader != 0) return ERR_PARAM

                    val headerByte = bits.read(4)
                    val partialFrame = headerByte ushr 3
                    val bytesShifted = (headerByte ushr 1) and 0x3
                    if (bytesShifted == 3 || bytesShifted * 8 >= config.bitDepth) return ERR_PARAM
                    val escapeFlag = headerByte and 0x1
                    var chanBits = config.bitDepth - bytesShifted * 8
                    if (chanBits !in 1..32) return ERR_PARAM

                    if (partialFrame != 0) {
                        if (bits.remainingBits() < 32L) return ERR_PARAM
                        val hi = bits.read(16)
                        val lo = bits.read(16)
                        val parsed = (hi shl 16) or lo
                        if (parsed <= 0 || parsed > cappedFrames) return ERR_PARAM
                        numSamples = parsed
                    }

                    var shiftCursor: BitCursor? = null
                    var effectiveBytesShifted = bytesShifted

                    if (escapeFlag == 0) {
                        if (bits.remainingBits() < 32L) return ERR_PARAM
                        // mixBits & mixRes (unused for mono, still read)
                        bits.read(8)
                        bits.read(8)

                        val h1 = bits.read(8)
                        val modeU = h1 ushr 4
                        val denShiftU = h1 and 0xF

                        val h2 = bits.read(8)
                        val pbFactorU = h2 ushr 5
                        val numU = h2 and 0x1F

                        if (bits.remainingBits() < numU.toLong() * 16L) return ERR_PARAM
                        for (i in 0 until numU) {
                            coefsU[i] = bits.read(16).toShort()
                        }

                        if (effectiveBytesShifted != 0) {
                            val shiftBitLen = (effectiveBytesShifted * 8).toLong() * numSamples.toLong()
                            if (bits.remainingBits() < shiftBitLen) return ERR_PARAM
                            shiftCursor = bits.copy()
                            bits.advance(shiftBitLen.toInt())
                        }

                        val ok = dynDecomp(
                            mb0 = config.mb,
                            pb = (pb * pbFactorU) / 4,
                            kb = config.kb,
                            bits = bits,
                            out = predictor,
                            numSamples = numSamples,
                            maxSize = chanBits
                        )
                        if (!ok) return ERR_PARAM

                        if (modeU == 0) {
                            unpcBlock(predictor, mixBufferU, numSamples, coefsU, numU, chanBits, denShiftU)
                        } else {
                            unpcBlock(predictor, predictor, numSamples, null, 31, chanBits, 0)
                            unpcBlock(predictor, mixBufferU, numSamples, coefsU, numU, chanBits, denShiftU)
                        }
                    } else {
                        chanBits = config.bitDepth
                        if (bits.remainingBits() < chanBits.toLong() * numSamples.toLong()) return ERR_PARAM
                        val signShift = 32 - chanBits
                        if (chanBits <= 16) {
                            for (i in 0 until numSamples) {
                                val raw = bits.read(chanBits)
                                mixBufferU[i] = (raw shl signShift) shr signShift
                            }
                        } else {
                            val extraBits = chanBits - 16
                            for (i in 0 until numSamples) {
                                val hi = (bits.read(16) shl 16) shr signShift
                                mixBufferU[i] = hi or bits.read(extraBits)
                            }
                        }
                        effectiveBytesShifted = 0
                    }

                    if (effectiveBytesShifted != 0 && shiftCursor != null) {
                        val shiftBitsCount = effectiveBytesShifted * 8
                        for (i in 0 until numSamples) {
                            shiftBuffer[i] = shiftCursor.read(shiftBitsCount)
                        }
                    }

                    writeSingleChannel(
                        outPcm = outPcm,
                        channelIndex = channelIndex,
                        numSamples = numSamples,
                        bytesShifted = effectiveBytesShifted
                    )
                    channelIndex += 1
                    outNumSamples = numSamples
                }

                ID_CPE -> {
                    if (channelIndex + 2 > numChannels) return ERR_PARAM
                    if (bits.remainingBits() < 20L) return ERR_PARAM

                    bits.readSmall(4)
                    val unusedHeader = bits.read(12)
                    if (unusedHeader != 0) return ERR_PARAM

                    val headerByte = bits.read(4)
                    val partialFrame = headerByte ushr 3
                    val bytesShifted = (headerByte ushr 1) and 0x3
                    if (bytesShifted == 3 || bytesShifted * 8 >= config.bitDepth) return ERR_PARAM
                    val escapeFlag = headerByte and 0x1
                    var chanBits = config.bitDepth - bytesShifted * 8 + 1

                    if (partialFrame != 0) {
                        if (bits.remainingBits() < 32L) return ERR_PARAM
                        val hi = bits.read(16)
                        val lo = bits.read(16)
                        val parsed = (hi shl 16) or lo
                        if (parsed <= 0 || parsed > cappedFrames) return ERR_PARAM
                        numSamples = parsed
                    }

                    var mixBits = 0
                    var mixRes = 0
                    var shiftCursor: BitCursor? = null
                    var effectiveBytesShifted = bytesShifted

                    if (escapeFlag == 0) {
                        if (chanBits !in 1..32) return ERR_PARAM
                        if (bits.remainingBits() < 32L) return ERR_PARAM

                        mixBits = bits.read(8)
                        mixRes = bits.read(8).toByte().toInt()
                        if (mixRes != 0 && mixBits >= 32) return ERR_PARAM

                        val h1 = bits.read(8)
                        val modeU = h1 ushr 4
                        val denShiftU = h1 and 0xF

                        val h2 = bits.read(8)
                        val pbFactorU = h2 ushr 5
                        val numU = h2 and 0x1F
                        if (bits.remainingBits() < numU.toLong() * 16L + 16L) return ERR_PARAM
                        for (i in 0 until numU) {
                            coefsU[i] = bits.read(16).toShort()
                        }

                        val h3 = bits.read(8)
                        val modeV = h3 ushr 4
                        val denShiftV = h3 and 0xF

                        val h4 = bits.read(8)
                        val pbFactorV = h4 ushr 5
                        val numV = h4 and 0x1F
                        if (bits.remainingBits() < numV.toLong() * 16L) return ERR_PARAM
                        for (i in 0 until numV) {
                            coefsV[i] = bits.read(16).toShort()
                        }

                        if (effectiveBytesShifted != 0) {
                            val shiftBitLen = (effectiveBytesShifted * 8).toLong() * 2L * numSamples.toLong()
                            if (bits.remainingBits() < shiftBitLen) return ERR_PARAM
                            shiftCursor = bits.copy()
                            bits.advance(shiftBitLen.toInt())
                        }

                        val okU = dynDecomp(
                            mb0 = config.mb,
                            pb = (pb * pbFactorU) / 4,
                            kb = config.kb,
                            bits = bits,
                            out = predictor,
                            numSamples = numSamples,
                            maxSize = chanBits
                        )
                        if (!okU) return ERR_PARAM

                        if (modeU == 0) {
                            unpcBlock(predictor, mixBufferU, numSamples, coefsU, numU, chanBits, denShiftU)
                        } else {
                            unpcBlock(predictor, predictor, numSamples, null, 31, chanBits, 0)
                            unpcBlock(predictor, mixBufferU, numSamples, coefsU, numU, chanBits, denShiftU)
                        }

                        val okV = dynDecomp(
                            mb0 = config.mb,
                            pb = (pb * pbFactorV) / 4,
                            kb = config.kb,
                            bits = bits,
                            out = predictor,
                            numSamples = numSamples,
                            maxSize = chanBits
                        )
                        if (!okV) return ERR_PARAM

                        if (modeV == 0) {
                            unpcBlock(predictor, mixBufferV, numSamples, coefsV, numV, chanBits, denShiftV)
                        } else {
                            unpcBlock(predictor, predictor, numSamples, null, 31, chanBits, 0)
                            unpcBlock(predictor, mixBufferV, numSamples, coefsV, numV, chanBits, denShiftV)
                        }
                    } else {
                        chanBits = config.bitDepth
                        if (bits.remainingBits() < chanBits.toLong() * 2L * numSamples.toLong()) return ERR_PARAM
                        val signShift = 32 - chanBits
                        if (chanBits <= 16) {
                            for (i in 0 until numSamples) {
                                val u = bits.read(chanBits)
                                mixBufferU[i] = (u shl signShift) shr signShift
                                val v = bits.read(chanBits)
                                mixBufferV[i] = (v shl signShift) shr signShift
                            }
                        } else {
                            val extraBits = chanBits - 16
                            for (i in 0 until numSamples) {
                                val hiU = (bits.read(16) shl 16) shr signShift
                                mixBufferU[i] = hiU or bits.read(extraBits)
                                val hiV = (bits.read(16) shl 16) shr signShift
                                mixBufferV[i] = hiV or bits.read(extraBits)
                            }
                        }
                        mixBits = 0
                        mixRes = 0
                        effectiveBytesShifted = 0
                    }

                    if (effectiveBytesShifted != 0 && shiftCursor != null) {
                        val shiftBitsCount = effectiveBytesShifted * 8
                        var i = 0
                        val limit = numSamples * 2
                        while (i < limit) {
                            shiftBuffer[i] = shiftCursor.read(shiftBitsCount)
                            shiftBuffer[i + 1] = shiftCursor.read(shiftBitsCount)
                            i += 2
                        }
                    }

                    writeChannelPair(
                        outPcm = outPcm,
                        channelIndex = channelIndex,
                        numSamples = numSamples,
                        mixBits = mixBits,
                        mixRes = mixRes,
                        bytesShifted = effectiveBytesShifted
                    )
                    channelIndex += 2
                    outNumSamples = numSamples
                }

                ID_CCE, ID_PCE -> return ERR_PARAM

                ID_DSE -> {
                    if (!skipDataStreamElement(bits)) return ERR_PARAM
                }

                ID_FIL -> {
                    if (!skipFillElement(bits)) return ERR_PARAM
                }

                ID_END -> {
                    bits.byteAlign()
                    if (bits.byteOffset > bits.endOffset) return ERR_PARAM
                    if (channelIndex != numChannels) return ERR_PARAM
                    break
                }

                else -> return ERR_PARAM
            }

            if (channelIndex >= numChannels && bits.remainingBits() < 3L) {
                break
            }
        }

        if (channelIndex != numChannels || outNumSamples <= 0 || outNumSamples > cappedFrames) {
            return ERR_PARAM
        }

        if (numChannels > 2) {
            remapChannelsAlacToWaveInPlace(outPcm, outNumSamples)
        }
        return outNumSamples
    }

    private fun skipFillElement(bits: BitCursor): Boolean {
        if (bits.remainingBits() < 4L) return false
        var count = bits.readSmall(4)
        if (count == 15) {
            if (bits.remainingBits() < 8L) return false
            count += bits.readSmall(8) - 1
        }
        if (count < 0 || bits.remainingBits() < count.toLong() * 8L) return false
        bits.advance(count * 8)
        return bits.byteOffset <= bits.endOffset
    }

    private fun skipDataStreamElement(bits: BitCursor): Boolean {
        if (bits.remainingBits() < 13L) return false
        bits.readSmall(4) // element_instance_tag
        val alignFlag = bits.readOne()
        var count = bits.readSmall(8)
        if (count == 255) {
            if (bits.remainingBits() < 8L) return false
            count += bits.readSmall(8)
        }
        if (alignFlag != 0) {
            bits.byteAlign()
        }
        if (bits.remainingBits() < count.toLong() * 8L) return false
        bits.advance(count * 8)
        return bits.byteOffset <= bits.endOffset
    }

    private fun writeSingleChannel(
        outPcm: ByteArray,
        channelIndex: Int,
        numSamples: Int,
        bytesShifted: Int
    ) {
        val stride = numChannels
        when (config.bitDepth) {
            16 -> {
                val frameStrideBytes = stride * 2
                var pos = channelIndex * 2
                if (bytesShifted != 0) {
                    val shiftVal = bytesShifted * 8
                    val mask = (1 shl shiftVal) - 1
                    for (i in 0 until numSamples) {
                        val v = (mixBufferU[i] shl shiftVal) or (shiftBuffer[i] and mask)
                        outPcm[pos] = (v and 0xFF).toByte()
                        outPcm[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                } else {
                    for (i in 0 until numSamples) {
                        val v = mixBufferU[i]
                        outPcm[pos] = (v and 0xFF).toByte()
                        outPcm[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                }
            }

            20 -> {
                val frameStrideBytes = stride * 3
                var pos = channelIndex * 3
                val shiftVal = bytesShifted * 8
                val mask = (1 shl shiftVal) - 1
                for (i in 0 until numSamples) {
                    var v = mixBufferU[i]
                    if (bytesShifted != 0) {
                        v = (v shl shiftVal) or (shiftBuffer[i] and mask)
                    }
                    v = v shl 4
                    outPcm[pos] = (v and 0xFF).toByte()
                    outPcm[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                    outPcm[pos + 2] = ((v ushr 16) and 0xFF).toByte()
                    pos += frameStrideBytes
                }
            }

            24 -> {
                val frameStrideBytes = stride * 3
                var pos = channelIndex * 3
                if (bytesShifted != 0) {
                    val shiftVal = bytesShifted * 8
                    for (i in 0 until numSamples) {
                        val v = (mixBufferU[i] shl shiftVal) or (shiftBuffer[i] and 0xFFFF)
                        outPcm[pos] = (v and 0xFF).toByte()
                        outPcm[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = ((v ushr 16) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                } else {
                    for (i in 0 until numSamples) {
                        val v = mixBufferU[i]
                        outPcm[pos] = (v and 0xFF).toByte()
                        outPcm[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = ((v ushr 16) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                }
            }

            32 -> {
                val frameStrideBytes = stride * 4
                var pos = channelIndex * 4
                if (bytesShifted != 0) {
                    val shiftVal = bytesShifted * 8
                    for (i in 0 until numSamples) {
                        val v = (mixBufferU[i] shl shiftVal) or (shiftBuffer[i] and 0xFFFF)
                        outPcm[pos] = (v and 0xFF).toByte()
                        outPcm[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = ((v ushr 16) and 0xFF).toByte()
                        outPcm[pos + 3] = ((v ushr 24) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                } else {
                    for (i in 0 until numSamples) {
                        val v = mixBufferU[i]
                        outPcm[pos] = (v and 0xFF).toByte()
                        outPcm[pos + 1] = ((v ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = ((v ushr 16) and 0xFF).toByte()
                        outPcm[pos + 3] = ((v ushr 24) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                }
            }
        }
    }

    private fun writeChannelPair(
        outPcm: ByteArray,
        channelIndex: Int,
        numSamples: Int,
        mixBits: Int,
        mixRes: Int,
        bytesShifted: Int
    ) {
        val stride = numChannels
        when (config.bitDepth) {
            16 -> {
                val frameStrideBytes = stride * 2
                var pos = channelIndex * 2
                val shiftVal = bytesShifted * 8
                val mask = (1 shl shiftVal) - 1
                if (mixRes != 0) {
                    for (i in 0 until numSamples) {
                        val u = mixBufferU[i]
                        val v = mixBufferV[i]
                        var l = u + v - ((mixRes * v) shr mixBits)
                        var r = l - v
                        if (bytesShifted != 0) {
                            val k = i * 2
                            l = (l shl shiftVal) or (shiftBuffer[k] and mask)
                            r = (r shl shiftVal) or (shiftBuffer[k + 1] and mask)
                        }
                        outPcm[pos] = (l and 0xFF).toByte()
                        outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = (r and 0xFF).toByte()
                        outPcm[pos + 3] = ((r ushr 8) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                } else {
                    for (i in 0 until numSamples) {
                        var l = mixBufferU[i]
                        var r = mixBufferV[i]
                        if (bytesShifted != 0) {
                            val k = i * 2
                            l = (l shl shiftVal) or (shiftBuffer[k] and mask)
                            r = (r shl shiftVal) or (shiftBuffer[k + 1] and mask)
                        }
                        outPcm[pos] = (l and 0xFF).toByte()
                        outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = (r and 0xFF).toByte()
                        outPcm[pos + 3] = ((r ushr 8) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                }
            }

            20 -> {
                val frameStrideBytes = stride * 3
                var pos = channelIndex * 3
                val shiftVal = bytesShifted * 8
                val mask = (1 shl shiftVal) - 1
                if (mixRes != 0) {
                    for (i in 0 until numSamples) {
                        val u = mixBufferU[i]
                        val v = mixBufferV[i]
                        var l = u + v - ((mixRes * v) shr mixBits)
                        var r = l - v
                        if (bytesShifted != 0) {
                            val k = i * 2
                            l = (l shl shiftVal) or (shiftBuffer[k] and mask)
                            r = (r shl shiftVal) or (shiftBuffer[k + 1] and mask)
                        }
                        l = l shl 4
                        r = r shl 4
                        outPcm[pos] = (l and 0xFF).toByte()
                        outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                        outPcm[pos + 3] = (r and 0xFF).toByte()
                        outPcm[pos + 4] = ((r ushr 8) and 0xFF).toByte()
                        outPcm[pos + 5] = ((r ushr 16) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                } else {
                    for (i in 0 until numSamples) {
                        var l = mixBufferU[i]
                        var r = mixBufferV[i]
                        if (bytesShifted != 0) {
                            val k = i * 2
                            l = (l shl shiftVal) or (shiftBuffer[k] and mask)
                            r = (r shl shiftVal) or (shiftBuffer[k + 1] and mask)
                        }
                        l = l shl 4
                        r = r shl 4
                        outPcm[pos] = (l and 0xFF).toByte()
                        outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                        outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                        outPcm[pos + 3] = (r and 0xFF).toByte()
                        outPcm[pos + 4] = ((r ushr 8) and 0xFF).toByte()
                        outPcm[pos + 5] = ((r ushr 16) and 0xFF).toByte()
                        pos += frameStrideBytes
                    }
                }
            }

            24 -> {
                val frameStrideBytes = stride * 3
                var pos = channelIndex * 3
                val shift = bytesShifted * 8
                if (mixRes != 0) {
                    if (bytesShifted != 0) {
                        var k = 0
                        for (i in 0 until numSamples) {
                            val u = mixBufferU[i]
                            val v = mixBufferV[i]
                            var l = u + v - ((mixRes * v) shr mixBits)
                            var r = l - v
                            l = (l shl shift) or (shiftBuffer[k] and 0xFFFF)
                            r = (r shl shift) or (shiftBuffer[k + 1] and 0xFFFF)
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = (r and 0xFF).toByte()
                            outPcm[pos + 4] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 16) and 0xFF).toByte()
                            pos += frameStrideBytes
                            k += 2
                        }
                    } else {
                        for (i in 0 until numSamples) {
                            val u = mixBufferU[i]
                            val v = mixBufferV[i]
                            val l = u + v - ((mixRes * v) shr mixBits)
                            val r = l - v
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = (r and 0xFF).toByte()
                            outPcm[pos + 4] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 16) and 0xFF).toByte()
                            pos += frameStrideBytes
                        }
                    }
                } else {
                    if (bytesShifted != 0) {
                        var k = 0
                        for (i in 0 until numSamples) {
                            val l = (mixBufferU[i] shl shift) or (shiftBuffer[k] and 0xFFFF)
                            val r = (mixBufferV[i] shl shift) or (shiftBuffer[k + 1] and 0xFFFF)
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = (r and 0xFF).toByte()
                            outPcm[pos + 4] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 16) and 0xFF).toByte()
                            pos += frameStrideBytes
                            k += 2
                        }
                    } else {
                        for (i in 0 until numSamples) {
                            val l = mixBufferU[i]
                            val r = mixBufferV[i]
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = (r and 0xFF).toByte()
                            outPcm[pos + 4] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 16) and 0xFF).toByte()
                            pos += frameStrideBytes
                        }
                    }
                }
            }

            32 -> {
                val frameStrideBytes = stride * 4
                var pos = channelIndex * 4
                val shift = bytesShifted * 8
                if (mixRes != 0) {
                    if (bytesShifted != 0) {
                        var k = 0
                        for (i in 0 until numSamples) {
                            val lt = mixBufferU[i]
                            val rt = mixBufferV[i]
                            val l = ((lt + rt - ((mixRes * rt) shr mixBits)) shl shift) or (shiftBuffer[k] and 0xFFFF)
                            val r = (((lt + rt - ((mixRes * rt) shr mixBits)) - rt) shl shift) or (shiftBuffer[k + 1] and 0xFFFF)
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = ((l ushr 24) and 0xFF).toByte()
                            outPcm[pos + 4] = (r and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 6] = ((r ushr 16) and 0xFF).toByte()
                            outPcm[pos + 7] = ((r ushr 24) and 0xFF).toByte()
                            pos += frameStrideBytes
                            k += 2
                        }
                    } else {
                        for (i in 0 until numSamples) {
                            val lt = mixBufferU[i]
                            val rt = mixBufferV[i]
                            val l = lt + rt - ((mixRes * rt) shr mixBits)
                            val r = l - rt
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = ((l ushr 24) and 0xFF).toByte()
                            outPcm[pos + 4] = (r and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 6] = ((r ushr 16) and 0xFF).toByte()
                            outPcm[pos + 7] = ((r ushr 24) and 0xFF).toByte()
                            pos += frameStrideBytes
                        }
                    }
                } else {
                    if (bytesShifted != 0) {
                        var k = 0
                        for (i in 0 until numSamples) {
                            val l = (mixBufferU[i] shl shift) or (shiftBuffer[k] and 0xFFFF)
                            val r = (mixBufferV[i] shl shift) or (shiftBuffer[k + 1] and 0xFFFF)
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = ((l ushr 24) and 0xFF).toByte()
                            outPcm[pos + 4] = (r and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 6] = ((r ushr 16) and 0xFF).toByte()
                            outPcm[pos + 7] = ((r ushr 24) and 0xFF).toByte()
                            pos += frameStrideBytes
                            k += 2
                        }
                    } else {
                        for (i in 0 until numSamples) {
                            val l = mixBufferU[i]
                            val r = mixBufferV[i]
                            outPcm[pos] = (l and 0xFF).toByte()
                            outPcm[pos + 1] = ((l ushr 8) and 0xFF).toByte()
                            outPcm[pos + 2] = ((l ushr 16) and 0xFF).toByte()
                            outPcm[pos + 3] = ((l ushr 24) and 0xFF).toByte()
                            outPcm[pos + 4] = (r and 0xFF).toByte()
                            outPcm[pos + 5] = ((r ushr 8) and 0xFF).toByte()
                            outPcm[pos + 6] = ((r ushr 16) and 0xFF).toByte()
                            outPcm[pos + 7] = ((r ushr 24) and 0xFF).toByte()
                            pos += frameStrideBytes
                        }
                    }
                }
            }
        }
    }

    private fun remapChannelsAlacToWaveInPlace(pcm: ByteArray, numFrames: Int) {
        if (numChannels <= 2 || numChannels > MAX_CHANNELS || numFrames <= 0) return
        val map = WAVE_TO_ALAC_CHANNEL_MAP[numChannels]
        val bps = bytesPerSample
        val frameStride = numChannels * bps
        for (f in 0 until numFrames) {
            val frameOffset = f * frameStride
            System.arraycopy(pcm, frameOffset, remapScratch, 0, frameStride)
            for (outCh in 0 until numChannels) {
                val srcCh = map[outCh]
                System.arraycopy(
                    remapScratch,
                    srcCh * bps,
                    pcm,
                    frameOffset + outCh * bps,
                    bps
                )
            }
        }
    }

    override fun close() {
        // Pure JVM buffers; nothing to release.
    }

    private class BitCursor(
        val data: ByteArray,
        var byteOffset: Int,
        var bitIndex: Int,
        val endOffset: Int
    ) {
        fun copy(): BitCursor = BitCursor(data, byteOffset, bitIndex, endOffset)

        fun remainingBits(): Long {
            if (byteOffset >= endOffset) return 0L
            val total = (endOffset - byteOffset).toLong() * 8L
            return (total - bitIndex).coerceAtLeast(0L)
        }

        fun readSmall(numBits: Int): Int {
            val word = ((data[byteOffset].toInt() and 0xFF) shl 8) or (data[byteOffset + 1].toInt() and 0xFF)
            val shifted = (word shl bitIndex) and 0xFFFF
            val result = shifted ushr (16 - numBits)
            advance(numBits)
            return result
        }

        fun readOne(): Int {
            val bit = ((data[byteOffset].toInt() and 0xFF) ushr (7 - bitIndex)) and 1
            bitIndex++
            if (bitIndex >= 8) {
                bitIndex = 0
                byteOffset++
            }
            return bit
        }

        fun read(numBits: Int): Int {
            val b0 = data[byteOffset].toInt() and 0xFF
            val b1 = data[byteOffset + 1].toInt() and 0xFF
            val b2 = data[byteOffset + 2].toInt() and 0xFF
            val raw = (b0 shl 16) or (b1 shl 8) or b2
            val shifted = (raw shl bitIndex) and 0xFFFFFF
            val result = shifted ushr (24 - numBits)
            advance(numBits)
            return result
        }

        fun advance(numBits: Int) {
            val total = bitIndex + numBits
            byteOffset += total ushr 3
            bitIndex = total and 7
        }

        fun byteAlign() {
            if (bitIndex != 0) {
                byteOffset++
                bitIndex = 0
            }
        }
    }

    companion object {
        private const val MAX_CHANNELS = 8
        private const val GUARD_PADDING_BYTES = 64
        private const val ERR_PARAM = -50

        private const val ID_SCE = 0
        private const val ID_CPE = 1
        private const val ID_CCE = 2
        private const val ID_LFE = 3
        private const val ID_DSE = 4
        private const val ID_PCE = 5
        private const val ID_FIL = 6
        private const val ID_END = 7

        private const val QBSHIFT = 9
        private const val QB = 1L shl QBSHIFT
        private const val MMULSHIFT = 2
        private const val MDENSHIFT = QBSHIFT - MMULSHIFT - 1
        private const val MOFF = 1L shl (MDENSHIFT - 2)
        private const val BITOFF = 24
        private const val MAX_PREFIX_16 = 9
        private const val MAX_PREFIX_32 = 9
        private const val MAX_DATATYPE_BITS_16 = 16
        private const val N_MAX_MEAN_CLAMP = 0xFFFFL
        private const val N_MEAN_CLAMP_VAL = 0xFFFFL

        /**
         * Maps WAVE/SMPTE output channel index -> Apple ALAC bitstream channel index.
         * Identical to `kWaveToAlacChannelMap` in `obsidian_alac_jni.cpp`.
         */
        internal val WAVE_TO_ALAC_CHANNEL_MAP: Array<IntArray> = arrayOf(
            intArrayOf(),
            intArrayOf(0),
            intArrayOf(0, 1),
            intArrayOf(1, 2, 0),
            intArrayOf(1, 2, 0, 3),
            intArrayOf(1, 2, 0, 3, 4),
            intArrayOf(1, 2, 0, 5, 3, 4),
            intArrayOf(1, 2, 0, 6, 5, 3, 4),
            intArrayOf(3, 4, 0, 7, 5, 6, 1, 2)
        )

        fun create(magicCookie: ByteArray): AppleAlacReferenceDecoder? {
            val config = AlacContainerParser.parseSpecificConfig(magicCookie) ?: return null
            return AppleAlacReferenceDecoder(config)
        }

        private fun read32BE(buf: ByteArray, offset: Int): Int {
            return ((buf[offset].toInt() and 0xFF) shl 24) or
                ((buf[offset + 1].toInt() and 0xFF) shl 16) or
                ((buf[offset + 2].toInt() and 0xFF) shl 8) or
                (buf[offset + 3].toInt() and 0xFF)
        }

        private fun lg3a(x: Int): Int = 31 - Integer.numberOfLeadingZeros(x + 3)

        private fun signOfInt(i: Int): Int = ((-i) ushr 31) or (i shr 31)

        private fun getStreamBits(buf: ByteArray, baseOffset: Int, bitOffset: Int, numBits: Int): Int {
            val byteOff = baseOffset + (bitOffset ushr 3)
            val bitInByte = bitOffset and 7
            val load1 = read32BE(buf, byteOff)
            var result = if (numBits + bitInByte > 32) {
                val part1 = (load1 shl bitInByte) ushr (32 - numBits)
                val load2 = (buf[byteOff + 4].toInt() and 0xFF) ushr (8 - (numBits + bitInByte - 32))
                part1 or load2
            } else {
                load1 ushr (32 - numBits - bitInByte)
            }
            if (numBits < 32) {
                result = result and ((1 shl numBits) - 1)
            }
            return result
        }

        private fun dynDecomp(
            mb0: Int,
            pb: Int,
            kb: Int,
            bits: BitCursor,
            out: IntArray,
            numSamples: Int,
            maxSize: Int
        ): Boolean {
            if (numSamples <= 0 || maxSize !in 1..32 || kb !in 1..31) return false
            if (bits.byteOffset > bits.endOffset) return false

            val baseByteOffset = bits.byteOffset
            val buf = bits.data
            val startPos = bits.bitIndex
            val remainingBytes = bits.endOffset - baseByteOffset
            if (remainingBytes > Int.MAX_VALUE / 8) return false
            val maxPos = remainingBytes * 8
            var bitPos = startPos

            val pbLocal = pb.toLong() and 0xFFFFFFFFL
            val wbLocal = ((1L shl kb) - 1L) and 0xFFFFFFFFL
            var mb = mb0.toLong() and 0xFFFFFFFFL
            var zmode = 0L
            var c = 0

            while (c < numSamples) {
                if (bitPos >= maxPos) return false

                val mShift = (mb ushr QBSHIFT).toInt()
                var k = minOf(lg3a(mShift), kb)
                if (k < 1) k = 1
                val m = (1 shl k) - 1

                // dyn_get_32bit
                var streamLong = read32BE(buf, baseByteOffset + (bitPos ushr 3)) shl (bitPos and 7)
                val pre = Integer.numberOfLeadingZeros(streamLong.inv())
                val nInt: Int
                if (pre >= MAX_PREFIX_32) {
                    nInt = getStreamBits(buf, baseByteOffset, bitPos + MAX_PREFIX_32, maxSize)
                    bitPos += MAX_PREFIX_32 + maxSize
                } else {
                    bitPos += pre + 1
                    if (k != 1) {
                        streamLong = streamLong shl (pre + 1)
                        val v = streamLong ushr (32 - k)
                        bitPos += k - 1
                        var res = pre * m
                        if (v >= 2) {
                            res += v - 1
                            bitPos += 1
                        }
                        nInt = res
                    } else {
                        nInt = pre
                    }
                }

                if (bitPos > maxPos) return false

                val nUnsigned = nInt.toLong() and 0xFFFFFFFFL
                val ndecode = (nUnsigned + zmode) and 0xFFFFFFFFL
                val multiplier = (-(ndecode.toInt() and 1)) or 1
                val del = (((ndecode + 1L) ushr 1).toInt()) * multiplier
                out[c++] = del

                mb = (pbLocal * ndecode + mb - ((pbLocal * mb) ushr QBSHIFT)) and 0xFFFFFFFFL
                if (nUnsigned > N_MAX_MEAN_CLAMP) {
                    mb = N_MEAN_CLAMP_VAL
                }

                zmode = 0L

                if (((mb shl MMULSHIFT) and 0xFFFFFFFFL) < QB && c < numSamples) {
                    if (bitPos >= maxPos) return false
                    zmode = 1L
                    var kSigned = Integer.numberOfLeadingZeros(mb.toInt()) - BITOFF +
                        (((mb + MOFF) and 0xFFFFFFFFL) ushr MDENSHIFT).toInt()
                    if (kSigned < 1) kSigned = 1
                    if (kSigned > 31) kSigned = 31
                    val mz = (((1L shl kSigned) - 1L) and wbLocal).toInt()

                    // dyn_get
                    var zStream = read32BE(buf, baseByteOffset + (bitPos ushr 3)) shl (bitPos and 7)
                    val zPre = Integer.numberOfLeadingZeros(zStream.inv())
                    val runLen: Int
                    if (zPre >= MAX_PREFIX_16) {
                        bitPos += MAX_PREFIX_16
                        zStream = zStream shl MAX_PREFIX_16
                        runLen = zStream ushr (32 - MAX_DATATYPE_BITS_16)
                        bitPos += MAX_DATATYPE_BITS_16
                    } else {
                        bitPos += zPre + 1
                        zStream = zStream shl (zPre + 1)
                        val v = zStream ushr (32 - kSigned)
                        bitPos += kSigned
                        var res = zPre * mz + v - 1
                        if (v < 2) {
                            res -= (v - 1)
                            bitPos -= 1
                        }
                        runLen = res
                    }

                    if (bitPos > maxPos) return false
                    val runUnsigned = runLen.toLong() and 0xFFFFFFFFL
                    if (runUnsigned > (numSamples - c).toLong()) return false

                    val runCount = runUnsigned.toInt()
                    for (j in 0 until runCount) {
                        out[c++] = 0
                    }

                    if (runUnsigned >= 65535L) {
                        zmode = 0L
                    }
                    mb = 0L
                }
            }

            if (bitPos > maxPos || bitPos < startPos) return false
            bits.advance(bitPos - startPos)
            return bits.byteOffset <= bits.endOffset
        }

        private fun unpcBlock(
            pc1: IntArray,
            out: IntArray,
            num: Int,
            coefs: ShortArray?,
            numActive: Int,
            chanBits: Int,
            denShift: Int
        ) {
            if (num <= 0 || chanBits !in 1..32) return
            val chanShift = 32 - chanBits
            val denHalf = if (denShift > 0) 1 shl (denShift - 1) else 0

            out[0] = pc1[0]
            if (numActive == 0) {
                if (num > 1 && pc1 !== out) {
                    System.arraycopy(pc1, 1, out, 1, num - 1)
                }
                return
            }
            if (numActive == 31) {
                var prev = out[0]
                for (j in 1 until num) {
                    val del = pc1[j] + prev
                    prev = (del shl chanShift) shr chanShift
                    out[j] = prev
                }
                return
            }
            if (numActive !in 1..30 || coefs == null) return

            val initLim = minOf(numActive, num - 1)
            for (j in 1..initLim) {
                val del = pc1[j] + out[j - 1]
                out[j] = (del shl chanShift) shr chanShift
            }

            val lim = numActive + 1
            if (lim >= num) return

            for (j in lim until num) {
                val top = out[j - lim]
                val baseIdx = j - 1
                var sum1 = 0
                for (k in 0 until numActive) {
                    sum1 += coefs[k].toInt() * (out[baseIdx - k] - top)
                }

                val delIn = pc1[j]
                var del0 = delIn
                val sg = signOfInt(delIn)
                val del = delIn + top + ((sum1 + denHalf) shr denShift)
                out[j] = (del shl chanShift) shr chanShift

                if (sg > 0) {
                    for (k in (numActive - 1) downTo 0) {
                        val dd = top - out[baseIdx - k]
                        val sgn = signOfInt(dd)
                        coefs[k] = (coefs[k].toInt() - sgn).toShort()
                        del0 -= (numActive - k) * ((sgn * dd) shr denShift)
                        if (del0 <= 0) break
                    }
                } else if (sg < 0) {
                    for (k in (numActive - 1) downTo 0) {
                        val dd = top - out[baseIdx - k]
                        val sgn = signOfInt(dd)
                        coefs[k] = (coefs[k].toInt() + sgn).toShort()
                        del0 -= (numActive - k) * (((-sgn) * dd) shr denShift)
                        if (del0 >= 0) break
                    }
                }
            }
        }
    }
}
