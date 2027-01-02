// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
#include "decoder.h"
extern "C" {
#include "libavcodec/avcodec.h"
#include "libavutil/log.h"
#include "libavutil/mem.h"
}
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/system_properties.h>

struct ColorSignal {
    int format, full, primaries, transfer, matrix;
};

struct HrDecoder {
    AVCodecContext *codec;
    AVFrame *frame;
    AVPacket *packet;
    uint8_t *pending;
    int pending_size;
    bool draining, auxiliary;
    int width, height;
    ColorSignal color;
    bool hasColor;
    int colorMode;
    unsigned input, output, idrs, lastIdr, source, gaps, backward, repeats, unknown;
};

static constexpr int mixedColor = HR_709_FULL + 1;

static int merge_color(int mode, const ColorSignal &sps) {
    int next = HR_601_LIMITED;
    if (sps.matrix == 1) {
        next = sps.full == 1 ? HR_709_FULL : HR_709_LIMITED;
    } else if (sps.matrix == -1 || sps.matrix == 2 || sps.matrix == 5 || sps.matrix == 6) {
        next = sps.full == 1 ? HR_601_FULL : HR_601_LIMITED;
    }
    // If the stream signals conflicting SPS settings, the most recent SPS alone cannot identify the active one.
    return mode < 0 || mode == next ? next : mixedColor;
}

static unsigned display_count(unsigned value) { return value <= 999999 ? value : 999999; }

static void publish_order(const HrDecoder *d, bool ended) {
    char value[PROP_VALUE_MAX];
    snprintf(value, sizeof(value), "%sau=%u idr=%u last=%u out=%u seq=%u g/b/d/u=%u/%u/%u/%u",
             ended ? "end " : "", display_count(d->input), display_count(d->idrs),
             display_count(d->lastIdr), display_count(d->output), display_count(d->source),
             display_count(d->gaps), display_count(d->backward), display_count(d->repeats),
             display_count(d->unknown));
    __system_property_set(d->auxiliary ? "sys.ehr.aa.order" : "sys.ehr.order", value);
}

static void track_output(HrDecoder *d, unsigned sequence) {
    ++d->output;
    if (sequence == 0 || sequence > d->input) {
        ++d->unknown;
        return;
    }
    if (d->source) {
        if (sequence > d->source + 1) ++d->gaps;
        else if (sequence < d->source) ++d->backward;
        else if (sequence == d->source) ++d->repeats;
    }
    d->source = sequence;
}

// OpenH264's SPS parser mutates decoder state; preflight must finish before any AU reaches it.
struct SpsBits {
    const uint8_t *next, *end;
    unsigned byte, left, zeros;
    bool ok;

    SpsBits(const uint8_t *data, int size)
        : next(data), end(data + size), byte(0), left(0), zeros(0), ok(true) {}

    unsigned bits(unsigned count) {
        unsigned value = 0;
        while (count-- && ok) {
            if (!left) {
                if (next == end) { ok = false; break; }
                byte = *next++;
                if (zeros == 2) {
                    if (byte == 3) {
                        if (next == end || *next > 3) { ok = false; break; }
                        byte = *next++;
                        zeros = 0;
                    } else if (byte < 3) { ok = false; break; }
                }
                zeros = byte == 0 ? zeros + 1 : 0;
                left = 8;
            }
            value = (value << 1) | ((byte >> --left) & 1);
        }
        return value;
    }

    unsigned ue(unsigned limit = 0xfffffffeU) {
        unsigned zeros = 0;
        while (ok && !bits(1)) {
            if (++zeros > 31) { ok = false; return 0; }
        }
        unsigned value = ((1U << zeros) - 1) + bits(zeros);
        if (!ok || value > limit) { ok = false; return 0; }
        return value;
    }

    int se() {
        unsigned value = ue();
        return value & 1 ? static_cast<int>((value + 1) / 2) : -static_cast<int>(value / 2);
    }

    bool finish() {
        if (bits(1) != 1) return false;
        while (left && ok) if (bits(1)) return false;
        return ok && next == end;
    }
};

