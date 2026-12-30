#!/usr/bin/env bash
# Verify ELF program headers in the final APK, including the 32-bit build.
set -euo pipefail
apk=${1:?Pass the APK path}
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export LC_ALL=C
for abi in arm64-v8a armeabi-v7a; do
    lib="lib/$abi/libdexkit.so"
    unzip -p "$apk" "$lib" > "$tmp/lib.so"
    readelf -lW "$tmp/lib.so" > "$tmp/headers"
    count=0
    while read -r type offset address rest; do
        [[ "$type" == LOAD ]] || continue
        align=${rest##* }
        if (( align < 16384 || (address - offset) % 16384 != 0 )); then
            echo "$lib: incompatible LOAD segment at $offset (alignment $align)" >&2
            exit 1
        fi
        count=$((count+1))
    done < "$tmp/headers"
    (( count > 0 )) || exit 1
    echo "$lib: $count LOAD segments compatible with 16 KiB pages"
done
