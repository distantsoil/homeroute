// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
#ifndef HOMEROUTES_CODEC_DIAGNOSTICS_H
#define HOMEROUTES_CODEC_DIAGNOSTICS_H
#include "decoder.h"

// Property order: stage rc input/decoded/posted WxH Ystride/UVstride Ymin/Ymax/Ymean.
// Counts saturate at 999999; absent luma is -1/-1/-1. end.STAGE retains the last result.
enum HrCodecEvent {
    HR_CODEC_CREATE, HR_CODEC_INPUT, HR_CODEC_BUFFERED, HR_CODEC_DECODED, HR_CODEC_POSTED,
    HR_CODEC_DATA, HR_CODEC_DECODE, HR_CODEC_GEOMETRY, HR_CODEC_LOCK, HR_CODEC_BOUNDS,
    HR_CODEC_CONVERT, HR_CODEC_POST, HR_CODEC_STOP
};
struct HrCodecStats {
    unsigned input, decoded, posted;
    int width, height, y_stride, uv_stride, y_min, y_max, y_mean;
    int stage, result;
    bool auxiliary;
};
extern "C" void hr_codec_event(HrCodecStats *, HrCodecEvent, int result, const HrPicture *);
#endif
