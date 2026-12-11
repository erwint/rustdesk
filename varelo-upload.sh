#!/usr/bin/env bash
# Puts the last build of varelo-build.sh on ryowave.com, where Varelo's self-update fetches it.
#
# The APK is picked by the hash the build wrote (.varelo-build/out/rustdesk-varelo.sha256), not
# by name: an older APK next to it can't go up by mistake. The APK goes up first under a
# temporary name, its hash is checked on the server, then it replaces the old one, and only then
# does the new .sha256 go up: a phone never sees a hash whose APK isn't there yet. Finally both
# are fetched back over https and compared.
#
# Usage: ./varelo-upload.sh            (uses your ssh session to the web host)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
OUT="$ROOT/.varelo-build/out"
HOST="${VARELO_UPLOAD_HOST:-root@srv-n.unamail.net}"
DIR="/opt/mailcow-dockerized/data/web/ryowave.com/varelo"
URL="https://ryowave.com/varelo"

want=$(tr -d ' \n' < "$OUT/rustdesk-varelo.sha256")
[ ${#want} -eq 64 ] || { echo "no hash in $OUT/rustdesk-varelo.sha256"; exit 1; }
apk=""
for f in "$OUT"/*.apk; do
    [ "$(shasum -a 256 "$f" | cut -d' ' -f1)" = "$want" ] && { apk="$f"; break; }
done
[ -n "$apk" ] || { echo "no APK in $OUT matches ${want:0:8} - build again"; exit 1; }
echo "uploading $(basename "$apk") (${want:0:8}, $(wc -c < "$apk" | tr -d ' ') bytes)"

now=$(curl -fsS "$URL/rustdesk-varelo.sha256" | tr -d ' \n' || true)
if [ "$now" = "$want" ] && [ "$(curl -fsS "$URL/rustdesk-varelo.apk" | shasum -a 256 | cut -d' ' -f1)" = "$want" ]; then
    echo "already online, nothing to do"
    exit 0
fi

scp -q "$apk" "$HOST:$DIR/rustdesk-varelo.apk.new"
ssh "$HOST" "cd '$DIR' && [ \"\$(sha256sum rustdesk-varelo.apk.new | cut -d' ' -f1)\" = '$want' ] && mv rustdesk-varelo.apk.new rustdesk-varelo.apk && echo '$want' > rustdesk-varelo.sha256" \
    || { echo "upload damaged, nothing replaced"; exit 1; }

got_apk=$(curl -fsS "$URL/rustdesk-varelo.apk" | shasum -a 256 | cut -d' ' -f1)
got_sum=$(curl -fsS "$URL/rustdesk-varelo.sha256" | tr -d ' \n')
if [ "$got_apk" = "$want" ] && [ "$got_sum" = "$want" ]; then
    echo "online: ${want:0:8} - phones update on their next daily check, or 'Update Varelo Remote now'"
else
    echo "MISMATCH online: apk ${got_apk:0:8}, sha256 file ${got_sum:0:8}, wanted ${want:0:8}"
    exit 1
fi
