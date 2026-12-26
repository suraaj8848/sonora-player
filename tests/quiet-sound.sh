#!/usr/bin/env bash
# Runs a command with its own private sound server, so tests are never heard and never touch the desktop's sound.
# Records what was "played" to $RECORD if that is set.
set -euo pipefail
export XDG_RUNTIME_DIR="$(mktemp -d)" DBUS_SESSION_BUS_ADDRESS="unix:path=/nonexistent" PIPEWIRE_RUNTIME_DIR= PULSE_SERVER=
unset PIPEWIRE_RUNTIME_DIR PULSE_SERVER
export XDG_CONFIG_HOME="$XDG_RUNTIME_DIR/config" XDG_STATE_HOME="$XDG_RUNTIME_DIR/state"
mkdir -p "$XDG_CONFIG_HOME/pipewire/pipewire.conf.d"
cat > "$XDG_CONFIG_HOME/pipewire/pipewire.conf.d/null.conf" <<'C'
context.objects = [ { factory = adapter args = { factory.name = support.null-audio-sink node.name = silent media.class = Audio/Sink audio.position = [ FL FR ] audio.rate = 48000 } } ]
C
pids=()
cleanup() { kill "${pids[@]}" 2>/dev/null || true; wait 2>/dev/null || true; rm -rf "$XDG_RUNTIME_DIR"; }
trap cleanup EXIT
pipewire >"$XDG_RUNTIME_DIR/pw.log" 2>&1 & pids+=($!); sleep .5
# "policy" connects programs to outputs but does not look for real sound cards.
wireplumber -p policy >"$XDG_RUNTIME_DIR/wp.log" 2>&1 & pids+=($!)
pipewire-pulse >"$XDG_RUNTIME_DIR/pulse.log" 2>&1 & pids+=($!); sleep 1.5
if [ -n "${RECORD:-}" ]; then parec -d silent.monitor --format=s16le --rate=48000 --channels=2 --latency-msec=20 > "$RECORD" & pids+=($!); sleep .3; fi
"$@"
