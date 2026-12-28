#!/usr/bin/env bash
# Builds everything into out/: the phone app, and the PC apps for Linux and Windows with the phone app packed inside them as an update.
#   ./build.sh                     the version named in the Gradle files
#   ./build.sh 0.7.3 12            a new version; the second number must go up every time
#   ./build.sh pc 2              only the PC app, as change 2 of its version (0.6.2-2); the phone app inside stays the finished one
#   ./build.sh gradle <tasks>      only the Rust engine and the given Gradle tasks
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="$HOME/Android/jdk-21" ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/30.0.16248370" PATH="$HOME/.cargo/bin:$PATH"
# Rust writes the names of source files into its programs. Without this they would show the folders of whoever built them.
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$PWD=sonora"$'\x1f'"--remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=cargo"
# Ends after each step: a compiler that stays needs 3 GB, and packing needs memory as well.
gradle() { "$HOME/Android/gradle-9.9.4/bin/gradle" -p android --console=plain --no-daemon "$@"; }

res=desktop/resources/linux-x64
mkdir -p "$res" desktop/build
(cd android/native && cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 --platform 26 -o ../app/src/main/jniLibs build --release && cargo build --release)
# Other PCs have older systems than this one. Ubuntu 22.04 has glibc 2.35, Debian 12 has 2.36.
need=$(objdump -T android/native/target/release/libmusic_jni.so | grep -oE 'GLIBC_[0-9.]+' | sort -uV | tail -1)
[ "$(printf '%s\n' "$need" GLIBC_2.35 | sort -V | tail -1)" = GLIBC_2.35 ] || { echo "The sound engine needs $need, which older Linux systems do not have"; exit 1; }
cp android/native/target/release/libmusic_jni.so "$res/"
# The backup online engine needs Node, and other PCs may have none or an old one. Downloaded once and checked.
if [ ! -x "$res/tools/node" ]; then
    n=node-v26.15.1-linux-x64; t=$(mktemp -d); mkdir -p "$res/tools"
    if [ -f "${PARTS:-}/node-linux.tar.xz" ]; then cp "$PARTS/node-linux.tar.xz" "$t/n"; else curl -fsSL --retry 5 -o "$t/n" "https://nodejs.org/dist/v26.15.1/$n.tar.xz"; fi
    echo "382e7f8a496c242fcfa2063d23d7904cb5b0629a6cb059e26548f047511e41ae  $t/n" | sha256sum -c --quiet
    tar -xJf "$t/n" -C "$t" "$n/bin/node" "$n/LICENSE"
    mv "$t/$n/bin/node" "$res/tools/node"; mv "$t/$n/LICENSE" "$res/tools/node-license.txt"
fi
if [ "${1:-}" = gradle ]; then shift; gradle "$@"; exit; fi

