#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cmath>
#include <cstring>
#include <string>
#include <sstream>
#include <vector>

#include <ogg/ogg.h>
#include <theora/theoradec.h>

namespace {
struct StreamState {
    int serial = 0;
    bool initialized = false;
    bool rejected = false;
    bool candidate = false;
    int headers = 0;
    ogg_stream_state ogg{};
    th_info info{};
    th_comment comment{};
    th_setup_info* setup = nullptr;
    th_dec_ctx* decoder = nullptr;

    explicit StreamState(int value) : serial(value) {
        initialized = ogg_stream_init(&ogg, serial) == 0;
        th_info_init(&info);
        th_comment_init(&comment);
    }
    ~StreamState() {
        if (decoder) th_decode_free(decoder);
        if (setup) th_setup_free(setup);
        th_comment_clear(&comment);
        th_info_clear(&info);
        if (initialized) ogg_stream_clear(&ogg);
    }
};

void throwJavaError(JNIEnv* env, const std::string& message) {
    jclass errorClass = env->FindClass("java/lang/IllegalStateException");
    if (errorClass) { env->ThrowNew(errorClass, message.c_str()); env->DeleteLocalRef(errorClass); }
}

inline uint8_t clamp8(int value) {
    return static_cast<uint8_t>(std::max(0, std::min(255, value)));
}

std::vector<uint8_t> makeRgb(const th_ycbcr_buffer& yuv, const th_info& info, int maxDimension,
                             int& outWidth, int& outHeight) {
    const int sourceWidth = static_cast<int>(info.pic_width);
    const int sourceHeight = static_cast<int>(info.pic_height);
    if (sourceWidth <= 0 || sourceHeight <= 0 || sourceWidth > 8192 || sourceHeight > 8192) return {};
    const float scale = std::min(1.0f, static_cast<float>(maxDimension) /
        static_cast<float>(std::max(sourceWidth, sourceHeight)));
    outWidth = std::max(1, static_cast<int>(sourceWidth * scale));
    outHeight = std::max(1, static_cast<int>(sourceHeight * scale));
    std::vector<uint8_t> rgb(static_cast<size_t>(outWidth) * outHeight * 3);

    int chromaShiftX = 0, chromaShiftY = 0;
    if (info.pixel_fmt == TH_PF_420) { chromaShiftX = 1; chromaShiftY = 1; }
    else if (info.pixel_fmt == TH_PF_422) { chromaShiftX = 1; }
    else if (info.pixel_fmt != TH_PF_444) return {};

    const int cropX = static_cast<int>(info.pic_x);
    const int cropY = static_cast<int>(info.pic_y);
    if (!yuv[0].data || !yuv[1].data || !yuv[2].data ||
        yuv[0].stride < yuv[0].width || yuv[1].stride < yuv[1].width ||
        yuv[2].stride < yuv[2].width || yuv[0].width <= 0 ||
        yuv[1].width <= 0 || yuv[2].width <= 0 ||
        yuv[0].height <= 0 || yuv[1].height <= 0 || yuv[2].height <= 0 ||
        cropX < 0 || cropY < 0 ||
        cropX + sourceWidth > yuv[0].width || cropY + sourceHeight > yuv[0].height) return {};
    const int chromaWidth = (sourceWidth + (1 << chromaShiftX) - 1) >> chromaShiftX;
    const int chromaHeight = (sourceHeight + (1 << chromaShiftY) - 1) >> chromaShiftY;
    if (chromaWidth <= 0 || chromaHeight <= 0 ||
        chromaWidth > yuv[1].width || chromaWidth > yuv[2].width ||
        chromaHeight > yuv[1].height || chromaHeight > yuv[2].height) return {};
    for (int dy = 0; dy < outHeight; ++dy) {
        const int sy = cropY + std::min(sourceHeight - 1, dy * sourceHeight / outHeight);
        const int yRow = sy;
        const int cRow = sy >> chromaShiftY;
        if (yRow >= yuv[0].height || cRow >= yuv[1].height || cRow >= yuv[2].height) return {};
        for (int dx = 0; dx < outWidth; ++dx) {
            const int sx = cropX + std::min(sourceWidth - 1, dx * sourceWidth / outWidth);
            const int cCol = sx >> chromaShiftX;
            if (sx >= yuv[0].width || cCol >= yuv[1].width || cCol >= yuv[2].width) return {};
            const int yValue = yuv[0].data[yRow * yuv[0].stride + sx];
            const int uValue = yuv[1].data[cRow * yuv[1].stride + cCol];
            const int vValue = yuv[2].data[cRow * yuv[2].stride + cCol];
            const int c = std::max(0, yValue - 16);
            const int d = uValue - 128;
            const int e = vValue - 128;
            const size_t offset = (static_cast<size_t>(dy) * outWidth + dx) * 3;
            rgb[offset] = clamp8((298 * c + 409 * e + 128) >> 8);
            rgb[offset + 1] = clamp8((298 * c - 100 * d - 208 * e + 128) >> 8);
            rgb[offset + 2] = clamp8((298 * c + 516 * d + 128) >> 8);
        }
    }
    return rgb;
}
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_studio_zypher_rendernode_TheoraDecoder_nativeDecodeFrames(
        JNIEnv* env, jobject /* this */, jstring path, jint maxFrames, jint maxDimension) {
    if (!path) return nullptr;
    const char* rawPath = env->GetStringUTFChars(path, nullptr);
    if (!rawPath) return nullptr;
    FILE* input = std::fopen(rawPath, "rb");
    env->ReleaseStringUTFChars(path, rawPath);
    if (!input) { throwJavaError(env, "Theora-Datei konnte nativ nicht geöffnet werden."); return nullptr; }

    const int frameLimit = std::max(2, std::min(500, static_cast<int>(maxFrames)));
    const int dimensionLimit = std::max(32, std::min(256, static_cast<int>(maxDimension)));
    ogg_sync_state sync{};
    if (ogg_sync_init(&sync) != 0) { std::fclose(input); throwJavaError(env, "libogg konnte den Synchronisationspuffer nicht initialisieren."); return nullptr; }
    std::vector<StreamState*> streams;
    std::vector<jbyteArray> frames;
    std::vector<size_t> frameOrder;
    int decodedFrames = 0;
    int pageCount = 0, syncErrors = 0, packetCount = 0, headerErrors = 0, decoderAllocErrors = 0;
    int packetDecodeErrors = 0, ycbcrErrors = 0, rgbErrors = 0;
    size_t candidateFrames = 0;
    uint64_t maxTimestampUs = 0;
    int outputFpsNum = 0, outputFpsDen = 1;
    uint32_t reservoirState = 0x5a17c9e3u;
    bool stop = false;
    bool inputReachedEof = false;
    bool inputReadError = false;

    while (!stop) {
        char* buffer = ogg_sync_buffer(&sync, 64 * 1024);
        if (!buffer) { stop = true; break; }
        const long bytes = static_cast<long>(std::fread(buffer, 1, 64 * 1024, input));
        if (bytes <= 0) {
            inputReadError = std::ferror(input) != 0;
            inputReachedEof = std::feof(input) != 0 && !inputReadError;
            break;
        }
        ogg_sync_wrote(&sync, bytes);
        ogg_page page{};
        int pageResult = 0;
        while (!stop && (pageResult = ogg_sync_pageout(&sync, &page)) != 0) {
            if (pageResult < 0) { ++syncErrors; continue; }
            ++pageCount;
            const int serial = ogg_page_serialno(&page);
            StreamState* stream = nullptr;
            for (auto* candidate : streams) if (candidate->serial == serial) { stream = candidate; break; }
            if (!stream && ogg_page_bos(&page)) {
                stream = new StreamState(serial);
                if (!stream->initialized) { delete stream; stream = nullptr; }
                else streams.push_back(stream);
            }
            if (!stream || stream->rejected) continue;
            if (ogg_stream_pagein(&stream->ogg, &page) != 0) { ++packetDecodeErrors; continue; }
            ogg_packet packet{};
            int packetResult = 0;
            while (!stop && (packetResult = ogg_stream_packetout(&stream->ogg, &packet)) != 0) {
                if (packetResult < 0) { ++packetDecodeErrors; continue; }
                ++packetCount;
                if (!stream->candidate) {
                    if (packet.bytes < 7 || static_cast<uint8_t>(packet.packet[0]) != 0x80 ||
                        std::memcmp(packet.packet + 1, "theora", 6) != 0) {
                        stream->rejected = true;
                        break;
                    }
                    stream->candidate = true;
                }
                if (stream->headers < 3) {
                    const int headerResult = th_decode_headerin(&stream->info, &stream->comment,
                                                                 &stream->setup, &packet);
                    if (headerResult <= 0) { ++headerErrors; stream->rejected = true; break; }
                    ++stream->headers;
                    if (stream->headers == 3) {
                        stream->decoder = th_decode_alloc(&stream->info, stream->setup);
                        if (stream->setup) { th_setup_free(stream->setup); stream->setup = nullptr; }
                        if (!stream->decoder) { ++decoderAllocErrors; stream->rejected = true; break; }
                    }
                    continue;
                }
                if (!stream->decoder) continue;
                ogg_int64_t granulePosition = -1;
                const int decodeResult = th_decode_packetin(stream->decoder, &packet, &granulePosition);
                if (decodeResult < 0) { ++packetDecodeErrors; continue; }
                ++decodedFrames;
                const int fpsNum = std::max(1, static_cast<int>(stream->info.fps_numerator));
                const int fpsDen = std::max(1, static_cast<int>(stream->info.fps_denominator));
                outputFpsNum = fpsNum;
                outputFpsDen = fpsDen;
                double frameSeconds = granulePosition >= 0 ? th_granule_time(stream->decoder, granulePosition) : -1.0;
                if (!std::isfinite(frameSeconds) || frameSeconds < 0.0) {
                    frameSeconds = static_cast<double>(decodedFrames - 1) * fpsDen / fpsNum;
                }
                const uint64_t timestampUs = static_cast<uint64_t>(std::max(0.0, frameSeconds) * 1000000.0);
                maxTimestampUs = std::max(maxTimestampUs, timestampUs);
                const int sampleEvery = std::max(1, fpsNum / (2 * fpsDen));
                if (decodedFrames % sampleEvery != 0) continue;

                th_ycbcr_buffer yuv{};
                if (th_decode_ycbcr_out(stream->decoder, yuv) != 0) { ++ycbcrErrors; continue; }
                int width = 0, height = 0;
                const std::vector<uint8_t> rgb = makeRgb(yuv, stream->info, dimensionLimit, width, height);
                if (rgb.empty()) { ++rgbErrors; continue; }
                std::vector<uint8_t> payload(40 + rgb.size());
                payload[0] = static_cast<uint8_t>(width & 0xff);
                payload[1] = static_cast<uint8_t>((width >> 8) & 0xff);
                payload[2] = static_cast<uint8_t>((width >> 16) & 0xff);
                payload[3] = static_cast<uint8_t>((width >> 24) & 0xff);
                payload[4] = static_cast<uint8_t>(height & 0xff);
                payload[5] = static_cast<uint8_t>((height >> 8) & 0xff);
                payload[6] = static_cast<uint8_t>((height >> 16) & 0xff);
                payload[7] = static_cast<uint8_t>((height >> 24) & 0xff);
                const int sourceWidth = static_cast<int>(stream->info.pic_width);
                const int sourceHeight = static_cast<int>(stream->info.pic_height);
                std::memcpy(payload.data() + 8, &sourceWidth, sizeof(sourceWidth));
                std::memcpy(payload.data() + 12, &sourceHeight, sizeof(sourceHeight));
                std::memcpy(payload.data() + 16, &timestampUs, sizeof(timestampUs));
                std::memcpy(payload.data() + 24, &fpsNum, sizeof(fpsNum));
                std::memcpy(payload.data() + 28, &fpsDen, sizeof(fpsDen));
                const uint64_t durationPlaceholder = 0;
                std::memcpy(payload.data() + 32, &durationPlaceholder, sizeof(durationPlaceholder));
                std::memcpy(payload.data() + 40, rgb.data(), rgb.size());
                ++candidateFrames;
                jbyteArray frame = env->NewByteArray(static_cast<jsize>(payload.size()));
                if (!frame) { stop = true; break; }
                env->SetByteArrayRegion(frame, 0, static_cast<jsize>(payload.size()), reinterpret_cast<const jbyte*>(payload.data()));
                if (env->ExceptionCheck()) { env->DeleteLocalRef(frame); stop = true; break; }
                jbyteArray retainedFrame = static_cast<jbyteArray>(env->NewGlobalRef(frame));
                env->DeleteLocalRef(frame);
                if (!retainedFrame) { stop = true; break; }
                if (frames.size() < static_cast<size_t>(frameLimit)) {
                    frames.push_back(retainedFrame);
                    frameOrder.push_back(candidateFrames);
                } else {
                    // Reservoir sampling keeps representative frames from the entire clip
                    // while bounding native/JNI memory to maxFrames thumbnails.
                    reservoirState ^= reservoirState << 13;
                    reservoirState ^= reservoirState >> 17;
                    reservoirState ^= reservoirState << 5;
                    const size_t slot = static_cast<size_t>(reservoirState) % candidateFrames;
                    if (slot < static_cast<size_t>(frameLimit)) {
                        env->DeleteGlobalRef(frames[slot]);
                        frames[slot] = retainedFrame;
                        frameOrder[slot] = candidateFrames;
                    } else {
                        env->DeleteGlobalRef(retainedFrame);
                    }
                }
            }
        }
    }

    for (auto* stream : streams) delete stream;
    ogg_sync_clear(&sync);
    std::fclose(input);

    const uint64_t frameDurationUs = outputFpsNum > 0 ? (1000000ULL * static_cast<uint64_t>(outputFpsDen)) / static_cast<uint64_t>(outputFpsNum) : 0ULL;
    const uint64_t durationUs = maxTimestampUs + frameDurationUs;
    for (jbyteArray frame : frames) {
        jbyte durationBytes[8];
        std::memcpy(durationBytes, &durationUs, sizeof(durationUs));
        env->SetByteArrayRegion(frame, 32, 8, durationBytes);
    }

    std::vector<size_t> order(frames.size());
    for (size_t i = 0; i < order.size(); ++i) order[i] = i;
    std::sort(order.begin(), order.end(), [&](size_t left, size_t right) {
        return frameOrder[left] < frameOrder[right];
    });
    if (frames.size() < 2 || !inputReachedEof) {
        std::ostringstream detail;
        detail << "Native Theora-Decodierung lieferte weniger als zwei Frames oder erreichte nicht das Dateiende (eof=" << inputReachedEof
               << ", readError=" << inputReadError << ", pages=" << pageCount
               << ", syncErrors=" << syncErrors << ", streams=" << streams.size() << ", packets=" << packetCount
               << ", headerErrors=" << headerErrors << ", decoderAllocErrors=" << decoderAllocErrors
               << ", packetDecodeErrors=" << packetDecodeErrors << ", decodedFrames=" << decodedFrames
               << ", ycbcrErrors=" << ycbcrErrors << ", rgbErrors=" << rgbErrors << ").";
        for (jbyteArray frame : frames) env->DeleteGlobalRef(frame);
        throwJavaError(env, detail.str());
        return nullptr;
    }
    jclass byteArrayClass = env->FindClass("[B");
    if (!byteArrayClass) {
        for (jbyteArray frame : frames) env->DeleteGlobalRef(frame);
        return nullptr;
    }
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(frames.size()), byteArrayClass, nullptr);
    if (!result) {
        for (jbyteArray frame : frames) env->DeleteGlobalRef(frame);
        env->DeleteLocalRef(byteArrayClass);
        return nullptr;
    }
    bool copyFailed = false;
    for (jsize i = 0; i < static_cast<jsize>(order.size()); ++i) {
        const size_t index = order[static_cast<size_t>(i)];
        env->SetObjectArrayElement(result, i, frames[index]);
        if (env->ExceptionCheck()) { copyFailed = true; break; }
    }
    for (jbyteArray frame : frames) env->DeleteGlobalRef(frame);
    env->DeleteLocalRef(byteArrayClass);
    if (copyFailed) {
        env->DeleteLocalRef(result);
        return nullptr;
    }
    return result;
}
