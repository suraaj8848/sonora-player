#!/usr/bin/env bash
# Runs a command on a virtual display with its own sound server and desktop bus. Nothing appears on the real screen.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
D="${HIDDEN_DISPLAY:-77}"
"$HOME/Android/xvfb/usr/bin/Xvfb" ":$D" -screen 0 1280x840x24 -nolisten tcp >/dev/null 2>&1 & X=$!
trap 'kill $X 2>/dev/null || true' EXIT
sleep 1
unset WAYLAND_DISPLAY; export DISPLAY=":$D" GDK_BACKEND=x11
# A bus that starts no desktop helpers by itself.
conf="$(mktemp)"; echo '<!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN" "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd"><busconfig><type>session</type><listen>unix:tmpdir=/tmp</listen><policy context="default"><allow send_destination="*" eavesdrop="true"/><allow eavesdrop="true"/><allow own="*"/></policy></busconfig>' > "$conf"
"$here/quiet-sound.sh" dbus-run-session --config-file="$conf" -- "$@"
