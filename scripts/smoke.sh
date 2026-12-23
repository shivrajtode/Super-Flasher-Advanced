#!/bin/bash
set -e
mkdir -p screenshots
APK=$(ls apk/*.apk | head -1)
PKG=com.shivrajtode.superflasher
adb install -r "$APK"
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow || true
adb shell appops set --uid $PKG MANAGE_EXTERNAL_STORAGE allow || true
adb shell pm grant $PKG android.permission.READ_EXTERNAL_STORAGE || true
adb shell touch /sdcard/sfa-proof.txt || true
adb shell dumpsys deviceidle whitelist +$PKG || true
adb shell am start -n $PKG/.MainActivity
sleep 6
shot() { adb exec-out screencap -p > "screenshots/$1.png"; }
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || true
  python3 - "$1" <<'PY' > /tmp/tap.txt
import re,sys
try: x=open('/tmp/ui.xml').read()
except: x=''
m=re.search(r'text="'+re.escape(sys.argv[1])+r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}" if m else "")
PY
  read X Y < /tmp/tap.txt || true
  if [ -n "$X" ]; then adb shell input tap $X $Y; sleep 2; return 0; else return 1; fi
}

tap_tab() {
  # Tabs: unselected icon has content-desc=label, selected shows text=label.
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || true
  python3 - "$1" <<'PYEOF' > /tmp/tap.txt
import re,sys
try: x=open('/tmp/ui.xml').read()
except: x=''
name=re.escape(sys.argv[1])
m=(re.search(r'content-desc="'+name+r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
   or re.search(r'text="'+name+r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x))
print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}" if m else "")
PYEOF
  read X Y < /tmp/tap.txt || true
  if [ -n "$X" ]; then adb shell input tap $X $Y; sleep 2; return 0; else echo "TAB_NOT_FOUND:$1"; return 1; fi
}
shot 01-launch
# Dismiss any system dialog, scroll setup to bottom, tap Skip/Continue
adb shell input keyevent 4; sleep 1
for i in 1 2 3; do adb shell input swipe 540 1900 540 600 350; sleep 1; done
shot 02-setup-bottom
tap_text "Skip for now" || tap_text "Continue" || adb shell input tap 540 2100
sleep 3; shot 03-home
for tab in Files Storage Tools Console Settings Home; do
  tap_tab "$tab" || true; shot "tab-$tab"
done
tap_tab "Settings" || true; shot 09-settings
adb shell input swipe 540 1800 540 700 400; sleep 1; shot 10-settings-scroll
# Theme switching proof: White then AMOLED
tap_text "White" || { adb shell input swipe 540 1800 540 900 400; sleep 1; tap_text "White" || true; }
sleep 2; shot 11-theme-white
tap_text "AMOLED" || true
sleep 2; shot 12-theme-amoled
# Quit popup proof
for i in 1 2 3; do adb shell input swipe 540 1800 540 700 400; sleep 1; done
tap_text "Quit completely" || true
sleep 2; shot 13-quit-popup
tap_text "Cancel" || true
sleep 1
# Installed-apps picker proof (browsable without a target)
tap_tab "Home" || true
shot 14-home-again
for i in 1 2; do adb shell input swipe 540 1800 540 800 400; sleep 1; done
tap_text "Install APK" || true
sleep 2; shot 15-install-dialog
tap_text "From installed apps" || true
sleep 4; shot 16-installed-apps
# Multi-select proof: tap a row -> checkbox ticks, bottom Install pill appears
adb shell input tap 540 900; sleep 2; shot 16b-installed-apps-multi-select
tap_text "Close" || adb shell input keyevent 4
sleep 1
# Files roots proof (Internal / Root Directory / SD Card chips)
tap_tab "Files" || true; sleep 1; shot 17-files
tap_text "Root Directory" || true; sleep 2; shot 18-files-root
tap_text "SD Card" || true; sleep 2; shot 19-files-sd
# Folder-back proof: Storage subfolder shows ".. Previous folder",
# device back goes one folder up (not Home), back at root goes Home.
adb shell mkdir -p /sdcard/Download/sfa-subfolder
adb shell touch /sdcard/Download/sfa-subfolder/proof.txt
tap_tab "Storage" || true; sleep 1; shot 24-storage-root
tap_text "Download" || true; shot 24b-storage-instant-nav; sleep 2
tap_text "sfa-subfolder" || true; sleep 2; shot 25-storage-subfolder-dotdot
adb shell input keyevent 4; sleep 2; shot 26-storage-back-one-folder
adb shell input keyevent 4; sleep 2; shot 27-storage-back-to-root
adb shell input keyevent 4; sleep 2; shot 28-back-at-root-goes-home
# 3-dot menu proof (vc20 crashed here): Storage root, tap first Actions
adb shell touch /sdcard/sfa-proof.txt
tap_tab "Storage" || true; sleep 1
for attempt in 1 2 3; do
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || true
python3 - <<'PYEOF' > /tmp/tap.txt
import re
try: x=open('/tmp/ui.xml').read()
except: x=''
m=re.search(r'content-desc="Actions"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}" if m else "")
PYEOF
read X Y < /tmp/tap.txt || true
if [ -n "$X" ]; then break; fi
adb shell input swipe 540 1500 540 800 300; sleep 1
done
if [ -n "$X" ]; then adb shell input tap $X $Y; sleep 2; else echo "ACTIONS_BUTTON_NOT_FOUND"; adb shell uiautomator dump /sdcard/ui.xml; adb pull /sdcard/ui.xml screenshots/ui-actions-fail.xml || true; exit 1; fi
shot 29-storage-3dot-menu
adb shell pidof $PKG >/dev/null && echo "APP_ALIVE_AFTER_3DOT" || { echo "APP_CRASHED_AFTER_3DOT"; exit 1; }
adb shell input keyevent 4; sleep 1

# --- Gallery screenshots for the public README ---
# Console + file-picker button (type a file command)
tap_tab "Console" || true; shot 30-console
tap_text "Command" || adb shell input tap 540 420; sleep 1
adb shell input text "adb%ssideload"; sleep 2; shot 31-console-picker
adb shell input keyevent 4; sleep 1
# Tools tab + Payload inspector + Firmware Extractor + Patch boot
tap_tab "Tools" || true; shot 31b-tools-tab
tap_text "Payload Inspector" || true; sleep 2; shot 32-payload
adb shell input keyevent 4; sleep 1
tap_text "Firmware Extractor" || true; sleep 2; shot 32b-firmware-extractor
adb shell input keyevent 4; sleep 1
tap_text "Patch boot (root)" || true; sleep 3; shot 32c-patch-boot
adb shell input keyevent 4; sleep 1
adb shell input keyevent 4; sleep 1
# Settings -> About -> Buy Me a Coffee QR
tap_tab "Settings" || true
for i in 1 2 3; do adb shell input swipe 540 1800 540 700 400; sleep 1; done
tap_text "About" || true; sleep 3; shot 33-about
for i in 1 2 3; do adb shell input swipe 540 1800 540 700 400; sleep 1; done
tap_text "Buy Me a Coffee" || true; sleep 4; shot 34-coffee-qr
adb shell input keyevent 4; sleep 1
# Update popup (demo extra, sample data)
adb shell am force-stop $PKG; sleep 1
adb shell am start -n $PKG/.MainActivity --ez demo_update true
sleep 4; shot 35-update-popup
tap_text "Later" || true; sleep 1

# Wavy notification + bubble metadata + background job proof
adb shell am force-stop $PKG; sleep 1
adb shell am start -n $PKG/.MainActivity --ez demo_job true
sleep 4; shot 36-sideload-progress
shot 19b-job-popup-blur
sleep 4
adb shell dumpsys notification --noredact | grep -B2 -A8 "$PKG" | head -60 || true
adb shell cmd statusbar expand-notifications; sleep 2; shot 20-notification-wavy
adb shell cmd statusbar collapse; sleep 1
# Leave the app: finish activity, job must continue under FGS
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME; sleep 1
adb shell input keyevent 187; sleep 2; shot 21-recents
adb shell input swipe 540 1200 540 300 300; sleep 3
adb shell dumpsys notification --noredact | grep -m2 -i "Push" || echo "JOB_NOTIFICATION_GONE"
adb shell cmd statusbar expand-notifications; sleep 2; shot 22-notification-background
adb shell cmd statusbar collapse; sleep 1
adb shell am start -n $PKG/.MainActivity; sleep 3; shot 23-reopen-job-state

# Bundled binary proof: libadb.so present + executable in nativeLibraryDir
NLIB=$(adb shell dumpsys package $PKG | grep -m1 legacyNativeLibraryDir | sed 's/.*legacyNativeLibraryDir=//' | tr -d '\r')/x86_64
echo "nativeLibraryDir=$NLIB"
adb shell ls -l "$NLIB" || true
adb shell "$NLIB/libadb.so" version || echo "BINARY_VERSION_FAILED"
adb shell "$NLIB/libfastboot.so" --version || echo "FASTBOOT_VERSION_FAILED"
echo "smoke done"; ls -la screenshots/