static void hrd(SpsBits &b) {
    unsigned count = b.ue(31) + 1;
    b.bits(8); // bit_rate_scale, cpb_size_scale
    for (unsigned i = 0; i < count && b.ok; ++i) {
        b.ue(); b.ue(); b.bits(1);
    }
    b.bits(20); // delay and time-offset lengths
}

static void vui(SpsBits &b, ColorSignal &signal) {
    if (b.bits(1)) {
        unsigned aspect = b.bits(8);
        if (aspect == 255) {
            b.bits(16); b.bits(16); // A zero SAR dimension means unspecified.
        } else if (aspect > 16) b.ok = false;
    }
    if (b.bits(1)) b.bits(1); // overscan
    if (b.bits(1)) {
        signal.format = b.bits(3);
        signal.full = b.bits(1);
        if (b.bits(1)) {
            signal.primaries = b.bits(8);
            signal.transfer = b.bits(8);
            signal.matrix = b.bits(8);
        }
    }
    if (b.bits(1)) { b.ue(5); b.ue(5); } // chroma sample location
    if (b.bits(1)) {
        unsigned units = b.bits(32), scale = b.bits(32);
        if (!units || !scale) b.ok = false;
        b.bits(1);
    }
    bool nalHrd = b.bits(1) != 0;
    if (nalHrd) hrd(b);
    bool vclHrd = b.bits(1) != 0;
    if (vclHrd) hrd(b);
    if (nalHrd || vclHrd) b.bits(1);
    b.bits(1); // pic_struct_present_flag
    if (b.bits(1)) {
        b.bits(1);
        b.ue(16); b.ue(16); b.ue(16); b.ue(16);
        unsigned reorder = b.ue(16), buffering = b.ue(16);
        if (reorder > buffering) b.ok = false;
    }
}

static bool supported_sps(const uint8_t *data, int size, int width, int height, ColorSignal &signal) {
    SpsBits b(data, size);
    unsigned profile = b.bits(8), constraints = b.bits(8), level = b.bits(8);
    if ((profile != 66 && profile != 77 && profile != 100) || (constraints & 3)) return false;
    switch (level) {
        case 9: case 10: case 11: case 12: case 13: case 20: case 21: case 22:
        case 30: case 31: case 32: case 40: case 41: case 42: case 50: case 51: case 52:
            break;
        default: return false;
    }
    b.ue(31); // seq_parameter_set_id
    if (profile == 100) {
        if (b.ue(1) != 1) return false; // 4:2:0 only
        b.ue(0); b.ue(0); // 8-bit luma/chroma
        b.bits(1); // qpprime_y_zero_transform_bypass_flag
        if (b.bits(1)) {
            for (unsigned i = 0; i < 8 && b.ok; ++i) {
                if (!b.bits(1)) continue;
                int last = 8, next = 8;
                for (unsigned j = 0; j < (i < 6 ? 16U : 64U) && b.ok; ++j) {
                    if (next) {
                        int delta = b.se();
                        if (delta < -128 || delta > 127) return false;
                        next = (last + delta + 256) & 255;
                    }
                    if (next) last = next;
                }
            }
        }
    }
    b.ue(12); // log2_max_frame_num_minus4
    unsigned order = b.ue(2);
    if (order == 0) b.ue(12);
    if (order == 1) {
        b.bits(1); b.se(); b.se();
        unsigned count = b.ue(255);
        for (unsigned i = 0; i < count && b.ok; ++i) b.se();
    }
    b.ue(16); // max_num_ref_frames
    b.bits(1); // gaps_in_frame_num_value_allowed_flag
    unsigned codedWidth = (b.ue((width + 15) / 16 - 1) + 1) * 16;
    unsigned codedHeight = (b.ue((height + 15) / 16 - 1) + 1) * 16;
    if (!b.bits(1)) return false; // progressive only
    b.bits(1); // direct_8x8_inference_flag
    unsigned left = 0, right = 0, top = 0, bottom = 0;
    if (b.bits(1)) {
        left = b.ue(codedWidth / 2); right = b.ue(codedWidth / 2);
        top = b.ue(codedHeight / 2); bottom = b.ue(codedHeight / 2);
    }
    if (!b.ok || (left + right) * 2 >= codedWidth || (top + bottom) * 2 >= codedHeight
            || codedWidth - (left + right) * 2 != static_cast<unsigned>(width)
            || codedHeight - (top + bottom) * 2 != static_cast<unsigned>(height)) return false;
    if (b.bits(1)) vui(b, signal);
    return b.finish();
}

