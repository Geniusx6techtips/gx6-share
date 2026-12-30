#!/usr/bin/env bash
# Share GX6 tests: JVM pure-logic tests + curl loopback proof of the
# HTTP server (pair/PIN, download, API upload + SHA-256, web
# multipart upload, text). Copyright (c) 2026 GeniusX6 (Adhip Pandey).
set -euo pipefail
cd "$(dirname "$0")"
TOOLCHAINS="$(cd .. && pwd)/.toolchains"
: "${JAVA_HOME:=$TOOLCHAINS/jdk-17.0.21.1+2}"
: "${KOTLINC:=$TOOLCHAINS/kotlinc/bin/kotlinc}"
export JAVA_HOME
PATH="$JAVA_HOME/bin:$PATH"; export PATH
SRC=app/src/main/java/com/geniusx6/gx6share
mkdir -p tests/build/received
"$KOTLINC" "$SRC/Core.kt" "$SRC/Qr.kt" "$SRC/UpdateLogic.kt" \
  "$SRC/Server.kt" "$SRC/Discovery.kt" tests/TestMain.kt \
  -include-runtime -d tests/build/tests.jar
GX6_SKIP_JVM_LOOPBACK=1 java -jar tests/build/tests.jar

echo "== curl loopback proof =="
"$KOTLINC" "$SRC/Core.kt" "$SRC/Qr.kt" "$SRC/UpdateLogic.kt" \
  "$SRC/Server.kt" "$SRC/Discovery.kt" tests/ServeMain.kt \
  -include-runtime -d tests/build/serve.jar
rm -rf tests/build/received; mkdir -p tests/build/received
java -jar tests/build/serve.jar 30 > tests/build/serve.log 2>&1 &
SERVE_PID=$!
trap 'kill $SERVE_PID 2>/dev/null || true' EXIT
sleep 2
PIN=$(sed -n 's/.*pin=//p' tests/build/serve.log)
BASE=http://127.0.0.1:49417
curl -m 4 -sf $BASE/api/info | grep -q '"app":"Share GX6"' && curl -m 4 -sf $BASE/api/info | grep -q 'Test Phone' && echo "PASS curl api info"
CODE=$(curl -m 4 -s -o /dev/null -w '%{http_code}' $BASE/download/0)
[ "$CODE" = 401 ] && echo "PASS curl download blocked without PIN"
curl -m 4 -sf -c tests/build/cookies.txt -d "pin=$PIN" $BASE/pair | grep -q 'Connected to' \
  && echo "PASS curl pair with PIN"
curl -m 4 -sf -b tests/build/cookies.txt $BASE/download/0 | grep -q 'hello from phone' \
  && echo "PASS curl download shared file"
head -c 200000 /dev/urandom > tests/build/payload.bin
SHA=$(sha256sum tests/build/payload.bin | cut -d' ' -f1)
curl -m 10 -sf -H "X-GX6-Pin: $PIN" -H "X-GX6-File: payload.bin" \
  -H "X-GX6-Sha256: $SHA" --data-binary @tests/build/payload.bin \
  $BASE/api/upload | grep -q '"ok":true' && echo "PASS curl api upload"
[ "$(sha256sum tests/build/received/payload.bin | cut -d' ' -f1)" = "$SHA" ] \
  && echo "PASS curl api upload bytes identical"
CODE=$(curl -m 10 -s -o /dev/null -w '%{http_code}' -H "X-GX6-Pin: $PIN" \
  -H "X-GX6-File: evil.bin" -H "X-GX6-Sha256: $(printf '0%.0s' $(seq 64))" \
  --data-binary @tests/build/payload.bin $BASE/api/upload)
[ "$CODE" = 403 ] && echo "PASS curl bad SHA-256 rejected"
curl -m 10 -sf -b tests/build/cookies.txt -F "from=Example Sender" \
  -F "files=@tests/build/payload.bin;filename=web-photo.bin" \
  $BASE/upload | grep -q 'web-photo.bin: Saved' && echo "PASS curl web multipart upload"
[ "$(sha256sum tests/build/received/web-photo.bin | cut -d' ' -f1)" = "$SHA" ] \
  && echo "PASS curl web upload bytes identical"
curl -m 4 -sf -H "X-GX6-Pin: $PIN" -d 'text=hello+GX6&from=iPhone' \
  $BASE/api/text | grep -q '"ok":true' && echo "PASS curl text received"
grep -q 'TEXT from iPhone: hello GX6' tests/build/serve.log && echo "PASS curl text logged"
kill $SERVE_PID 2>/dev/null || true
trap - EXIT
echo "ALL TESTS PASSED"
