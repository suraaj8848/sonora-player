#!/usr/bin/env bash
# Makes the signed list of the files of a release. The app only installs an update that is in such a list.
# Usage: ./sums.sh <version> <folder with the finished files> <keystore> <file with password=...>
# Everything happens on this computer: the key is never copied to a disk or sent anywhere.
set -euo pipefail
v=$1; dir=$2; store=$3; props=$4; here=$(cd "$(dirname "$0")" && pwd); cd "$dir"
{ echo "Sonora $v"; sha256sum Sonora-"$v"*.apk Sonora-"$v"-windows.exe sonora_"$v"_amd64.deb; } > SHA256SUMS.txt
t=$(mktemp -d -p /dev/shm); chmod 700 "$t"; trap 'rm -rf "$t"' EXIT
sed -n 's/^password=//p' "$props" | tr -d '\n' > "$t/pw"
keytool -importkeystore -srckeystore "$store" -srcalias sonora -srcstorepass:file "$t/pw" -destkeystore "$t/k.p12" -deststoretype PKCS12 -deststorepass:file "$t/pw" -destkeypass:file "$t/pw" 2> /dev/null
openssl pkcs12 -in "$t/k.p12" -passin "file:$t/pw" -nocerts -nodes 2> /dev/null | openssl pkey -out "$t/key"
openssl dgst -sha256 -sign "$t/key" -out SHA256SUMS.sig SHA256SUMS.txt
openssl dgst -sha256 -verify "$here/desktop/res/sonora.pub" -signature SHA256SUMS.sig SHA256SUMS.txt
cat SHA256SUMS.txt