static int start_code(const uint8_t *data, int size, int from) {
    for (int i = from; i + 2 < size; ++i)
        if (!data[i] && !data[i + 1] && data[i + 2] == 1) return i;
    return size;
}

static bool supported_access_unit(const uint8_t *data, int size, int width, int height,
                                  ColorSignal &signal, bool &hasSps, int &mode, unsigned &pictureKind) {
    int start = start_code(data, size, 0);
    if (start == size) return false;
    for (int i = 0; i < start; ++i) if (data[i]) return false;
    unsigned slices = 0;
    const unsigned maxSlices = ((width + 15) / 16) * ((height + 15) / 16);
    while (start < size) {
        int begin = start + 3;
        int next = start_code(data, size, begin);
        int end = next;
        while (end > begin && data[end - 1] == 0) --end; // Annex-B trailing_zero_8bits
        if (end <= begin || (data[begin] & 0x80)) return false;
        unsigned type = data[begin] & 31;
        switch (type) {
            case 7:
                signal = {-1, -1, -1, -1, -1};
                if (!(data[begin] & 0x60)
                        || !supported_sps(data + begin + 1, end - begin - 1, width, height, signal)) return false;
                hasSps = true;
                mode = merge_color(mode, signal);
                break;
            case 1: case 5:
                // Every supported slice contains at least one macroblock.
                if (++slices > maxSlices) return false;
                if (type > pictureKind) pictureKind = type;
                break;
            case 6: case 8: case 9: case 10: case 11: case 12:
                break;
            default: return false; // No subset/extension SPS or scalable/multiview slices.
        }
        start = next;
    }
    return true;
}

static HrDecoder *create(int width, int height, bool auxiliary) {
    if (!hr_decoder_dimensions_supported(width, height, auxiliary)) return NULL;
    HrDecoder *d = static_cast<HrDecoder *>(calloc(1, sizeof(HrDecoder)));
    if (!d) return NULL;
    d->width = width;
    d->height = height;
    d->auxiliary = auxiliary;
    d->colorMode = -1;
    const AVCodec *avc = avcodec_find_decoder(AV_CODEC_ID_H264);
    d->codec = avc ? avcodec_alloc_context3(avc) : NULL;
    d->frame = av_frame_alloc();
    d->packet = av_packet_alloc();
    if (!d->codec || !d->frame || !d->packet) { hr_decoder_destroy(d); return NULL; }
    d->codec->thread_count = 1;
    d->codec->max_pixels = ((width + 15) & ~15) * ((height + 15) & ~15);
    d->codec->err_recognition = AV_EF_EXPLODE;
    d->codec->error_concealment = 0;
    av_log_set_level(AV_LOG_QUIET);
    if (avcodec_open2(d->codec, avc, NULL) < 0) { hr_decoder_destroy(d); return NULL; }
    return d;
}

HrDecoder *hr_decoder_create(int width, int height) { return create(width, height, false); }
HrDecoder *hr_decoder_create_aux(int width, int height) { return create(width, height, true); }

