<div align="center">

<img src="docs/assets/icon.png" width="200" alt="Backstage">

# Backstage

A background DeX desktop for AI agents

[![release](https://img.shields.io/github/v/release/TheEggmanEmpire/Backstage?color=brightgreen&logo=github&label=release)](https://github.com/TheEggmanEmpire/Backstage/releases/latest)
[![Android](https://img.shields.io/badge/Android-13%2B-3DDC84?logo=android&logoColor=white)](#installation)
[![license](https://img.shields.io/badge/license-GPL--3.0-orange?logo=gnu&logoColor=white)](LICENSE)

<a href="https://github.com/TheEggmanEmpire/Backstage/releases/latest"><img src="https://raw.githubusercontent.com/Kunzisoft/Github-badge/main/get-it-on-github.png" width="260" alt="Get it on GitHub"></a>
<a href="https://ko-fi.com/W7W31W5S6S"><img src="docs/assets/support-on-kofi.png" width="260" alt="Support development on Ko-fi"></a>

</div>

---

Backstage runs a full desktop ([Dextop](https://github.com/NarYuki/Dextop)) on your phone and an AI agent that
operates its apps for you, in the background, with your own model and keys.

## Screenshots

<table>
  <tr>
    <th>Backstage app</th><th>Background popup</th><th>In-app chat</th><th>In-app agent work</th>
  </tr>
  <tr>
    <td><a href="https://raw.githubusercontent.com/TheEggmanEmpire/Backstage/main/docs/screenshots/Backstage_screenshot_1.jpg"><img src="docs/screenshots/Backstage_screenshot_1.jpg" width="200" alt="Backstage app"></a></td>
    <td><a href="https://raw.githubusercontent.com/TheEggmanEmpire/Backstage/main/docs/screenshots/Backstage_screenshot_2.jpg"><img src="docs/screenshots/Backstage_screenshot_2.jpg" width="200" alt="Background popup"></a></td>
    <td><a href="https://raw.githubusercontent.com/TheEggmanEmpire/Backstage/main/docs/screenshots/Backstage_screenshot_3.jpg"><img src="docs/screenshots/Backstage_screenshot_3.jpg" width="200" alt="In-app chat"></a></td>
    <td><a href="https://raw.githubusercontent.com/TheEggmanEmpire/Backstage/main/docs/screenshots/Backstage_screenshot_4.jpg"><img src="docs/screenshots/Backstage_screenshot_4.jpg" width="200" alt="In-app agent work"></a></td>
  </tr>
  <tr>
    <th colspan="2">In-app, unfolded view</th><th colspan="2">Backstage in action</th>
  </tr>
  <tr>
    <td colspan="2"><a href="https://raw.githubusercontent.com/TheEggmanEmpire/Backstage/main/docs/screenshots/Backstage_screenshot_5.jpg"><img src="docs/screenshots/Backstage_screenshot_5.jpg" width="410" alt="In-app, unfolded view"></a></td>
    <td colspan="2"><a href="https://raw.githubusercontent.com/TheEggmanEmpire/Backstage/main/docs/screenshots/Backstage_screenshot_6.jpg"><img src="docs/screenshots/Backstage_screenshot_6.jpg" width="410" alt="Backstage in action"></a></td>
  </tr>
  <tr>
    <th colspan="4">Video</th>
  </tr>
  <tr>
    <td colspan="4" align="center"><a href="https://github.com/TheEggmanEmpire/Backstage/blob/main/docs/screenshots/Backstage_demo.mp4"><img src="docs/screenshots/Backstage_demo.jpg" width="830" alt="Backstage video"></a></td>
  </tr>
</table>

## Features

**Agent**

- **Fork of Dextop**: all [Dextop](https://github.com/NarYuki/Dextop) features, with an AI agent built in.
- **AI agent harness**: can run the agent on [omp](https://github.com/can1357/oh-my-pi), made Android-compatible,
  under the hood to drive it on Android more effectively.
- **Desktop and phone**: the agent works on the virtual desktop in the background or on the phone screen; commands
  such as "open Maps on the desktop" or "launch WhatsApp on the phone" pick the right screen.
- **Per-app screens** (experimental, Android 14+): phone-sized virtual screens that each run one app without covering the
  phone. The agent works in the ones you have open, and its subagents can use their own. Watch and touch them on the
  start screen, or pop them out.
- **Fast native control**: precise taps, long presses, swipes, scrolling and right-clicks, and app launching.
- **ADB shell**: the agent runs shell commands with ADB rights, so it can also install and remove apps.
- **Linux**: the agent runs commands, scripts and background jobs in the phone's own Linux and works on its files, with
  a workspace per chat. Scripts can call the agent's phone functions.
- **Folders and Trash**: choose which phone folders Linux may use, each with full access, no deleting or read only.
  What is deleted or replaced in protected folders goes to a Trash and can be restored.
- **Your computers**: commands and files on your Mac, Linux or Windows computers over SSH.
- **Other Android devices**: pair your other phones, tablets and TVs over wireless ADB; the agent runs commands, installs
  apps, copies files and looks at their screens.
- **Own browser**: opens pages, fills forms, runs scripts, downloads files and takes full-page pictures, separate from
  your browser.
- **Files and photos**: share files with a chat, find photos by date, album or place, and turn recordings into text on
  the phone.
- **Android system**: apps, permissions, network, battery and storage as data, and changes to them with your approval.
- **Built-in tools**: web search and page reading, calendar, alarms and timers, weather, clipboard and notifications.
- **Instructions, rules and memory**: standing instructions for every task, rules per app, and memories the agent
  saves and recalls.
- **Skills**: add skills by hand or sync them from a GitHub repository.
- **Safety approvals**: sensitive actions wait for your OK; plan mode shows the plan before the agent acts.

**Automation**

- **Scheduled tasks**: run tasks at set times from the Automate tab; the agent can also schedule them itself.
- **Notification rules**: run an instruction when a matching notification arrives, with your approval or after a
  countdown.
- **Device events**: start tasks on Wi-Fi, Bluetooth, charging or battery changes.
- **Routines**: replay the steps of a finished task without the AI model.
- **Tasker, MacroDroid and broadcasts**: start tasks from your automation apps or any Android broadcast.
- **Voice**: speak tasks, hear the replies, and wake the agent with an on-device wake word.
- **Always at hand**: a floating chat bubble, a Quick Settings tile and notification actions.

**Connections**

- **MCP client**: connect remote MCP servers, or run them inside the phone's Linux, as extra tools.
- **MCP server**: let MCP clients on your computer drive the phone and desktop through Backstage. Off until you
  switch it on.
- **Same setup in Termux**: Backstage ships the omp coding agent. Pair Termux once, type `omp`, and it uses the same
  AI provider and key as Backstage, no second setup. The Backstage agent can also hand coding tasks to omp itself.

**Desktop and app**

- **Desktop popup**: show the desktop as a picture-in-picture window, or keep it running in the background, also
  while the phone is locked if you allow it (its apps are then usable without unlocking).
- **Updates and backup**: in-app updates, and settings export and restore.

## Installation

Android 13+, arm64.

1. Allow installing apps from outside the Play Store
   ([Android: install unknown apps](https://developer.android.com/distribute/marketing-tools/alternative-distribution#unknown-sources)).
2. Download the APK from the [latest release](https://github.com/TheEggmanEmpire/Backstage/releases/latest).
3. Install and start [Stellar](https://github.com/roro2239/Stellar), or alternatively
   [Shizuku Plus](https://github.com/thejaustin/ShizukuPlus).
4. Open Backstage and grant it access in Stellar (or Shizuku Plus).
5. Backstage starts with **Free models** (no account; Free Auto picks the best free model). For your own
   provider, open Settings → AI provider and set an OpenAI-compatible server (base URL and API key) or sign in
   with ChatGPT (paid plan).
6. Give the agent tasks in the Backstage app or from its notification.
7. Optional: add skills, instructions and MCP servers for the agent.

**Which APK?** Each release has two Backstage builds:

| APK | What it is |
|---|---|
| `backstage-<version>-arm64-v8a-release.apk` | **All-in-one.** Desktop and the full agent in one app. Use this one unless you need the Play build. |
| `backstage-play-<version>-arm64-v8a-release.apk` | **Play build.** The desktop starts with Stellar or Shizuku Plus. Full-screen and floating views use Android’s Display over other apps permission. The optional **Backstage-play-agent** companion (`backstage-play-agent-<version>-release.apk`) provides physical keyboard and mouse input, window layout, global navigation, and agent tools such as screen control, shell commands, app installs, skill scripts and OMP. Setup links to the companion download. The companion checks this repository's releases for updates. |

## Compatibility

| Environment | Status | Notes |
|---|---|---|
| Samsung DeX, One UI 8+ | Fully supported | Most complete environment; DeX-managed features use Samsung's implementation. |
| Samsung DeX, before One UI 8 | Limited, likely incompatible | Older DeX may lack the required display and window management. |
| Google Pixel | Limited | Depends on Android's freeform/desktop mode and hidden API access; some features may not work. |
| OPPO ColorOS desktop | Limited | The desktop shows, but system parts such as the taskbar may be missing. |
| Xiaomi HyperOS and MIUI | Not supported | Disabled. |
| Other Android devices | Experimental | Virtual display, mirroring and freeform support vary by maker, model and OS version. |

For the virtual desktop, Backstage follows the [Dextop](https://github.com/NarYuki/Dextop) upstream releases.

**Tested devices**

| Device | Status |
|---|---|
| Samsung Galaxy Z Fold8 | Fully supported |

## Feedback

Found a problem? [Open an issue](https://github.com/TheEggmanEmpire/Backstage/issues).
[Pull requests](https://github.com/TheEggmanEmpire/Backstage/pulls) are welcome and are reviewed before merging.

## More

[Changelog](CHANGELOG.md) ·
License GPL-3.0-or-later, a modified [Dextop](NOTICE.md)
