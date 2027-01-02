#!/system/bin/sh
# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
state=$(getprop sys.ehr.status)
error=$(getprop sys.ehr.java)
details="codec=$(getprop sys.ehr.codec); render=$(getprop sys.ehr.render); home=$(getprop sys.ehr.home); error=$error"
usb=$(getprop sys.ehr.aa.usb)
stage=$(getprop sys.ehr.aa.stage)
if [ -n "$usb$stage" ]; then
    details="$details; AA last USB=$usb; stage=$stage; render=$(getprop sys.ehr.aa.render); home=$(getprop sys.ehr.aa.home)"
fi
if [ -n "$error" ]; then
    print -r -- "warn HomeRoute|Rendering failure: $error; $details"
    exit 0
fi
case "$state" in
    receiving) print -r -- "ok HomeRoute|Receiving secondary video; visual confirmation still required; $details" ;;
    loaded) print -r -- "ok HomeRoute|Loaded; waiting for a secondary phone map; $details" ;;
    *) print -r -- "warn HomeRoute|Receiver not loaded or renderer unavailable; $details" ;;
esac
