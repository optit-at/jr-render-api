#!/usr/bin/env bash
# Runs a built image the way a host runs it (read-only root, tmpfs /tmp, the
# image's non-root user, reports and fonts mounted read-only) and checks that it
# becomes healthy, renders Java and Groovy reports, embeds a font from a font
# extension jar in /fonts, and refuses a request without credentials. PDF
# compression is off so the font dictionaries can be read without a PDF library.
#
# Usage: scripts/smoke-test.sh [image]   (default jr-render-api:ci)
# CONTAINER_ENGINE=podman to use podman instead of docker.
set -euo pipefail

image="${1:-jr-render-api:ci}"
engine="${CONTAINER_ENGINE:-docker}"
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
name="jr-render-api-smoke-$$"
user=smoke
password="smoke-$$-$RANDOM"

cleanup() {
  "$engine" rm -f "$name" >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  "$engine" logs "$name" >&2 || true
  exit 1
}

image_user="$("$engine" image inspect -f '{{.Config.User}}' "$image")"
[ "$image_user" = "10001:10001" ] || fail "expected image user 10001:10001, got '$image_user'"

# The font extension: DejaVu Serif from the image itself, under the name the report uses.
mkdir -p "$work/reports" "$work/fonts" "$work/extension"
cp -r "$here/smoke/reports/." "$work/reports/"
cp -r "$here/smoke/font-extension/." "$work/extension/"
"$engine" create --name "$name-font" "$image" >/dev/null
"$engine" cp "$name-font:/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf" "$work/extension/fonts/SmokeSerif.ttf"
"$engine" rm "$name-font" >/dev/null
python3 -I - "$work/extension" "$work/fonts/smoke-fonts.jar" <<'EOF'
import os, sys, zipfile
source, target = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as jar:
    for folder, _, files in os.walk(source):
        for file in files:
            path = os.path.join(folder, file)
            jar.write(path, os.path.relpath(path, source))
EOF
chmod -R a+rX "$work"

"$engine" run -d --name "$name" --read-only --tmpfs /tmp \
  -p 127.0.0.1::8080 \
  -v "$work/reports:/reports:ro" -v "$work/fonts:/fonts:ro" \
  -e JR_AUTH_USER="$user" -e JR_AUTH_PASSWORD="$password" \
  -e JR_PDF_COMPRESSED=false \
  "$image" >/dev/null
port="$("$engine" port "$name" 8080/tcp | head -n 1 | sed 's/.*://')"
base="http://127.0.0.1:$port"

health=""
for _ in $(seq 1 120); do
  if health="$(curl -fsS "$base/health" 2>/dev/null)"; then
    break
  fi
  sleep 1
done
[ "$health" = '{"status":"ok","reports":2,"failed":0}' ] || fail "health: '$health'"
# The quadlet's health check runs this inside the container, with the curl the
# base image brings: a base image without it would keep every instance from
# starting.
"$engine" exec "$name" curl -fsS -o /dev/null http://127.0.0.1:8080/health || fail "health check inside the container"

code="$(curl -sS -o /dev/null -w '%{http_code}' "$base/jasperserver/rest_v2/reports/Smoke/java.pdf")"
[ "$code" = "401" ] || fail "expected 401 without credentials, got $code"

curl -fsS -u "$user:$password" -o "$work/java.pdf" "$base/jasperserver/rest_v2/reports/Smoke/java.pdf?name=world"
[ "$(head -c 5 "$work/java.pdf")" = "%PDF-" ] || fail "not a PDF"
grep -aq "/FontFile2" "$work/java.pdf" || fail "no embedded TrueType font"
grep -aq "+DejaVuSerif" "$work/java.pdf" || fail "the font extension's font is not embedded"

html="$(curl -fsS -u "$user:$password" "$base/jasperserver/rest_v2/reports/Smoke/groovy.html?name=abc")"
grep -q "Groovy says cba" <<<"$html" || fail "Groovy report: $html"

"$engine" logs "$name" 2>&1 | tail -n 5
echo "smoke test passed"
