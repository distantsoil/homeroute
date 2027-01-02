#!/system/bin/sh
# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
# Only this optional package's alternate-video port, on the projection hotspot.
chain=NEM_EHR
ipt() {
    if [ "$1" = 6 ]; then shift; ip6tables "$@"; else shift; iptables "$@"; fi
}
down() {
    local rules
    rules=$(ipt "$1" -S) || return 1
    case "
$rules
" in *"
-N $chain
"*) ;; *) return 0;; esac
    while ipt "$1" -D INPUT -j "$chain" 2>/dev/null; do :; done
    ipt "$1" -F "$chain" && ipt "$1" -X "$chain"
}
keep() {
    local version=$1 network=192.168.0.0/24
    [ "$version" = 6 ] && network=fe80::/10
    ipt "$version" -C INPUT -j "$chain" >/dev/null 2>&1 &&
        ipt "$version" -C "$chain" -i wlan0 -s "$network" -p tcp --dport 7136 -j ACCEPT >/dev/null 2>&1 && return 0
    down "$version" || return 1
    ipt "$version" -N "$chain" &&
        ipt "$version" -A "$chain" -i wlan0 -s "$network" -p tcp --dport 7136 -j ACCEPT &&
        ipt "$version" -I INPUT 1 -j "$chain"
}
if [ "$1" = down ]; then down 4; a=$?; down 6; b=$?; [ "$a" = 0 ] && [ "$b" = 0 ]; exit $?; fi
# KitKat has no xtables lock; let stock netd finish its boot rule updates.
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 1; done
sleep 5
while :; do
    case $(getprop init.svc.iptrules) in running|restarting) ;;
        *)
            case $(getprop sys.ehr.status) in loaded|receiving) keep 4; keep 6 ;;
                *) down 4; down 6 ;;
            esac
            ;;
    esac
    sleep 10
done
