#!/system/bin/sh
# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
# File fingerprints identify inputs; they do not establish second-map support.
if [ "$#" -gt 1 ]; then
    print -r -- "Usage: inspect.sh [system-directory]" >&2
    exit 2
fi
root=${1:-/system}
failed=0
print -r -- "HomeRoute Lab: read-only inventory; no maps enabled."
for key in ro.build.product ro.build.product2 ro.build.version.release ro.sf.lcd_density; do
    if value=$(getprop "$key") && [ -n "$value" ]; then
        print -r -- "$key=$value"
    else
        print -r -- "unavailable property: $key" >&2
        failed=1
    fi
done
for file in \
    app/Launcher_WP3.apk \
    app/Launcher_WP3.odex \
    app/HKMC_DiPO.odex \
    app/HKMC_GPM.apk \
    app/HKMC_GPM.odex \
    lib/libCarPlay.so \
    lib/libCarPlayCore.so \
    lib/libCarPlayUtils.so \
    lib/libCarPlayAndroid.so \
    lib/libautoreceiver_infobank.so; do
    if [ ! -r "$root/$file" ]; then
        print -r -- "missing or unreadable: $file" >&2
        failed=1
    elif ! md5 "$root/$file"; then
        print -r -- "fingerprint failed: $file" >&2
        failed=1
    fi
done
if [ "$failed" -ne 0 ]; then
    print -r -- "Inventory incomplete; do not infer compatibility." >&2
    exit 2
fi
print -r -- "Inventory complete. Second-map support remains unverified."
