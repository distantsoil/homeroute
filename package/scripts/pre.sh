#!/system/bin/sh
# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
# LivePatch checks the apps and the receiver files supplied by the preceding patches.
[ "$(getprop ro.build.version.sdk)" = 19 ] || { print -r -- 'HomeRoute requires Android API 19.'; exit 2; }
[ "$(getprop ro.product.cpu.abi)" = armeabi-v7a ] || { print -r -- 'HomeRoute requires ARMv7.'; exit 3; }
exit 0