change=; pc=; [ "${1:-}" = pc ] && { pc=1; change=-$2; shift 2; }
version=()
[ $# -ge 2 ] && version=("-PappVersion=$1" "-Pcode=$2")
if [ -z "$pc" ]; then
# SIGNED=folder brings finished phone apps, for computers that must not have the signing key.
[ -n "${SIGNED:-}" ] || gradle "${version[@]}" :app:assembleRelease

# The phone finds its update on this shelf.
python3 -I - "${SIGNED:-android/app/build/outputs/apk/release}" "$res/phone" <<'PY'
import hashlib, json, os, shutil, sys
src, dst = sys.argv[1:]
shutil.rmtree(dst, ignore_errors=True); os.makedirs(dst)
meta = json.load(open(f"{src}/output-metadata.json"))
apks = {}
for e in meta["elements"]:
    abi = e["filters"][0]["value"]
    if abi.startswith("x86"): continue  # test devices only
    data = open(f"{src}/{e['outputFile']}", "rb").read()
    open(f"{dst}/{abi}.apk", "wb").write(data)
    apks[abi] = {"url": f"/apk/{abi}", "sha256": hashlib.sha256(data).hexdigest()}
json.dump({"versionCode": e["versionCode"], "versionName": e["versionName"], "apks": apks}, open(f"{dst}/update.json", "w"))
print(e["versionName"], file=open(f"{dst}/../../../build/version.txt", "w"))
PY
fi
v=$(cat desktop/build/version.txt)
# The packer does not notice when only the phone app or a tool inside has changed, and would hand out the last package again.
rm -rf desktop/build/compose/binaries/main
# This package is taken apart again below, so it is not worth compressing.
DPKG_DEB_COMPRESSOR_TYPE=none DPKG_DEB_THREADS_MAX=2 gradle "${version[@]}" :desktop:packageDeb

# The package names the programs it needs, so apt brings them along.
deb=$(ls -t desktop/build/compose/binaries/main/deb/*.deb | head -1)
work=$(mktemp -d -p desktop/build); trap 'rm -rf "$work"' EXIT
fakeroot bash -c '
  dpkg-deb -R "$1" "$2/p"
  sed -E -i "s/^Depends: .*/&, ffmpeg, python3, libpulse0, procps/; /^Depends: /s/\b([a-z0-9.+-]+)t64\b/\1t64 | \1/g; s/^Version: .*/Version: $4$5/" "$2/p/DEBIAN/control"
  # The words the search of the app menu finds Sonora with.
  # Added first: the last line is the empty MimeType, and nothing more happens to a deleted line.
  sed -i -e "\$ a Keywords=music;player;music player;audio;sound;song;songs;mp3;playlist;media;spotify;youtube;equalizer;\nStartupWMClass=app-sonora-player-MainKt" -e "/^MimeType=/d; s/^Name=.*/Name=Sonora\nGenericName=Music Player/; s/^Categories=.*/Categories=AudioVideo;Audio;Player;/" "$2/p/opt/sonora/lib/sonora-sonora.desktop"
  chmod 755 "$2/p/opt/sonora/lib/app/resources/tools/node"
  sed -i "/^set -e\$/r desktop/quit-first.sh" "$2/p/DEBIAN/preinst" "$2/p/DEBIAN/prerm"
  # A system without a menu can still have Sonora. Otherwise the package would stay half installed there.
  sed -i "/^xdg-desktop-menu /s/\$/ || true/" "$2/p/DEBIAN/postinst" "$2/p/DEBIAN/prerm"
  grep -q "^xdg-desktop-menu install .*|| true" "$2/p/DEBIAN/postinst" || { echo "The package needs a menu"; exit 1; }
  grep -q "pkill -KILL" "$2/p/DEBIAN/preinst" && grep -q "pkill -KILL" "$2/p/DEBIAN/prerm" || { echo "The package does not quit Sonora first"; exit 1; }
  diff -r desktop/resources/linux-x64 "$2/p/opt/sonora/lib/app/resources" || { echo "The package holds old files"; exit 1; }
  mkdir -p "$3"; dpkg-deb --threads-max=4 -Zxz -b "$2/p" "$3/sonora_$4_amd64.deb"
  grep -q "^Keywords=.*player" "$2/p/opt/sonora/lib/sonora-sonora.desktop" || { echo "The menu entry lost its search words"; exit 1; }' _ "$deb" "$work" out "$v" "$change"
[ -n "$pc" ] && { ls -la out; exit; }
cp "$res/phone/arm64-v8a.apk" "out/Sonora-$v.apk"
cp "$res/phone/armeabi-v7a.apk" "out/Sonora-$v-old-32bit-phones.apk"
code=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["versionCode"])' "$res/phone/update.json")
if command -v makensis > /dev/null && { [ -n "${KALI:-}" ] || command -v x86_64-w64-mingw32-gcc > /dev/null; }; then windows/build.sh "$v" "$code"; else echo "No Windows version: the packages nsis and gcc-mingw-w64-x86-64-win32 are missing"; fi
ls -la out
