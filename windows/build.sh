#!/usr/bin/env bash
# Builds the Windows installer, here on Linux: windows/build.sh 0.7.0 9   (run by ../build.sh)
# Needs the packages gcc-mingw-w64-x86-64-win32 (with binutils 2.47 or newer) and nsis, and the Rust target x86_64-pc-windows-gnu.
# Java, ffmpeg, Python and Node for Windows are downloaded once into $PARTS and checked against the sums below.
set -euo pipefail
cd "$(dirname "$0")/.."; ROOT=$PWD; V=$1; CODE=$2
export JAVA_HOME="$HOME/Android/jdk-21" ANDROID_HOME="$HOME/Android/Sdk" PATH="$HOME/.cargo/bin:$PATH"
PARTS=${PARTS:-$ROOT/desktop/build/windows-parts}; S=$ROOT/desktop/build/windows; T=x86_64-pc-windows-gnu; mkdir -p "$PARTS"
part() { [ -f "$PARTS/$1" ] || curl -fsSL --retry 5 -o "$PARTS/$1" "$3"; echo "$2  $PARTS/$1" | sha256sum -c --quiet; }
G=https://github.com
part jdk.zip bbebea1469996b276683c9299c227b294f85c847039c82633218186a4ad4fbf2 $G/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.zip
part ffmpeg.zip 3143029e8494062eca050446b27ad2d96830c6449fb54cc1fcf7b7691034260a $G/FFmpeg-Builds/FFmpeg-Builds/releases/download/autobuild-2026-12-25-12-42/ffmpeg-n9.1-60-g6e8d120833-win64-lgpl-shared-9.1.zip
part python.zip 52b9775fe08eb7344068fb2ea161482cd78fdccbbe921603271cd60aaaec5964 https://www.python.org/ftp/python/3.14.11/python-3.14.11-embed-amd64.zip
part node.exe b1ace379282a421fdd144e7b4b6870bec23daba268f8919e3405b307d7c5500e https://nodejs.org/dist/v26.15.1/win-x64/node.exe

# What links for Windows has to be new. With the tools of Ubuntu 24.04 (binutils 2.41, GCC 13) Sonora.exe crashes before its first line.
# KALI=1 takes them from a container instead of this computer. It has its own target folder, because its helpers do not run outside.
W=target; make='set -e; (cd android/native && cargo build -q --release --target $T) & a=$!; (cd windows/launcher && cargo build -q --release --target $T) & b=$!; wait $a; wait $b'
if [ -z "${KALI:-}" ]; then T=$T SONORA_VERSION=$V bash -c "$make"
else
    W=target/kali; R=$(rustup show home); C=${CARGO_HOME:-$HOME/.cargo}
    docker run --rm -v "$ROOT:$ROOT" -v "$C:$C" -v "$R:$R" -w "$ROOT" -e "PATH=$C/bin:/usr/sbin:/usr/bin:/sbin:/bin" -e "CARGO_HOME=$C" -e "RUSTUP_HOME=$R" -e CARGO_TARGET_DIR=$W -e T=$T -e "SONORA_VERSION=$V" \
        -e "ME=$(id -u):$(id -g)" -e "make=$make" -e "C=$C" docker.io/kalilinux/kali-rolling bash -c '
        for i in 1 2 3; do apt-get update -q && apt-get install -yq --no-install-recommends ca-certificates gcc libc6-dev gcc-mingw-w64-x86-64-win32 && break; sleep 10; done > /tmp/apt.log 2>&1 || { tail -20 /tmp/apt.log; exit 1; }
        x86_64-w64-mingw32-ld --version | head -1; x86_64-w64-mingw32-gcc --version | head -1
        bash -c "$make"; r=$?; chown -R "$ME" android/native/target windows/launcher/target "$C/registry"; exit $r'
fi
python3 -I - windows/launcher/$W/$T/release/Sonora.exe android/native/$W/$T/release/music_jni.dll <<'PY'
import struct, sys
for f in sys.argv[1:]:
    d = open(f, 'rb').read(); o = struct.unpack_from('<I', d, 0x3c)[0] + 24
    if (d[o + 2], d[o + 3]) < (2, 47): sys.exit(f"{f} was linked by binutils {d[o + 2]}.{d[o + 3]}. It would crash on Windows. Use KALI=1.")
