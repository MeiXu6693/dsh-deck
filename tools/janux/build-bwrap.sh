#!/usr/bin/env bash
# Build the Janux-only Bubblewrap executable against Alpine 3.21 aarch64.
# Inputs: an archive of containers/bubblewrap 362936aea0d5c6e70f7af75d2d44b5a914cb4ba2
# (git archive --format=tar --prefix=src/ HEAD | gzip -n) and the pinned signed
# Alpine packages from apk fetch. No root, on-device compilation or install scripts.
set -euo pipefail
inputs=$(realpath "${1:?directory containing the archives}")
output=$(realpath -m "${2:?output path for the executable}")
here=$(cd "$(dirname "$0")" && pwd)
build=$(mktemp -d)
trap 'rm -rf -- "$build"' EXIT
cd "$inputs"
sha256sum -c - <<'PINS'
71ca40fb4c3a69754c83e05c288c8ff8c0c319ce8ac1b039fd73dac2d604584d  bwrap-0131.tar.gz
a38830e12a1a23bfafbcf53be45475e503543cac5cb67209a545777d65467807  libcap-dev-2.78-r0.apk
7ca70d1d6d2822b108efd9c5909be8d7ffa86031c9dea1c775dd19439d812f52  libcap2-2.78-r0.apk
fa3a64b62ca02bbaab15a1d81f8b5b9b528eea3d80c6e1557262c60e4de48903  linux-headers-6.6-r1.apk
f37e73d41880bbc653b771c7d8962c8739bff773503f5155c14fab1bd7c4d52f  musl-1.2.5-r12.apk
638945ad611696b7be27f46c4839a3f487ccd1479b648dfe5e2bc87c4710d587  musl-dev-1.2.5-r12.apk
PINS
tar -xzf bwrap-0131.tar.gz -C "$build"
sys="$build/sys"
mkdir "$sys"
for p in libcap-dev-2.78-r0 libcap2-2.78-r0 linux-headers-6.6-r1 musl-1.2.5-r12 musl-dev-1.2.5-r12; do
    tar --ignore-zeros --warning=no-unknown-keyword -xzf "$p.apk" -C "$sys"
done
cd "$build/src"
patch --batch --fuzz=0 -p1 < "$here/android-devices.patch"
printf '%s\n' '#define PACKAGE_STRING "bubblewrap 0.13.1 (Deck Janux)"' >config.h
cc=aarch64-linux-gnu-gcc
lib="$sys/usr/lib"
"$cc" -std=gnu11 -O2 -fstack-protector-strong -fPIE -pie -mno-outline-atomics \
    -include limits.h -D_GNU_SOURCE -D_FORTIFY_SOURCE=2 -Wall -Werror=implicit-function-declaration \
    -nostdinc -isystem "$("$cc" -print-file-name=include)" -isystem "$sys/usr/include" \
    -nostdlib -Wl,--dynamic-linker=/lib/ld-musl-aarch64.so.1 -Wl,-z,relro,-z,now,-z,noexecstack \
    -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 \
    "$lib/Scrt1.o" "$lib/crti.o" bubblewrap.c bind-mount.c network.c utils.c chroot_realpath.c safe_openat.c \
    "$lib/libcap.so" "$lib/libc.so" -lgcc "$lib/crtn.o" -o bwrap
aarch64-linux-gnu-strip --strip-all bwrap
install -m755 bwrap "$output"
sha256sum "$output"
