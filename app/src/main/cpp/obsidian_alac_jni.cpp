/*
 * JNI bridge for the official Apple Open Source ALAC Reference Decoder (Apache-2.0).
 * Provides bounds-checked packet decoding with padded input buffers and standard
 * WAVE/SMPTE multichannel reordering (1..8 channels, 16/20/24/32-bit PCM).
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <new>
#include <vector>

#include "alac/ALACDecoder.h"
#include "alac/ALACBitUtilities.h"
#include "alac/ALACAudioTypes.h"

namespace {

constexpr size_t kPacketGuardPaddingBytes = 64;

struct NativeAlacSession {
    ALACDecoder decoder;
    std::vector<uint8_t> paddedPacket;
    uint32_t frameLength = 0;
    uint32_t numChannels = 0;
    uint32_t bitDepth = 0;
    uint32_t bytesPerSample = 0;
};

// Maps WAVE/SMPTE output channel index -> Apple ALAC bitstream channel index.
// Matches ALACAudioTypes.h ALACChannelLayoutTags & FFmpeg ff_alac_channel_layout_offsets.
static const uint8_t kWaveToAlacChannelMap[9][8] = {
    {0, 0, 0, 0, 0, 0, 0, 0}, // 0 (unused)
    {0, 0, 0, 0, 0, 0, 0, 0}, // 1ch: C
    {0, 1, 0, 0, 0, 0, 0, 0}, // 2ch: L, R
    {1, 2, 0, 0, 0, 0, 0, 0}, // 3ch (3.0): ALAC [C, L, R] -> WAVE [L, R, C]
    {1, 2, 0, 3, 0, 0, 0, 0}, // 4ch (4.0): ALAC [C, L, R, Cs] -> WAVE [L, R, C, Cs]
    {1, 2, 0, 3, 4, 0, 0, 0}, // 5ch (5.0): ALAC [C, L, R, Ls, Rs] -> WAVE [L, R, C, Ls, Rs]
    {1, 2, 0, 5, 3, 4, 0, 0}, // 6ch (5.1): ALAC [C, L, R, Ls, Rs, LFE] -> WAVE [L, R, C, LFE, Ls, Rs]
    {1, 2, 0, 6, 5, 3, 4, 0}, // 7ch (6.1): ALAC [C, L, R, Ls, Rs, Cs, LFE] -> WAVE [L, R, C, LFE, Cs, Ls, Rs]
    {3, 4, 0, 7, 5, 6, 1, 2}, // 8ch (7.1): ALAC [C, Lc, Rc, L, R, Ls, Rs, LFE] -> WAVE [L, R, C, LFE, Ls, Rs, Lc, Rc]
};

static void RemapChannelsAlacToWaveInPlace(
    uint8_t* pcm,
    uint32_t numFrames,
    uint32_t numChannels,
    uint32_t bytesPerSample
) {
    if (numChannels <= 2 || numChannels > kALACMaxChannels || numFrames == 0) {
        return;
    }
    const uint8_t* map = kWaveToAlacChannelMap[numChannels];
    const size_t frameStride = static_cast<size_t>(numChannels) * bytesPerSample;
    uint8_t tmp[kALACMaxChannels * 4]; // max 8 channels * 4 bytes = 32 bytes

    for (uint32_t f = 0; f < numFrames; ++f) {
        uint8_t* framePtr = pcm + static_cast<size_t>(f) * frameStride;
        memcpy(tmp, framePtr, frameStride);
        for (uint32_t outCh = 0; outCh < numChannels; ++outCh) {
            const uint32_t srcCh = map[outCh];
            memcpy(
                framePtr + static_cast<size_t>(outCh) * bytesPerSample,
                tmp + static_cast<size_t>(srcCh) * bytesPerSample,
                bytesPerSample
            );
        }
    }
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_anuj_obsidian_util_AlacNativeDecoder_nativeCreate(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray magicCookie
) {
    if (magicCookie == nullptr) {
        return 0L;
    }
    const jsize cookieLen = env->GetArrayLength(magicCookie);
    if (cookieLen < 24 || cookieLen > 4096) {
        return 0L;
    }

    std::vector<uint8_t> cookieBytes(static_cast<size_t>(cookieLen));
    env->GetByteArrayRegion(
        magicCookie,
        0,
        cookieLen,
        reinterpret_cast<jbyte*>(cookieBytes.data())
    );
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return 0L;
    }

    NativeAlacSession* session = new (std::nothrow) NativeAlacSession();
    if (session == nullptr) {
        return 0L;
    }

    const int32_t initStatus = session->decoder.Init(
        cookieBytes.data(),
        static_cast<uint32_t>(cookieLen)
    );
    if (initStatus != ALAC_noErr) {
        delete session;
        return 0L;
    }

    session->frameLength = session->decoder.mConfig.frameLength;
    session->numChannels = session->decoder.mConfig.numChannels;
    session->bitDepth = session->decoder.mConfig.bitDepth;
    session->bytesPerSample = (session->bitDepth == 16) ? 2u
        : (session->bitDepth == 32) ? 4u
        : 3u; // 20-bit & 24-bit both output 3-byte little-endian signed PCM

    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jint JNICALL
Java_com_anuj_obsidian_util_AlacNativeDecoder_nativeDecodePacket(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jbyteArray packetData,
    jint packetLength,
    jbyteArray outPcm,
    jint maxFrames
) {
    auto* session = reinterpret_cast<NativeAlacSession*>(handle);
    if (session == nullptr || packetData == nullptr || outPcm == nullptr) {
        return -1;
    }
    if (packetLength <= 0 || maxFrames <= 0) {
        return -2;
    }

    const jsize packetArrLen = env->GetArrayLength(packetData);
    if (packetLength > packetArrLen) {
        return -3;
    }

    const uint32_t cappedFrames =
        (static_cast<uint32_t>(maxFrames) > session->frameLength)
            ? session->frameLength
            : static_cast<uint32_t>(maxFrames);

    const uint64_t requiredOutBytes =
        static_cast<uint64_t>(cappedFrames) *
        static_cast<uint64_t>(session->numChannels) *
        static_cast<uint64_t>(session->bytesPerSample);
    const jsize outArrLen = env->GetArrayLength(outPcm);
    if (requiredOutBytes > static_cast<uint64_t>(outArrLen)) {
        return -4;
    }

    const size_t neededPaddedSize = static_cast<size_t>(packetLength) + kPacketGuardPaddingBytes;
    if (session->paddedPacket.size() < neededPaddedSize) {
        session->paddedPacket.resize(neededPaddedSize);
    }

    env->GetByteArrayRegion(
        packetData,
        0,
        packetLength,
        reinterpret_cast<jbyte*>(session->paddedPacket.data())
    );
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -5;
    }
    memset(session->paddedPacket.data() + packetLength, 0, kPacketGuardPaddingBytes);

    jbyte* outBytes = env->GetByteArrayElements(outPcm, nullptr);
    if (outBytes == nullptr) {
        return -6;
    }

    BitBuffer bitBuf;
    BitBufferInit(&bitBuf, session->paddedPacket.data(), static_cast<uint32_t>(packetLength));

    uint32_t decodedFrames = 0;
    const int32_t status = session->decoder.Decode(
        &bitBuf,
        reinterpret_cast<uint8_t*>(outBytes),
        cappedFrames,
        session->numChannels,
        &decodedFrames
    );

    if (status == ALAC_noErr && decodedFrames > 0 && decodedFrames <= cappedFrames) {
        RemapChannelsAlacToWaveInPlace(
            reinterpret_cast<uint8_t*>(outBytes),
            decodedFrames,
            session->numChannels,
            session->bytesPerSample
        );
        env->ReleaseByteArrayElements(outPcm, outBytes, 0);
        return static_cast<jint>(decodedFrames);
    }

    env->ReleaseByteArrayElements(outPcm, outBytes, JNI_ABORT);
    return (status < 0) ? static_cast<jint>(status) : -7;
}

JNIEXPORT void JNICALL
Java_com_anuj_obsidian_util_AlacNativeDecoder_nativeDestroy(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* session = reinterpret_cast<NativeAlacSession*>(handle);
    delete session;
}

} // extern "C"