PY
"$HOME/Android/gradle-9.9.4/bin/gradle" -q -p android --console=plain "-PappVersion=$V" "-Pcode=$CODE" :desktop:windowsFiles

rm -rf "$S"; mkdir -p "$S"/{app,resources/tools,resources/python}
python3 -I - "$PARTS" "$S" "$ROOT/desktop/build/windows-libs" <<'PY'
import os, re, shutil, sys, zipfile
parts, out, libs = sys.argv[1:]
z = zipfile.ZipFile(f"{parts}/jdk.zip"); top = z.namelist()[0].split('/')[0]
z.extractall(f"{out}/jdk", [n for n in z.namelist() if n.startswith(f"{top}/jmods/")]); shutil.move(f"{out}/jdk/{top}/jmods", f"{out}/jmods"); shutil.rmtree(f"{out}/jdk")
z = zipfile.ZipFile(f"{parts}/ffmpeg.zip")
for n in z.namelist():
    b = os.path.basename(n)
    if '/bin/' in n and b and b != 'ffplay.exe' or b == 'LICENSE.txt':
        open(f"{out}/resources/tools/" + ('ffmpeg-license.txt' if b == 'LICENSE.txt' else b), 'wb').write(z.read(n))
zipfile.ZipFile(f"{parts}/python.zip").extractall(f"{out}/resources/python")
# Some libraries bring programs for every system. Only those for this one are kept.
def mine(jar, n):
    if 'skiko-awt-runtime' in jar: return not re.search(r'\.(so|dylib|dll)(\.sha256)?$|icudtl\.dat$', n)
    if 'sqlite-jdbc' in jar and '/native/' in n: return '/native/Windows/x86_64/' in n
    if re.search(r'\d-jna-', jar) and re.search(r'\.(so|jnilib|dll|a)$', n): return 'win32-x86-64/' in n
    return True
for jar in sorted(os.listdir(libs)):
    with zipfile.ZipFile(f"{libs}/{jar}") as z:
        if 'skiko-awt-runtime' in jar:
            for n in ('skiko-windows-x64.dll', 'icudtl.dat'): z.extract(n, f"{out}/app")
        if all(mine(jar, n) for n in z.namelist()): shutil.copy(f"{libs}/{jar}", f"{out}/app/{jar}"); continue
        with zipfile.ZipFile(f"{out}/app/{jar}", 'w', zipfile.ZIP_DEFLATED) as w:
            for i in z.infolist():
                if mine(jar, i.filename): w.writestr(i, z.read(i))
PY
"$JAVA_HOME/bin/jlink" --module-path "$S/jmods" --output "$S/runtime" --strip-java-debug-attributes --no-header-files --no-man-pages \
    --add-modules java.base,java.desktop,java.instrument,java.logging,java.management,java.naming,java.sql,jdk.crypto.ec,jdk.crypto.mscapi,jdk.httpserver,jdk.security.auth,jdk.unsupported
rm -rf "$S/jmods"
cp "$PARTS/node.exe" "$S/resources/tools/node.exe"
cp android/native/$W/$T/release/music_jni.dll "$S/resources/"
cp -r desktop/resources/linux-x64/phone "$S/resources/phone"
cp windows/launcher/$W/$T/release/Sonora.exe "$S/"
{ cat windows/options.txt; echo "-Dsonora.version=$V"; echo "-Dsonora.code=$CODE"; } > "$S/app/options.txt"
cp windows/launcher/sonora.ico "$S/"
[ ! -f windows/classes.txt ] || cp windows/classes.txt "$S/app/"
makensis -V2 ${FAST:+-DFAST} -DVERSION="$V" -DSIZE="$(du -sk "$S" | cut -f1)" -DFROM="$S" -DSETUP="$ROOT/windows/setup.bmp" -DOUT="$ROOT/out/Sonora-$V-windows.exe" windows/sonora.nsi
ls -la "out/Sonora-$V-windows.exe"