static int submit(HrDecoder *d, const uint8_t *data, int size, unsigned kind, int mode) {
    if (!kind) {
        // FFmpeg expects a picture in each packet; prepend receiver headers to the next picture.
        if (size > 65536 - d->pending_size) return AVERROR_INVALIDDATA;
        uint8_t *pending = static_cast<uint8_t *>(av_realloc(d->pending, d->pending_size + size));
        if (!pending) return AVERROR(ENOMEM);
        d->pending = pending;
        memcpy(pending + d->pending_size, data, size);
        d->pending_size += size;
        return AVERROR(EAGAIN);
    }
    AVPacket *p = d->packet;
    int result = av_new_packet(p, d->pending_size + size);
    if (result < 0) return result;
    if (d->pending_size) memcpy(p->data, d->pending, d->pending_size);
    memcpy(p->data + d->pending_size, data, size);
    const unsigned color = mode < 0 || mode == mixedColor ? HR_601_LIMITED : mode;
    p->pts = (static_cast<int64_t>(++d->input) << 2) | color;
    if (kind == 5) { ++d->idrs; d->lastIdr = d->input; }
    int received = AVERROR(EAGAIN);
    result = avcodec_send_packet(d->codec, p);
    if (result == AVERROR(EAGAIN)) {
        received = avcodec_receive_frame(d->codec, d->frame);
        if (received >= 0) result = avcodec_send_packet(d->codec, p);
    }
    av_packet_unref(p);
    if (result < 0) return result == AVERROR(EAGAIN) ? AVERROR_INVALIDDATA : result;
    d->pending_size = 0;
    return received >= 0 ? received : avcodec_receive_frame(d->codec, d->frame);
}

int hr_decoder_decode(HrDecoder *d, const uint8_t *data, int size, HrPicture *picture) {
    if (!d || !picture || size < 0 || size > 4 * 1024 * 1024 || (!data && size)) return -1;
    memset(picture, 0, sizeof(*picture));
    if (data && d->draining) return -1;
    ColorSignal signal;
    bool hasSps = false;
    unsigned kind = 0;
    int mode = d->colorMode;
    if (data && !supported_access_unit(data, size, d->width, d->height, signal, hasSps, mode, kind)) return -1;
    int result;
    if (data) {
        result = submit(d, data, size, kind, mode);
    } else {
        if (!d->draining) {
            result = avcodec_send_packet(d->codec, NULL);
            if (result < 0 && result != AVERROR_EOF) return result;
            d->draining = true;
        }
        result = avcodec_receive_frame(d->codec, d->frame);
    }
    if (result < 0 && result != AVERROR(EAGAIN) && result != AVERROR_EOF) return result;
    d->colorMode = mode;
    if (hasSps && (!d->hasColor || memcmp(&signal, &d->color, sizeof(signal)) != 0)) {
        char value[PROP_VALUE_MAX];
        snprintf(value, sizeof(value), "fmt=%d full=%d pri=%d trc=%d mat=%d",
                 signal.format, signal.full, signal.primaries, signal.transfer, signal.matrix);
        __system_property_set(d->auxiliary ? "sys.ehr.aa.colors" : "sys.ehr.colors", value);
        d->color = signal;
        d->hasColor = true;
    }
    const bool checkpoint = kind == 5 || (kind && d->input % 64 == 0);
    if (result < 0) {
        if (checkpoint) publish_order(d, false);
        return 0;
    }
    const AVFrame *f = d->frame;
    if ((f->flags & AV_FRAME_FLAG_CORRUPT) || f->decode_error_flags
            || (f->format != AV_PIX_FMT_YUV420P && f->format != AV_PIX_FMT_YUVJ420P)
            || f->width != d->width || f->height != d->height || !f->data[0] || !f->data[1] || !f->data[2]
            || f->linesize[0] < f->width || f->linesize[1] < f->width / 2 || f->linesize[1] != f->linesize[2])
        return -1;
    memcpy(picture->plane, f->data, sizeof(picture->plane));
    picture->width = f->width;
    picture->height = f->height;
    picture->stride[0] = f->linesize[0];
    picture->stride[1] = f->linesize[1];
    const bool tagged = f->pts >= 4 && (f->pts >> 2) <= d->input;
    track_output(d, tagged ? static_cast<unsigned>(f->pts >> 2) : 0);
    picture->color = tagged ? static_cast<HrColorMode>(f->pts & 3) : HR_601_LIMITED;
    if (checkpoint || d->output == 1 || !data) publish_order(d, false);
    return 1;
}

void hr_decoder_destroy(HrDecoder *d) {
    if (!d) return;
    if (d->input) publish_order(d, true);
    av_packet_free(&d->packet);
    av_frame_free(&d->frame);
    avcodec_free_context(&d->codec);
    av_free(d->pending);
    free(d);
}
