#!/bin/bash
# Fetch bundled adb/fastboot binaries (Android platform-tools 34.0.0 builds
# for Android, Apache-2.0, from rendiix/termux-adb-fastboot) into jniLibs
# as libadb.so / libfastboot.so so Android extracts them executable into
# nativeLibraryDir. Pinned commit + git-blob SHA verification per file.
set -euo pipefail
cd "$(dirname "$0")/.."
COMMIT=4ba03b2422a50f626eae58f99977bef0424020a1
BASE="https://raw.githubusercontent.com/rendiix/termux-adb-fastboot/$COMMIT/binary_for_android12_up"

fetch() { # abi bin expected_blob_sha
  local abi="$1" bin="$2" want="$3"
  local dest="app/src/main/jniLibs/$abi/lib$bin.so"
  mkdir -p "$(dirname "$dest")"
  if [ -f "$dest" ]; then
    local have
    have=$(python3 -c "import hashlib,sys; d=open(sys.argv[1],'rb').read(); print(hashlib.sha1(b'blob '+str(len(d)).encode()+b'\0'+d).hexdigest())" "$dest")
    if [ "$have" = "$want" ]; then echo "OK (cached) $dest"; return; fi
  fi
  curl -fsSL "$BASE/$abi/bin/$bin" -o "$dest.tmp"
  local have
  have=$(python3 -c "import hashlib,sys; d=open(sys.argv[1],'rb').read(); print(hashlib.sha1(b'blob '+str(len(d)).encode()+b'\0'+d).hexdigest())" "$dest.tmp")
  if [ "$have" != "$want" ]; then
    echo "SHA mismatch for $abi/$bin: got $have want $want" >&2
    rm -f "$dest.tmp"; exit 1
  fi
  mv "$dest.tmp" "$dest"
  chmod 755 "$dest"
  echo "OK $dest"
}

fetch arm64-v8a    adb      f516604d877c857edebdf47388ba40003c1d7abc
fetch arm64-v8a    fastboot f203a0050c8841e4c2f7e98df767dcfdabcf8954
fetch armeabi-v7a  adb      9537bd1f4042df79face4a8fa41f928d199d3a61
fetch armeabi-v7a  fastboot 7dea58a1226584288dbbd19c9140565b5129c67c
fetch x86_64       adb      5d6fd39368c997faad9bd8c6fe1a1d7cad3f7a49
fetch x86_64       fastboot 349e95583f9e2202561e57ac56a7b571ebca92eb
fetch x86          adb      737cc91ddc59e9ac339b9032a439109aa32a0bbb
fetch x86          fastboot a208737ab502cd895e03e22b01013b30e1b949e9
echo "Binaries ready."
