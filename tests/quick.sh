#!/usr/bin/env bash
# The tests that do not measure sound and do not need YouTube, side by side. Sound goes to a silent output. Extra names can be given to run others.
set -uo pipefail
cd "$(dirname "$0")/.."; ROOT=$PWD; OUT=$ROOT/desktop/build/quick; rm -rf "$OUT"; mkdir -p "$OUT"
if [ -n "${CI:-}" ]; then pulseaudio -n --daemonize --exit-idle-time=-1 --load=module-native-protocol-unix --load="module-null-sink sink_name=silent rate=48000 channels=2"; fi
# The silent output works in blocks of two seconds while nothing plays, and the next program has to wait for the rest of one. One quiet stream keeps the blocks short.
if [ -n "${CI:-}" ]; then ( pacat --raw --rate=48000 --channels=2 --format=s16le --latency-msec=20 < /dev/zero > /dev/null 2>&1 & ); sleep 2; fi
part() {
    local name=$1; shift
    ( cd desktop; export SONORA_HOME=$OUT/$name.home SONORA_BIND=127.0.0.1 SONORA_ADDRESS=127.0.0.1 SONORA_RESOURCES=$ROOT/desktop/resources/linux-x64; mkdir -p "$SONORA_HOME"
      timeout 500 "$JAVA_HOME/bin/java" -Xmx1g -Djava.awt.headless=true -Dkotlinx.coroutines.test.default_timeout=3m -cp "$(cat build/test-classpath.txt)" app.sonora.player.Run "$@" ) > "$OUT/$name.log" 2>&1
}
part match MatchTest & part library LibraryTest & part sync SyncTest & part news NewsTest & wait
# A disk of two megabytes, to run out of room on.
mkdir -p "$OUT/small" && sudo -n mount -t tmpfs -o size=2m,mode=777 tmpfs "$OUT/small" 2> /dev/null && export SONORA_SMALL_DISK=$OUT/small
part update UpdateTest & part news-screens NewsUiTest & part lists UiTest#listsAndDownloadControls & wait
part jumps PlayerTest#g_aJumpInsideASongIsNoPause UiTest#jumpingInASongMovesNothing
[ -n "${SONORA_SMALL_DISK:-}" ] && sudo -n umount "$OUT/small"
grep -hE "^(ok  |FAIL|NOT RUN|ran |LIST|JUMPS)" "$OUT"/*.log | cut -c1-400
bad=0; for l in "$OUT"/*.log; do grep -q "^ran .*bad 0" "$l" || { echo "PROBLEM $(basename "$l" .log)"; tail -25 "$l" | cut -c1-300; bad=1; }; done
exit $bad
