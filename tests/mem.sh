#!/usr/bin/env bash
# The owner's rule: memory use stays below 85 %. Run this before anything heavy: tests/mem.sh <MB it will need> [seconds to wait]
# Ends well only when that much fits. Otherwise it says so and fails.
need=$1; end=$((SECONDS + ${2:-0}))
while :; do
    read -r total free < <(awk '/MemTotal/{t=$2}/MemAvailable/{print int(t/1024), int($2/1024)}' /proc/meminfo)
    [ $((free - need)) -ge $((total * 15 / 100)) ] && exit 0
    [ $SECONDS -ge $end ] && { echo "Not enough memory: $free MB free, $need MB needed, and $((total * 15 / 100)) MB must stay free"; exit 1; }
    sleep 2
done
