<p align="center">
  <img src="assets/banner.svg" alt="Super Flasher Advanced" width="100%">
</p>

<p align="center">
  <b>Flash, sideload and rescue a second Android device over USB OTG — from your phone or tablet, no PC needed.</b>
</p>

<p align="center">
  <a href="https://github.com/shivrajtode/Super-Flasher-Advanced/releases/latest"><img src="https://img.shields.io/github/v/release/shivrajtode/Super-Flasher-Advanced?label=latest%20release" alt="Latest release"></a>
  <a href="https://github.com/shivrajtode/Super-Flasher-Advanced/releases"><img src="https://img.shields.io/github/downloads/shivrajtode/Super-Flasher-Advanced/total" alt="Downloads"></a>
  <img src="https://img.shields.io/badge/status-beta-orange" alt="Beta">
  <img src="https://img.shields.io/badge/Android-8.0%2B-brightgreen" alt="Android 8.0+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT license"></a>
</p>

## Related projects — pick your platform

> **No PC? You're in the right place.** Super Flasher Advanced is the **no-PC alternative** — flash, sideload and rescue a second Android device straight from your phone or tablet over USB OTG, in Root, Shizuku or Non-root mode. No computer needed.

More flashing tools by the same developer:

- **[FlashKit Desktop](https://github.com/shivrajtode/Flashkit-Desktop)** — the **PC version**: flash, sideload and rescue Android devices over USB from your Windows PC — one universal exe, no install. [![Stars](https://img.shields.io/github/stars/shivrajtode/Flashkit-Desktop?style=flat-square)](https://github.com/shivrajtode/Flashkit-Desktop/stargazers)
- **[FlashKit (Termux)](https://github.com/shivrajtode/flashkit)** — the **Termux version**: flash, sideload and rescue a second Android device over OTG from a rooted phone, powered by Termux. [![Stars](https://img.shields.io/github/stars/shivrajtode/flashkit?style=flat-square)](https://github.com/shivrajtode/flashkit/stargazers)

> [!WARNING]
> **Beta testing phase.** Super Flasher Advanced is currently in beta.
> It is tested on real hardware, but bugs are possible — please back up
> important data before flashing, use files made for your exact device,
> and report any problems you find. Feedback is very welcome!

Super Flasher Advanced turns one Android device into a portable flashing
station for another. Connect the target with an OTG cable and sideload ROMs,
flash partitions, install apps, browse the target's files and run
adb/fastboot commands — all from a clean, beginner-friendly interface.

## Download

Get the APK from the [beta releases](https://github.com/shivrajtode/Super-Flasher-Advanced/releases) (published as prereleases while the app is in beta).
The app updates itself: when a new version is published, an update popup
appears in the app and the new APK downloads and installs inbuilt
(**Settings → Check for updates** works any time).

## Modes

| Mode | How it talks to the target | USB popup |
| --- | --- | --- |
| **Root** | Bundled official adb/fastboot binaries run through `su` | No |
| **Shizuku (Beta)** | Same binaries in a Shizuku privileged process (falls back to the in-app engine when Shizuku runs as shell) | Only if fallback is needed |
| **Non-root** | In-app USB ADB/fastboot protocol engine with RSA key authentication | Once per device |

All three modes share the same screens, jobs, progress and logs.

## Features

- **Sideload ROM zip** from recovery, with live counting MB progress,
  wavy progress notification and floating bubble
- **Flash image to partition** (boot, recovery, vbmeta, …) — pick the
  partition, pick the image, flashing starts; progress shows
  Sending → Writing → 100% only when the bootloader confirms
- **GSI flash** (clean/dirty), **erase partition**, reboot to
  system / recovery / bootloader / fastbootd
- **Install APK** from storage or **from installed apps** on this device —
  multi-select with checkboxes, split APKs included
- **Target files**: internal storage, root directory and SD card in every
  mode; copy, push, rename, move, delete and chmod with a full file manager
- **Storage**: MT-style host file manager with zip tools and previews
- **Console**: adb/fastboot commands with reference examples for both, a
  📎 file picker that appears automatically for file commands, and a
  confirmation before dangerous commands
- **Payload / OTA Inspector**: open an OTA zip, see the partitions inside
  `payload.bin`, extract only the ones you need
- **Firmware Extractor** (Tools tab): paste a firmware/OTA link and extract
  only the partitions you pick (for example `boot.img`) without downloading
  the full file — saved to `Download/SuperFlasher`
- **Patch boot (root)** (Tools tab): patch a `boot.img` with Magisk, APatch
  or FolkPatch directly in the app, no downloads, then flash it; includes a
  searchable guide for other root solutions
- **Connect phone on Wi-Fi**: search for phones on the same Wi-Fi (easiest),
  pair with a 6-digit code or QR code, auto-reconnect, and control the other
  phone — live full-screen screen view with tap, swipe and press-and-hold,
  volume/power/home/back buttons, send/take files, install apps, screenshot
  and phone logs
- **Rescue Doctor**, recovery stuck/black-screen fix, partition viewer,
  app manager / debloat, live logcat, screenshot and backup
- Real device-state detection (ADB, recovery, sideload, fastboot,
  fastbootd, BROM, EDL) with a live state chip over job popups and a
  blurred background while flashing
- Pull-to-refresh, a draggable scroll bar on every list, and every screen
  opens from the top
- Blur effects can be turned off in Settings for low-end phones; the app
  suggests this itself after repeated crashes
- **Inbuilt updates** from GitHub Releases

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/setup.png" width="240" alt="Setup"><br><sub>Setup &amp; permissions</sub></td>
    <td align="center"><img src="docs/screenshots/home.png" width="240" alt="Home"><br><sub>Home — modes &amp; tools</sub></td>
    <td align="center"><img src="docs/screenshots/sideload.png" width="240" alt="Sideloading"><br><sub>Sideloading a ROM</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/files.png" width="240" alt="Target files"><br><sub>Target files</sub></td>
    <td align="center"><img src="docs/screenshots/storage.png" width="240" alt="Storage"><br><sub>Storage file manager</sub></td>
    <td align="center"><img src="docs/screenshots/console.png" width="240" alt="Console"><br><sub>Console + file picker</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/installed-apps.png" width="240" alt="Installed apps"><br><sub>Multi-select app install</sub></td>
    <td align="center"><img src="docs/screenshots/payload.png" width="240" alt="Payload inspector"><br><sub>Payload / OTA Inspector</sub></td>
    <td align="center"><img src="docs/screenshots/update.png" width="240" alt="Update popup"><br><sub>Inbuilt update popup</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/settings.png" width="240" alt="Settings"><br><sub>Settings</sub></td>
    <td align="center"><img src="docs/screenshots/about.png" width="240" alt="About"><br><sub>About</sub></td>
    <td align="center"><img src="docs/screenshots/coffee.png" width="240" alt="Buy Me a Coffee"><br><sub>Buy Me a Coffee</sub></td>
  </tr>
</table>

## Usage

1. Install the APK and finish the setup steps (files access, notifications,
   background, install-unknown-apps for inbuilt updates, mode choice).
2. Connect the target device with a USB OTG cable.
3. The Home card shows the detected state — pick an action and follow the
   progress popup. Long jobs keep running in the background with a
   progress notification.

> [!WARNING]
> Flashing can **erase data or make a device unbootable**. Use files made
> for your exact device, charge both devices, back up what matters, and
> read each confirmation before you tap. This app is provided as-is,
> **at your own risk**.

## Build from source

```sh
bash scripts/fetch-binaries.sh   # pinned, SHA-verified adb/fastboot binaries
./gradlew assembleDebug testDebugUnitTest
```

The GitHub Actions workflow builds the APK, runs the unit tests and an
emulator smoke test with screenshots on every push. Release builds are
signed with the project's permanent key (supplied through CI secrets,
never committed), so updates install over previous versions.

## Support

If Super Flasher Advanced saved you a trip to a PC, you can support its
development from **Settings → About → Buy Me a Coffee** in the app, or
scan the QR code below:

<p align="center">
  <img src="assets/coffee-qr.png" alt="Buy Me a Coffee QR code" width="260">
</p>

## Credits

- Developer: **Shivraj Tode** — [GitHub](https://github.com/shivrajtode) ·
  Telegram: [Updates](https://t.me/shivrajtode) ·
  [Discussion](https://t.me/shivrajtodechat) ·
  [Profile](https://t.me/Shivraj_editx)
- Bundled adb/fastboot binaries: Android platform-tools 34.0.0 (AOSP,
  Apache License 2.0), fetched pinned and SHA-verified by
  `scripts/fetch-binaries.sh`
- [Shizuku](https://github.com/RikkaApps/Shizuku) API for the Shizuku mode

## License

[MIT](LICENSE) — see the LICENSE file. Bundled platform-tools binaries
remain under the Apache License 2.0.

<br>

<div align="center">

<a href="https://t.me/Shivraj_editx"><img src="https://t.me/i/userpic/320/Shivraj_editx.jpg" width="105" height="105" alt="@Shivraj_editx on Telegram: the live profile picture"></a>&nbsp;<a href="https://t.me/Shivraj_editx"><img src="assets/author-card.svg" alt="Made by @Shivraj_editx on Telegram, creator of Super Flasher Advanced" width="420" height="105"></a>

If Super Flasher Advanced helped you, drop a ⭐ on the repo. It really helps!

<sub>Super Flasher Advanced · MIT License · See <a href="LICENSE">LICENSE</a></sub>

</div>
