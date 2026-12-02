#!/bin/sh
# Static self-check of the built shim against the Palma's own vendor binaries. Laptop only.
# Output also goes to build/selfcheck.txt. Exit 1 on any FAIL.
set -u
cd "$(dirname "$0")"
NDK=${NDK:-$HOME/palma/tools/android-sdk/ndk/30.0.16248370}
TC=$NDK/toolchains/llvm/prebuilt/darwin-x86_64
NM=$TC/bin/llvm-nm
RE=$TC/bin/llvm-readelf
SYSLIB=$TC/sysroot/usr/lib/aarch64-linux-android/30
V=${VENDOR:-$HOME/palma/pulled/vendor-native}
COMP=$V/vendor.qti.hardware.display.composer-service
MDI=${MDI:-$HOME/palma/re/ghidra/out/mdi/composer.syms.txt}
SO=build/libbooxepdc.so
fail=0
ok() { echo "PASS  $*"; }
bad() { echo "FAIL  $*"; fail=1; }
note() { echo "NOTE  $*"; }

{
echo "== libbooxepdc.so: $(shasum -a 256 $SO | cut -d' ' -f1)"
$RE -h $SO | grep -E "Class|Machine|Type:" | sed 's/^ */      /'
echo "      NEEDED: $($RE -d $SO | awk '/NEEDED/ {gsub(/[\[\]]/,"",$NF); printf "%s ", $NF}')"

exp=$($NM -D --defined-only $SO | awk '{print $3}' | sort | tr '\n' ' ')
[ "$exp" = "drmIoctl drmModeAtomicCommit " ] && ok "exports exactly: $exp" || bad "exports: $exp"

imps=$($NM -D --undefined-only $SO | awk '{print $2}' | sed 's/@.*//' | sort -u)
echo "      imports: $(echo $imps)"
echo "$imps" | grep -q '^__aarch64_' && bad "outline-atomics helpers imported" || ok "no __aarch64_* outline-atomics helpers"

# libdrm imports: must be in the stub list, and (where possible) imported from libdrm by a Palma vendor lib.
vdrm=$(for f in "$V"/*.so "$COMP"; do $NM -D --undefined-only "$f" | awk '{print $2}'; done | grep '^drm' | sort -u)
for s in $(echo "$imps" | grep '^drm'); do
  grep -qx "$s" epdcshim/stubs/libdrm.txt || bad "$s not in stubs/libdrm.txt"
  if echo "$vdrm" | grep -qx "$s"; then ok "$s: imported by a Palma vendor lib (exists in its libdrm)"
  else note "$s: no Palma vendor lib imports it; standard libdrm API, not verifiable without /vendor/lib64/libdrm.so"; fi
done
# Interposition: the hooked entry points must be what the composer's libraries call through PLT.
for s in drmModeAtomicCommit drmIoctl; do
  who=$(for f in "$V"/*.so; do $NM -D --undefined-only "$f" | awk '{print $2}' | grep -qx "$s" && basename "$f"; done | tr '\n' ' ')
  [ -n "$who" ] && ok "interposed $s is imported by: $who" || bad "nobody imports $s"
done
# libc/liblog/libdl imports must exist in the NDK API 30 stubs (the platform ABI the vendor runs).
for s in $(echo "$imps" | grep -v '^drm'); do
  if $NM -D --defined-only $SYSLIB/libc.so $SYSLIB/liblog.so $SYSLIB/libdl.so 2>/dev/null | awk '{print $3}' | sed 's/@.*//' | grep -qx "$s"; then :
  else bad "$s not exported by NDK API 30 libc/liblog/libdl"; fi
done
ok "all non-drm imports are in NDK API 30 libc/liblog/libdl"
strings -a $SO | grep -q 'EPDC_UPDATE_PARMS_ADDR' && strings -a $SO | grep -q 'EPDC_UPDATE_CNT' && ok "props looked up by name" || bad "prop names missing"

echo "== composer (optional addr path, default off)"
want=$(sed -n 's/^#define COMPOSER_SHA256 "\(.*\)"/\1/p' epdcshim/epdcshim.c)
have=$(shasum -a 256 "$COMP" | cut -d' ' -f1)
[ "$want" = "$have" ] && ok "COMPOSER_SHA256 matches the pulled composer ($have)" || bad "sha256: source $want, file $have"
python3 -I - "$COMP" epdcshim/epdcshim.c <<'EOF'
import re, struct, sys
b = open(sys.argv[1], 'rb').read(); src = open(sys.argv[2]).read()
assert struct.unpack_from('<Q', b, 0x20)[0] == 0x40, 'e_phoff'
print('PASS  composer e_phoff = 0x40 (base = AT_PHDR - 0x40)')
# file offset == vaddr for the text segment (checked in open-ioctls.md); verify via PT_LOAD
phoff, = struct.unpack_from('<Q', b, 0x20); n, = struct.unpack_from('<H', b, 0x38)
loads = []
for i in range(n):
    t, f, off, va, pa, fs, ms, al = struct.unpack_from('<IIQQQQQQ', b, phoff + 56 * i)
    if t == 1: loads.append((off, va, fs))
def word(va):
    for off, v, fs in loads:
        if v <= va < v + fs: return struct.unpack_from('<I', b, off + va - v)[0]
bad = 0
pairs = re.findall(r'\{0x([0-9a-f]+), 0x([0-9a-f]{8})\}', src)
for va, w in pairs:
    got = word(int(va, 16))
    if got != int(w, 16): print(f'FAIL  code word 0x{va}: source {w}, file {got:08x}'); bad = 1
if not bad: print(f'PASS  all {len(pairs)} CODE_CHECK words match the composer file')
sys.exit(bad)
EOF
[ $? = 0 ] || fail=1
if [ -f "$MDI" ]; then
  for a in 5ad1c:RefreshScreen 4b7f0:GetInstance; do
    grep -q "^0*${a%%:*} .*${a#*:}" "$MDI" && ok "0x${a%%:*} is ${a#*:} in the composer's MiniDebugInfo symbols" || bad "0x${a%%:*} not ${a#*:}"
  done
else note "MiniDebugInfo symbol list not found ($MDI)"; fi

echo "== ebcctl: $(shasum -a 256 build/ebcctl | cut -d' ' -f1)"
echo "      imports: $($NM -D --undefined-only build/ebcctl | awk '{print $2}' | sed 's/@.*//' | sort -u | tr '\n' ' ')"
grep -v '^ \*\|^//' ebcctl/ebcctl.c | grep -q '0x700c\|0x200000' && bad "ebcctl code references 0x700c/0x200000" || ok "ebcctl has no 0x700c / 0x200000 path"
grep -q 'if (s == 3)' ebcctl/ebcctl.c && ok "ebcctl refuses scheme 3" || bad "scheme 3 guard missing"
echo "== result: $([ $fail = 0 ] && echo PASS || echo FAIL)"
} 2>&1 | tee build/selfcheck.txt
grep -q '^== result: PASS' build/selfcheck.txt
