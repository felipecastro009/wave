#!/bin/sh
# Disposable identity trusted only by QaSeekHttpsTest's pinned loopback client.
set -eu
ref=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
dest="$ref/app/src/androidTest/assets/seek-lab"
mkdir -p "$dest"
if [ -f "$dest/server.pem" ] && [ -f "$dest/server-test-key.der" ]; then exit 0; fi
if [ -e "$dest/server.pem" ] || [ -e "$dest/server-test-key.der" ]; then
    echo "Partial HTTPS fixture; recover the matching pair before running" >&2
    exit 2
fi
umask 077
work=$(mktemp -d)
trap 'rm -f "$work/private.pem" "$work/server.pem" "$work/server-test-key.der"; rmdir "$work"' EXIT HUP INT TERM
openssl req -x509 -newkey rsa:2048 -sha256 -nodes -days 365   -subj '/CN=wave-test.googlevideo.com' -addext 'subjectAltName=DNS:wave-test.googlevideo.com'   -keyout "$work/private.pem" -out "$work/server.pem" >/dev/null 2>&1
openssl pkcs8 -topk8 -nocrypt -in "$work/private.pem" -outform DER -out "$work/server-test-key.der"
mv "$work/server.pem" "$work/server-test-key.der" "$dest/"
