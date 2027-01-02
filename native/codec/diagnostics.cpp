// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
#include "diagnostics.h"
#include <stdio.h>
#include <sys/system_properties.h>

static unsigned bounded_count(unsigned value) { return value > 999999 ? 999999 : value; }
static int bounded_size(int value) { return value < 0 ? 0 : value > 65535 ? 65535 : value; }
static bool checkpoint(unsigned value) { return value == 1 || (value && value % 256 == 0); }

void hr_codec_event(HrCodecStats *stats, HrCodecEvent event, int result, const HrPicture *picture) {
    static const char *const stages[] = {
        "create", "input", "buffered", "decoded", "posted", "data", "decode",
        "geometry", "lock", "bounds", "convert", "post"
    };
    bool publish = true;
    if (event != HR_CODEC_STOP) {
        stats->stage = event;
        stats->result = result;
    }
    switch (event) {
    case HR_CODEC_INPUT:
        stats->input = bounded_count(stats->input + 1);
        publish = checkpoint(stats->input);
        break;
    case HR_CODEC_BUFFERED:
        publish = checkpoint(stats->input);
        break;
    case HR_CODEC_DECODED:
        stats->decoded = bounded_count(stats->decoded + 1);
        stats->width = picture->width;
        stats->height = picture->height;
        stats->y_stride = picture->stride[0];
        stats->uv_stride = picture->stride[1];
        publish = checkpoint(stats->decoded);
        if (publish) {
            unsigned sum = 0;
            int low = 255, high = 0;
            // Validated decoder output is at most 4096x4096: the sum fits uint32.
            // Aggregate only, with no image copies or retained spatial samples.
            for (int y = 0; y < picture->height; ++y) {
                const uint8_t *row = picture->plane[0] + y * picture->stride[0];
                for (int x = 0; x < picture->width; ++x) {
                    int value = row[x];
                    if (value < low) low = value;
                    if (value > high) high = value;
                    sum += value;
                }
            }
            stats->y_min = low;
            stats->y_max = high;
            stats->y_mean = sum / (picture->width * picture->height);
        }
        break;
    case HR_CODEC_POSTED:
        stats->posted = bounded_count(stats->posted + 1);
        publish = checkpoint(stats->posted);
        break;
    default:
        break;
    }
    if (!publish) return;
    char value[PROP_VALUE_MAX];
    // All stage strings are fixed; bounded fields keep the worst case below 92 bytes.
    snprintf(value, sizeof(value), "%s%s %d %u/%u/%u %dx%d %d/%d %d/%d/%d",
             event == HR_CODEC_STOP ? "end." : "", stages[stats->stage], stats->result,
             bounded_count(stats->input), bounded_count(stats->decoded), bounded_count(stats->posted),
             bounded_size(stats->width), bounded_size(stats->height),
             bounded_size(stats->y_stride), bounded_size(stats->uv_stride),
             stats->decoded ? stats->y_min : -1, stats->decoded ? stats->y_max : -1,
             stats->decoded ? stats->y_mean : -1);
    __system_property_set(stats->auxiliary ? "sys.ehr.aa.codec" : "sys.ehr.codec", value);
}
