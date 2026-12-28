#!/usr/bin/env bash
# Makes the signed list of the files of a release. The app only installs an update that is in such a list.
# Usage: ./sums.sh <version> <folder with the finished files> <keystore> <file with password=...>
# A file that is not in the folder can be given by its sum alone, in elsewhere.txt, in the form of sha256sum. GitHub shows the sums of a draft's files:
#   gh api repos/OWNER/REPO/releases --jq '.[0].assets[]|(.digest|sub("sha256:";""))+"  "+.name'
# Everything happens on this computer: the key is never copied to a disk or sent anywhere.
set -euo pipefail
v=$1; dir=$2; store=$3; props=$4; here=$(cd "$(dirname "$0")" && pwd); cd "$dir"
one() { if [ -f "$1" ]; then sha256sum "$1"; else grep -E "^[0-9a-f]{64}  $(printf %s "$1" | sed 's/\./\\./g')\$" elsewhere.txt; fi; }
{ echo "Sonora $v"; for f in "Sonora-$v-old-32bit-phones.apk" "Sonora-$v-windows.exe" "Sonora-$v.apk" "sonora_${v}_amd64.deb"; do one "$f"; done; } > SHA256SUMS.txt
t=$(mktemp -d -p /dev/shm); chmod 700 "$t"; trap 'rm -rf "$t"' EXIT
sed -n 's/^password=//p' "$props" | tr -d '\n' > "$t/pw"
keytool -importkeystore -srckeystore "$store" -srcalias sonora -srcstorepass:file "$t/pw" -destkeystore "$t/k.p12" -deststoretype PKCS12 -deststorepass:file "$t/pw" -destkeypass:file "$t/pw" 2> /dev/null
openssl pkcs12 -in "$t/k.p12" -passin "file:$t/pw" -nocerts -nodes 2> /dev/null | openssl pkey -out "$t/key"
openssl dgst -sha256 -sign "$t/key" -out SHA256SUMS.sig SHA256SUMS.txt
openssl dgst -sha256 -verify "$here/desktop/res/sonora.pub" -signature SHA256SUMS.sig SHA256SUMS.txt
cat SHA256SUMS.txt
