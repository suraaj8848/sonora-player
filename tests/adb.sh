#!/usr/bin/env bash
exec "$HOME/Android/Sdk/platform-tools/adb" -s "${PHONE:-emulator-5584}" "$@"
