<!-- psy-suite:start -->
<p align="center"><sub>Part of the <b>Psy Suite</b></sub></p>
<table align="center">
  <tr>
    <td align="center" valign="top" width="25%">
      <a href="https://github.com/Psysonic/psysonic"><picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/Psysonic/psysonic/main/.github/psy-suite/psysonic-dark.svg"><img src="https://raw.githubusercontent.com/Psysonic/psysonic/main/.github/psy-suite/psysonic-light.svg" alt="Psysonic" height="28"></picture></a><br>
      <sub>Desktop music player for Navidrome and Subsonic</sub>
    </td>
    <td align="center" valign="top" width="25%">
      <a href="https://github.com/Psysonic/psysonic-hub"><picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/Psysonic/psysonic-hub/main/.github/psy-suite/psysonic-hub-dark.svg"><img src="https://raw.githubusercontent.com/Psysonic/psysonic-hub/main/.github/psy-suite/psysonic-hub-light.svg" alt="Psysonic Hub" height="28"></picture></a><br>
      <sub>Hand playback between your devices and control them from any of them</sub>
    </td>
    <td align="center" valign="top" width="25%">
      <a href="https://github.com/Psysonic/PsyTags"><picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/Psysonic/PsyTags/main/.github/psy-suite/psytags-dark.svg"><img src="https://raw.githubusercontent.com/Psysonic/PsyTags/main/.github/psy-suite/psytags-light.svg" alt="PsyTags" height="28"></picture></a><br>
      <sub>Tag editor with automatic album tagging</sub>
    </td>
    <td align="center" valign="top" width="25%">
      <a href="https://github.com/Psysonic/PsyAudio"><picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/Psysonic/PsyAudio/main/.github/psy-suite/psyaudio-dark.svg"><img src="https://raw.githubusercontent.com/Psysonic/PsyAudio/main/.github/psy-suite/psyaudio-light.svg" alt="PsyAudio" height="28"></picture></a><br>
      <sub>Bit-perfect CD ripper and audio converter</sub>
    </td>
  </tr>
</table>
<!-- psy-suite:end -->

<div align="center">

<br><br>
<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="psy-suite/psysonic-mobile-dark.svg">
    <img src="psy-suite/psysonic-mobile-light.svg" alt="Psysonic Mobile" width="360">
  </picture>
</h1>
<p align="center"><em>Unleash Your Music</em></p>

## Psysonic for iPhone, iPad, Android and Google TV

**The Psysonic music player for your self-hosted library, on the phone, in the car and on the TV.**

Built primarily for **Navidrome**, and working with other Subsonic-compatible servers.

<a href="https://discord.gg/AMnDRErm4u"><img src="https://img.shields.io/badge/Discord-Community-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Discord Community"></a> <a href="https://t.me/+GLBx1_xeH28xYTJi"><img src="https://img.shields.io/badge/Telegram-Community-26A5E4?style=for-the-badge&logo=telegram&logoColor=white" alt="Telegram Community"></a> <a href="https://ko-fi.com/psychotoxic"><img src="https://img.shields.io/badge/Ko--fi-Support%20Psysonic-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white" alt="Support Psysonic on Ko-fi"></a>

<br><br>

<img src="screenshots/tour.webp" alt="Psysonic on Android: home, album, player and library" width="320"/>

</div>

---

## Status

The mobile apps are in **beta**.

- **iOS / iPadOS:** join the [TestFlight beta](https://testflight.apple.com/join/WuYBtvWA).
- **Android:** closed test on Google Play. Join the [Psysonic Beta group](https://groups.google.com/g/psysonic-beta), then install through the [testing page](https://play.google.com/apps/testing/dev.psysonic.player).
- **Google TV / Android TV:** coming to the closed test on Google Play soon.

## What the apps do

- Your library from your own server, with a touch interface made for the phone.
- **CarPlay** and **Android Auto**, with voice requests through **Siri** and the Google Assistant.
- Lock screen and media controls, playback in the background.
- Downloads up to the **whole library** for offline listening; on mobile data, downloads wait for Wi-Fi unless you allow them.

## On the TV

<div align="center">
<img src="screenshots/tv-tour.webp" alt="Psysonic on Google TV: home, menu, albums, album, artists, player and genres" width="720"/>
</div>

A native app for Google TV and Android TV, made for the remote.

- Play On from the desktop or the phone, and control the TV from the [Psysonic Hub](https://github.com/Psysonic/psysonic-hub) or your phone.
- Albums, artists, playlists, genres, internet radio and continue listening.
- TalkBack reads everything in the app language, and the text follows the system font size.
- Runs on 32-bit devices too, like many projectors.

## How this repository relates to Psysonic

This repository follows [Psysonic](https://github.com/Psysonic/psysonic): Psysonic `main` is merged in regularly, so every desktop feature and fix reaches the phones and the TV. On top of that it carries the touch interface, the TV interface and the native iOS and Android code. The desktop app itself is developed and released in the [Psysonic repository](https://github.com/Psysonic/psysonic).

**Contributing:** changes that are not specific to the phones belong in [Psysonic](https://github.com/Psysonic/psysonic) and arrive here with the next merge. How the mobile code is organised, and what is deliberately different from the desktop, is described in [`MOBILE.md`](../MOBILE.md).

## License

GPL-3.0, like Psysonic. See [`LICENSE`](../LICENSE).
