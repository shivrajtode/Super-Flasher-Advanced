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

# --- Root patcher tools (bundled, exec-able via jniLibs/lib*.so) ---
# Android 10+ W^X: binaries extracted to app data dir cannot exec
# (error=13). Manager apps ship patchers as lib/*.so for this reason;
# we do the same. Pinned official releases, SHA-256 verified:
#   Magisk v31.1 (topjohnwu/Magisk, GPL-3.0)
#   APatch 11307 (bmax121/APatch, GPL-3.0)
#   FolkPatch 115478 (LyraVoid/FolkPatch, GPL-3.0)
# Scripts/kpimg are data files -> assets/rootpatch/<manager>/.
patch_fetch() { # name url sha256
  local tmp="/tmp/sf-$1.apk"
  if [ ! -f "$tmp" ] || [ "$(sha256sum "$tmp" | cut -d' ' -f1)" != "$3" ]; then
    curl -fsSL "$2" -o "$tmp"
  fi
  [ "$(sha256sum "$tmp" | cut -d' ' -f1)" = "$3" ] || { echo "SHA mismatch $1" >&2; exit 1; }
  echo "$tmp"
}
MAGISK_APK=$(patch_fetch magisk https://github.com/topjohnwu/Magisk/releases/download/v31.1/Magisk-v31.1.apk 89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7)
APATCH_APK=$(patch_fetch apatch https://github.com/bmax121/APatch/releases/download/11307/APatch_11307_6ccd02f_HEAD-release-signed.apk ebe74d0c404d438bae4a3195708463ec70e9e4e54450b51a991cc9e735e57be5)
FOLK_APK=$(patch_fetch folkpatch https://github.com/LyraVoid/FolkPatch/releases/download/115478/FolkPatch_115478_93ffffc9_on_main-release.apk 133b5abf92bf894f1cb51e3158e7472a5041080ba8397fa13b3547fc3c4d995d)
python3 - "$MAGISK_APK" "$APATCH_APK" "$FOLK_APK" <<'PY'
import sys, zipfile, os
magisk, apatch, folk = sys.argv[1:4]
def put(apk, entry, dest):
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    with zipfile.ZipFile(apk) as z:
        data = z.read(entry)
    open(dest, 'wb').write(data)
    os.chmod(dest, 0o755)
    print('OK', dest, len(data))
for abi in ['arm64-v8a','armeabi-v7a','x86_64','x86']:
    base = f'app/src/main/jniLibs/{abi}'
    put(magisk, f'lib/{abi}/libbusybox.so', f'{base}/libpatchbusybox.so')
    put(magisk, f'lib/{abi}/libmagiskboot.so', f'{base}/libmagiskboot.so')
    put(magisk, f'lib/{abi}/libmagiskinit.so', f'{base}/libmagiskinit.so')
    put(magisk, f'lib/{abi}/libmagisk.so', f'{base}/libmagisk.so')
    put(magisk, f'lib/{abi}/libinit-ld.so', f'{base}/libinitld.so')
put(apatch, 'lib/arm64-v8a/libkptools.so', 'app/src/main/jniLibs/arm64-v8a/libkptoolsapatch.so')
put(folk, 'lib/arm64-v8a/libkptools.so', 'app/src/main/jniLibs/arm64-v8a/libkptoolsfolk.so')
for name, apk in [('magisk', magisk), ('apatch', apatch), ('folkpatch', folk)]:
    for f in ['boot_patch.sh', 'util_functions.sh']:
        put(apk, f'assets/{f}', f'app/src/main/assets/rootpatch/{name}/{f}')
    if name != 'magisk':
        put(apk, 'assets/kpimg', f'app/src/main/assets/rootpatch/{name}/kpimg')
PY
echo "Patch tools ready."
