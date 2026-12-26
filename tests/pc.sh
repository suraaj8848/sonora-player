#!/usr/bin/env bash
# All PC tests, in parts that run at the same time. Each part has its own library and its own silent sound server.
# Usage: [NOBUILD=1] tests/pc.sh [Class or Class#test ...]   Logs: desktop/build/pc-tests
set -uo pipefail
cd "$(dirname "$0")/.."; ROOT=$PWD
export JAVA_HOME=${JAVA_HOME:-$HOME/Android/jdk-21} ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
if [ -z "${NOBUILD:-}" ]; then "$HOME/Android/gradle-9.9.4/bin/gradle" -q -p android --console=plain :desktop:testClasspath 2>&1 | grep -E "^e:|FAILED|error" && exit 1; fi
OUT=$ROOT/desktop/build/pc-tests; rm -rf "$OUT"; mkdir -p "$OUT"
part() { # name, then tests. Parts called "alone-*" get a private network: they need no internet and share ports with the screens.
    local name=$1; shift; local net=(); [[ $name == alone-* ]] && net=(unshare -rn bash -c 'ip link set lo up; exec "$@"' x)
    ( cd "$ROOT/desktop"; export SONORA_HOME=$OUT/$name.home SONORA_BIND=127.0.0.1 SONORA_ADDRESS=127.0.0.1 SONORA_RESOURCES=$ROOT/desktop/resources/linux-x64; mkdir -p "$SONORA_HOME"
      # A test that eats memory ends alone and does not take the PC with it.
      systemd-run --user --scope -q -p MemoryMax=1800M -p MemorySwapMax=200M "${net[@]}" timeout 400 "$ROOT/tests/quiet-sound.sh" "$JAVA_HOME/bin/java" -Xmx1g -Duser.home="$HOME" -Djava.awt.headless=true -Dkotlinx.coroutines.test.default_timeout=3m -cp "$(cat build/test-classpath.txt)" app.sonora.player.Run "$@" ) > "$OUT/$name.log" 2>&1
}
# As many parts at a time as fit (about 1 GB each) while a tenth of the memory stays free. A new part needs a moment to show its real size.
room() { sleep ${GAP:-7}; "$ROOT/tests/mem.sh" 1100 600 || { wait; "$ROOT/tests/mem.sh" 1100 60 || exit 1; }; }
if [ $# -gt 0 ]; then for t in "$@"; do n=${t//[^A-Za-z0-9]/-}; [[ $t == LinkTest* || $t == *backGoes* || $t == *zoomWith* ]] && n=alone-$n; part "$n" "$t" & room; done; else
    part player PlayerTest & room
    part key ApiKeyTest LibraryTest & room
    part sound SoundTest & room
    part alone-link LinkTest SyncTest & room
    part screens-1 UiTest#localMusicPlaylistsEqualizerAndThemes UiTest#homeExploreAndPages UiTest#narrowWindowLooksLikeThePhone & room
    part screens-2 UiTest#searchPlayVideoLyricsAndDownload & room
    part screens-3 UiTest#linksLongListsAndImports & room
    part screens-4 UiTest#listsAndDownloadControls & room
    part themes-pc UiTest#themesOnThePc UiTest#textIsReadableOnEveryCover UiTest#largeCoversAreSharp & room
    part themes-pc-2 UiTest#moreThemesOnThePc & room
    part themes-phone UiTest#themesOnThePhone & room
    part themes-phone-2 UiTest#moreThemesOnThePhone & room
    part colours-pc UiTest#coloursOnThePc & room
    part colours-phone UiTest#coloursOnThePhone & room
    part key-pictures UiTest#withAndWithoutTheKey & room
    part panels UiTest#sidebarCanBeDragged UiTest#bothPanelsCanBeDragged & room
    part panels-2 UiTest#bothPanelsCanBeDraggedInMoreThemes UiTest#panelsWithZoom & room
    part speed SpeedTest & room
    part alone-back UiTest#backGoesOneStepAtATime UiTest#zoomWithTheKeyboard & room
fi
wait
grep -hE "^(ok  |FAIL|NOT RUN|ran |    at app)" "$OUT"/*.log | cut -c1-400
for l in "$OUT"/*.log; do grep -q "^ran .*bad 0" "$l" || { echo "PROBLEM in $l"; tail -5 "$l" | cut -c1-300; bad=1; }; done
exit ${bad:-0}
