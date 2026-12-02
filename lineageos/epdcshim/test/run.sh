#!/bin/sh
# Host-side logic test of the commit wrapper with mocked libdrm/properties (macOS clang, ASan+UBSan).
# Not a device test: it checks props/CNT/ADDR/marker/waveform/flags/reject/own-commit logic only.
set -eu
cd "$(dirname "$0")"
xcrun clang -std=c11 -O1 -g -fsanitize=address,undefined -Wno-everything -I inc -o "${TMPDIR:-/tmp}/epdcshim-harness" harness.c
"${TMPDIR:-/tmp}/epdcshim-harness" | grep -v '^  \[4 '
