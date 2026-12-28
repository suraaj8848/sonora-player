#!/usr/bin/env bash
# An imitated release: feed.sh <folder> <version> <address of the folder> <private key> <files...>
set -euo pipefail
d=$1; v=$2; at=$3; key=$4; shift 4; mkdir -p "$d"; for f in "$@"; do cp "$f" "$d/"; done; cd "$d"
{ echo "Sonora $v"; sha256sum Sonora-* sonora_* 2> /dev/null || true; } > SHA256SUMS.txt
openssl dgst -sha256 -sign "$key" -out SHA256SUMS.sig SHA256SUMS.txt
python3 -I - "$v" "$at" > latest <<'PY'
import json, os, sys
v, at = sys.argv[1:]
print(json.dumps({"tag_name": "v" + v, "body": "## Better\n- For the test", "assets": [{"name": n, "size": os.path.getsize(n), "browser_download_url": f"{at}/{n}"} for n in sorted(os.listdir(".")) if n != "latest"]}))
PY
