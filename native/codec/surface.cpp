// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
#include "decoder.h"
#include "diagnostics.h"
#include <android/native_window_jni.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <sys/system_properties.h>

struct SurfaceDecoder {
    HrDecoder *decoder;
    ANativeWindow *window;
    int width, height;
    int expectedWidth, expectedHeight;
    unsigned calibration;
    HrCodecStats stats;
};

static int failure(SurfaceDecoder *state, HrCodecEvent stage, int result) {
    hr_codec_event(&state->stats, stage, result, NULL);
    return -1;
}

static uint8_t clamp(int value) {
    return static_cast<uint8_t>(value < 0 ? 0 : value > 255 ? 255 : value);
}

static SurfaceDecoder *fromHandle(jlong handle) {
    return reinterpret_cast<SurfaceDecoder *>(static_cast<intptr_t>(handle));
}

static void calibration_rgba(ANativeWindow_Buffer &buffer, int width, int height, unsigned frame) {
    // The test uses the same producer buffer and consumer texture as decoded video.
    const int side = width / 10 > 0 ? width / 10 : 1;
    const int left = (width - side) * (frame - 1) / 63;
    uint32_t *row = static_cast<uint32_t *>(buffer.bits);
    for (int y = 0; y < height; ++y, row += buffer.stride) {
        const uint32_t grey = y < height / 2 ? 0xff262626 : 0xff484848;
        const bool center = y >= height / 3 && y < 2 * height / 3;
        for (int x = 0; x < width; ++x)
            row[x] = center && x >= left && x < left + side ? 0xfff07020
                : x < side ? 0xff2080e0 : grey;
    }
}

static jlong createSurfaceDecoder(JNIEnv *env, jobject surface, jint width, jint height, bool auxiliary) {
    if (!hr_decoder_dimensions_supported(width, height, auxiliary)) return 0;
    SurfaceDecoder *state = static_cast<SurfaceDecoder *>(calloc(1, sizeof(SurfaceDecoder)));
    if (!state) {
        if (surface) {
            HrCodecStats stats = {};
            stats.auxiliary = auxiliary;
            hr_codec_event(&stats, HR_CODEC_CREATE, -1, NULL);
        }
        return 0;
    }
    state->expectedWidth = width;
    state->expectedHeight = height;
    state->stats.auxiliary = auxiliary;
    state->decoder = auxiliary ? hr_decoder_create_aux(width, height) : hr_decoder_create(width, height);
    if (surface) state->window = ANativeWindow_fromSurface(env, surface);
    if (!state->decoder || (surface && !state->window)) {
        if (surface) hr_codec_event(&state->stats, HR_CODEC_CREATE, -1, NULL);
        hr_decoder_destroy(state->decoder);
        if (state->window) ANativeWindow_release(state->window);
        free(state);
        return 0;
    }
    if (surface) {
        __system_property_set(auxiliary ? "sys.ehr.aa.colors" : "sys.ehr.colors", "");
        __system_property_set(auxiliary ? "sys.ehr.aa.order" : "sys.ehr.order", "");
    }
    return reinterpret_cast<intptr_t>(state);
}

extern "C" JNIEXPORT jlong JNICALL
Java_ev_homeroutes_Video_decoderCreate(JNIEnv *env, jclass, jobject surface, jint width, jint height) {
    return createSurfaceDecoder(env, surface, width, height, false);
}

extern "C" JNIEXPORT jlong JNICALL
Java_ev_homeroutes_Video_decoderCreateAa(JNIEnv *env, jclass, jobject surface, jint width, jint height) {
    return createSurfaceDecoder(env, surface, width, height, true);
}

