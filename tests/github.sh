#!/usr/bin/env bash
# The PC tests on GitHub, a few at a time, each with its own library. Sound goes to a silent output.
# The parts called net-* need YouTube, which often refuses GitHub's computers. Their problems are shown but do not count.
set -uo pipefail
cd "$(dirname "$0")/.."; ROOT=$PWD; OUT=$ROOT/desktop/build/pc-tests; rm -rf "$OUT"; mkdir -p "$OUT"
pulseaudio --kill 2>/dev/null; pulseaudio -n --daemonize --exit-idle-time=-1 --load=module-native-protocol-unix --load="module-null-sink sink_name=silent rate=48000 channels=2"
pactl set-default-sink silent; pactl info | grep Default
# The silent output works in blocks of two seconds while nothing plays, and the next program has to wait for the rest of one. One quiet stream keeps the blocks short.
( pacat --raw --rate=48000 --channels=2 --format=s16le --latency-msec=20 < /dev/zero > /dev/null 2>&1 & ); sleep 2
part() {
    local name=$1; shift
    ( cd desktop; export SONORA_HOME=$OUT/$name.home SONORA_BIND=127.0.0.1 SONORA_ADDRESS=127.0.0.1 SONORA_RESOURCES=$ROOT/desktop/resources/linux-x64; mkdir -p "$SONORA_HOME"
      timeout 500 "$JAVA_HOME/bin/java" -Xmx1g -Djava.awt.headless=true -Dkotlinx.coroutines.test.default_timeout=3m -cp "$(cat build/test-classpath.txt)" app.sonora.player.Run "$@" ) > "$OUT/$name.log" 2>&1
}
# GitHub's computers sometimes lose pieces of what is recorded. A real fault fails every time, so these get three tries. Every failed try is shown.
measured() {
    local name=$1 try
    for try in 1 2 3; do rm -rf "$OUT/$name.home"; part "$@"; grep -q "^ran .*bad 0" "$OUT/$name.log" && return
        echo "try $try of $name:"; grep -E "^(FAIL|LEVELS)" "$OUT/$name.log" | cut -c1-400; done
}
part match MatchTest & part library LibraryTest & part sync SyncTest & part news NewsTest & wait
# A disk of two megabytes, to run out of room on.
mkdir -p "$OUT/small" && sudo -n mount -t tmpfs -o size=2m,mode=777 tmpfs "$OUT/small" 2> /dev/null && export SONORA_SMALL_DISK=$OUT/small
part update UpdateTest & part news-screens NewsUiTest & wait
[ -n "${SONORA_SMALL_DISK:-}" ] && sudo -n umount "$OUT/small"
# These measure sound or use the same ports, so they run alone.
part link LinkTest; measured fade SoundTest#a_oneSongFadesIntoTheNext
part sound SoundTest#b_trimmedSongsPlayOnlyTheirPart SoundTest#c_stopsAfterThisSong SoundTest#d_longRecordingsGoOnWhereTheyWere SoundTest#e_soundIsRememberedPerSongAndPerHeadphones SoundTest#f_findsASongByALineOfItsWords SoundTest#g_newReleasesAreTold SoundTest#h_takeoutAddsPlaylistsOnce SoundTest#i_realAnswersOfYouTubeSponsorBlockAndLyrics
part player PlayerTest#a_readsMusicFolderWithTags PlayerTest#b_playsPausesSeeksAndLosesNothing PlayerTest#c_goesThroughTheQueueWithoutAGap PlayerTest#e_queueControls PlayerTest#f_badFilesAreSkippedAndABadQueueEnds PlayerTest#g_remembersTheQueue PlayerTest#g_aJumpInsideASongIsNoPause
part effects PlayerTest#d_equalizerVolumeSpeedAndPitchChangeTheSound
part new UiTest#downloadsHaveASortMenu UiTest#jumpingInASongMovesNothing UiTest#thePlayButtonDoesNotFlicker UiTest#theSpaceBarKnowsWhenSomebodyWrites
part screens-1 UiTest#localMusicPlaylistsEqualizerAndThemes & part screens-2 UiTest#listsAndDownloadControls & wait
part themes-pc UiTest#themesOnThePc UiTest#moreThemesOnThePc & part themes-phone UiTest#themesOnThePhone UiTest#moreThemesOnThePhone & wait
part panels UiTest#sidebarCanBeDragged UiTest#bothPanelsCanBeDragged UiTest#bothPanelsCanBeDraggedInMoreThemes UiTest#panelsWithZoom & part zoom UiTest#zoomWithTheKeyboard UiTest#magnifyingGlass UiTest#aFloodOfFingers UiTest#wildFingers UiTest#aSwipeKeepsItsDirection & wait
part back UiTest#backGoesOneStepAtATime
part net-spotify SpotifyLiveTest & part net-key ApiKeyTest & part net-mixes MixLiveTest & wait
part net-links UiTest#linksLongListsAndImports & part net-search UiTest#searchPlayVideoLyricsAndDownload & wait
( timeout 1100 python3 tests/wifi.py; echo "wifi ended with $?" ) > "$OUT/wifi.log" 2>&1
grep -hE "^(ok  |FAIL|NOT RUN|ran |PASS|wifi ended|LIST|JUMPS|LIVE|MIX|LEVELS)" "$OUT"/*.log | cut -c1-330
bad=0
for l in "$OUT"/*.log; do n=$(basename "$l" .log); [[ $n == wifi ]] && { grep -q "wifi ended with 0" "$l" || { echo "PROBLEM wifi"; tail -8 "$l"; bad=1; }; continue; }
    grep -q "^ran .*bad 0" "$l" && continue; echo "PROBLEM $n"; tail -12 "$l" | cut -c1-300; [[ $n == net-* ]] || bad=1; done
exit $bad