extern "C" JNIEXPORT jint JNICALL
Java_ev_homeroutes_Video_decoderDecode(JNIEnv *env, jclass, jlong handle, jobject input, jint size) {
    SurfaceDecoder *state = fromHandle(handle);
    if (!state || !state->window) return -1;
    hr_codec_event(&state->stats, HR_CODEC_INPUT, 0, NULL);
    if (size < 0) return failure(state, HR_CODEC_DATA, -1);
    const uint8_t *data = NULL;
    if (input) {
        jlong capacity = env->GetDirectBufferCapacity(input);
        data = static_cast<const uint8_t *>(env->GetDirectBufferAddress(input));
        if (!data || capacity < size) return failure(state, HR_CODEC_DATA, -1);
    } else if (size) return failure(state, HR_CODEC_DATA, -1);
    HrPicture picture;
    int result = hr_decoder_decode(state->decoder, data, size, &picture);
    if (result < 0) return failure(state, HR_CODEC_DECODE, result);
    if (result == 0) {
        hr_codec_event(&state->stats, HR_CODEC_BUFFERED, 0, NULL);
        return 0;
    }
    if (picture.width != state->expectedWidth || picture.height != state->expectedHeight)
        return failure(state, HR_CODEC_BOUNDS, -1);
    hr_codec_event(&state->stats, HR_CODEC_DECODED, 0, &picture);
    if (state->width != picture.width || state->height != picture.height) {
        int geometry = ANativeWindow_setBuffersGeometry(state->window, picture.width, picture.height,
                                                        WINDOW_FORMAT_RGBA_8888);
        if (geometry != 0) return failure(state, HR_CODEC_GEOMETRY, geometry);
        state->width = picture.width;
        state->height = picture.height;
    }
    ANativeWindow_Buffer buffer;
    int locked = ANativeWindow_lock(state->window, &buffer, NULL);
    if (locked != 0) return failure(state, HR_CODEC_LOCK, locked);
    if (!buffer.bits || buffer.format != WINDOW_FORMAT_RGBA_8888 || buffer.width < picture.width
            || buffer.height < picture.height || buffer.stride < picture.width) {
        if (ANativeWindow_unlockAndPost(state->window) == 0)
            hr_codec_event(&state->stats, HR_CODEC_POSTED, 0, NULL);
        return failure(state, HR_CODEC_BOUNDS, -1);
    }
    if (!state->stats.auxiliary && !state->calibration) {
        char arm[PROP_VALUE_MAX];
        if (__system_property_get("sys.ehr.pattern", arm) == 1 && arm[0] == '1'
                && __system_property_set("sys.ehr.pattern", "") == 0) state->calibration = 1;
    }
    bool calibration = state->calibration != 0;
    if (calibration) {
        calibration_rgba(buffer, picture.width, picture.height, state->calibration);
        state->calibration = state->calibration == 64 ? 0 : state->calibration + 1;
        result = 0;
    } else {
        result = hr_picture_rgba(&picture, static_cast<uint8_t *>(buffer.bits), buffer.stride);
    }
    int posted = ANativeWindow_unlockAndPost(state->window);
    if (posted == 0) hr_codec_event(&state->stats, HR_CODEC_POSTED, 0, NULL);
    if (result != 0) return failure(state, HR_CODEC_CONVERT, result);
    if (posted != 0) return failure(state, HR_CODEC_POST, posted);
    return calibration ? 2 : 1;
}

extern "C" JNIEXPORT void JNICALL
Java_ev_homeroutes_Video_decoderEndCalibration(JNIEnv *, jclass, jlong handle) {
    SurfaceDecoder *state = fromHandle(handle);
    if (state) state->calibration = 0;
}

// AVC screen video is 8-bit I420; write directly into the producer buffer.
int hr_picture_rgba(const HrPicture *picture, uint8_t *pixels, int stride) {
    if (!picture || !pixels || !picture->plane[0] || !picture->plane[1] || !picture->plane[2]
            || picture->width <= 0 || picture->height <= 0
            || picture->width > 4096 || picture->height > 4096
            || (picture->width & 1) || (picture->height & 1)
            || stride < picture->width || picture->stride[0] < picture->width
            || picture->stride[1] < picture->width / 2) return -1;
    static const int conversion[][6] = {
        // Y offset, Y scale, Cr to R, Cb/Cr to G, Cb to B. Coefficients are scaled by 256.
        {16, 298, 409, 100, 208, 516}, {0, 256, 359, 88, 183, 454},
        {16, 298, 459,  55, 136, 541}, {0, 256, 403, 48, 120, 475},
    };
    const unsigned mode = static_cast<unsigned>(picture->color);
    const int *c = conversion[mode <= HR_709_FULL ? mode : HR_601_LIMITED];
    for (int y = 0; y < picture->height; ++y) {
        const uint8_t *luma = picture->plane[0] + y * picture->stride[0];
        const uint8_t *u = picture->plane[1] + (y / 2) * picture->stride[1];
        const uint8_t *v = picture->plane[2] + (y / 2) * picture->stride[1];
        uint8_t *rgba = pixels + y * stride * 4;
        for (int x = 0; x < picture->width; ++x) {
            int scaledY = c[1] * (static_cast<int>(luma[x]) - c[0]) + 128;
            int d = static_cast<int>(u[x / 2]) - 128;
            int e = static_cast<int>(v[x / 2]) - 128;
            rgba[x * 4] = clamp((scaledY + c[2] * e) >> 8);
            rgba[x * 4 + 1] = clamp((scaledY - c[3] * d - c[4] * e) >> 8);
            rgba[x * 4 + 2] = clamp((scaledY + c[5] * d) >> 8);
            rgba[x * 4 + 3] = 255;
        }
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_ev_homeroutes_Video_decoderDestroy(JNIEnv *, jclass, jlong handle) {
    SurfaceDecoder *state = fromHandle(handle);
    if (!state) return;
    if (state->window) hr_codec_event(&state->stats, HR_CODEC_STOP, 0, NULL);
    hr_decoder_destroy(state->decoder);
    if (state->window) ANativeWindow_release(state->window);
    free(state);
}
