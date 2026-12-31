# AndroidVPS Rooted

![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84) ![Root required](https://img.shields.io/badge/root-required-orange) ![Version 2.0.0](https://img.shields.io/badge/version-2.0.0-blue) ![License GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)

**Turn a rooted Android phone into a pocket Debian server.** Debian 12 arm64 runs in a native chroot and is managed from a Kotlin and Jetpack Compose app.

> Modified version of [AndroidVPS](https://github.com/bayurifkialghifari/android-vps) by Bayu Rifki Alghifari, based on v0.8.1, GPL-3.0. Maintained by **rafiikysn**; not affiliated with the original author.

**[Download the latest APK](https://github.com/rafiikysn/android-vps/releases/latest)**

Package: `com.vps.android` · Version: `2.0.0`

## Features

- **Native chroot:** Debian 12 arm64 with mounts isolated in their own namespace (`unshare -m`).
- **Rootfs adoption:** reuse an existing Debian install, or download a fresh one.
- **Root managers:** Magisk, KernelSU and APatch, with optional autostart through `service.d`.
- **Home:** server status, OS and rootfs path, LAN IP, root manager, CPU/RAM/disk/network metrics, editable shortcuts and a service preview.
- **Services:** start, stop, restart, logs, auto-start, crash watchdog, health check, per-service LAN access, adopt or kill detected apps, and publish through a tunnel.
- **Projects:** PHP, Node.js, Python, Go, static sites and Supervisor workers with their own port, health state, disk usage, logs and a project terminal.
- **Terminal:** a real Debian PTY shell.
- **Web stack:** nginx or Caddy, PHP-FPM, Node.js demo, MariaDB, PostgreSQL and Supervisor.
- **Runtimes:** PHP, Node.js, Go, Python, Hermes AI, 9Router, Caddy, databases, OpenSSH and Supervisor, installed with streaming logs.
- **Remote access and tunnels:** SSH, Cloudflare Tunnel, Tailscale, ngrok, and Tailscale Funnel with Public Main (443) and Private Multi-App (8443).
- **One-Gate Private Dashboard:** Tinyauth and nginx protect the private dashboard; every app route uses `auth_request`. Secret path, credentials and app cards are editable in the app.
- **Sharing:** FileHome (FileBrowser Quantum), Samba, and an optional Activity Viewer that forwards FileHome activity to Telegram.
- **Cron:** reads Debian's `/etc/crontab`, `/etc/cron.d` and user crontabs, keeps them in sync with the app list, and lets you add, edit, enable/disable, delete and inspect logs for both app and system jobs.
- **Telegram bot:** long polling with `/start`, `/help`, `/status`, `/ip`, `/services`, `/restart`, `/sh`, `/apt` and `/storage`, plus an optional Hermes bridge.
- **AI and games:** Hermes AI gateway, 9Router, optional AI Pocket detection on port 8080, and PaperMC with automatic Java selection.
- **Device controls:** charge limiter with stop threshold and bypass charging, plus an Android phantom-killer toggle.
- **Operations:** full Debian backup and restore, project manifest export, and an optional token-protected MCP server with an opt-in root shell tool.

## What this fork changes

| | Original | This fork |
| --- | --- | --- |
| Engine | proot | Native chroot |
| Root | Not needed | Required |
| Mount isolation | proot, no real mounts | Private mount namespace (`unshare -m`) |
| Rootfs deletion | No mount check | Refused while anything is mounted inside |
| Rootfs location | App storage | `/data/local/debian` or an existing one |
| Hermes Agent, 9Router | No | Yes |
| Start on reboot | No service.d script | Magisk, KernelSU or APatch `service.d` |
| UI | Legacy screens | Four-tab Compose UI with service, project, cron and tunnel controls |

## Requirements

- Android 10 or newer (minSdk 29), arm64
- Root through Magisk, KernelSU or APatch
- Free storage for the Debian rootfs and any runtimes, games or AI tools you install

## Getting started

1. Install the APK from [Releases](https://github.com/rafiikysn/android-vps/releases) and grant root access.
2. On **Home**, use the detected Debian rootfs, or download one.
3. Install the stack, then tap **Start server**.
4. Open **Settings → Access → Runtimes & databases** to install runtimes, databases, SSH, Supervisor, Caddy, Hermes AI and 9Router. The **Schedules** tab there manages cron jobs.
5. Open **Settings → Access** for **Bot**, **Samba** and **FileHome**.
6. Optional: enable **Auto-start on boot** under **Settings → Server**, and add shortcuts for Tailscale, Tunnel, PaperMC, Samba, FileHome or Bot on **Home**.
7. Use **Settings → Data → Backup & restore** before large changes, and **Settings → Power** for the charge limiter.

## Default ports

| Service | Port |
| --- | --- |
| nginx / Caddy | 8088 |
| Tinyauth | 3000 |
| Funnel Proxy | 8888 |
| Tailscale Funnel | 443 public Main, 8443 public Private Multi-App |
| FileHome | 8081 |
| AI Pocket | 8080 |
| Node.js demo | 3000 or the detected port |
| Samba | 445 |
| SSH | 2222 |
| MariaDB | 3306 |
| PostgreSQL | 5432 |
| Hermes AI gateway | 8642 |
| MCP server | 8790 |
| 9Router | 20128 |
| PaperMC | 25565 |
| ngrok inspector | 4040 |

## Security

> **Use at your own risk.** This app runs as root and can damage data if something goes wrong. It comes with no warranty. Back up your device first.

**Safeguards**

- Mounts are isolated in a private namespace.
- Tinyauth, Funnel Proxy, Caddy, MariaDB and PostgreSQL stay on loopback.
- AI Pocket, FileHome, the Node demo and the nginx gate listen on 127.0.0.1 by default; enable LAN access per service in its detail sheet when needed. Direct app ports bypass the gate login; the nginx gate itself still requires Tinyauth login.
- The MCP server requires a token and is closed to the network by default; its shell tool is off until enabled.
- Deleting the rootfs is refused while anything is still mounted inside it.
- Cron files in the Debian tree are normalized to `root:root` so the cron daemon actually accepts them.

**Risks**

- Services run as **real root**, and a chroot is not a sandbox.
- The MCP shell tool and the Telegram bot's `/sh` and `/apt` commands give root shell access. Leave system commands off unless needed.
- 9Router and Hermes AI store credentials or API keys; keep them on trusted networks.
- Back up an existing rootfs before adopting it.

## Troubleshooting

| Problem | Try |
| --- | --- |
| No root prompt | Allow the app in your root manager |
| Services stop with the screen off | Disable battery optimisation for the app |
| Nothing starts after reboot | Check `<rootfs>/etc/vps/boot.log` |
| Port already in use | Stop the other program using that port |
| Cron job missing | Open the Schedules tab or tap **Sync**; check the selected rootfs is the active Debian tree |
| Tunnel or publish fails | Check the provider token/CLI and the service is running |

## Build and modify

Requires JDK 21 and Android SDK 36. Gradle 8.14.3 is included through the wrapper.

```bash
git clone https://github.com/rafiikysn/android-vps.git
cd android-vps
export ANDROID_HOME=$HOME/android-sdk
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The APK is written to `app/build/outputs/apk/debug/`.

| Folder | Contents |
| --- | --- |
| `app/src/main/java/com/vps/android/core/` | Server, chroot, runtime, cron, networking and backup logic |
| `app/src/main/java/com/vps/android/service/` | Foreground services, bot and charge limiter |
| `app/src/main/java/com/vps/android/ui/v33/` | Current Compose UI |
| `app/src/main/java/com/vps/android/ui/screens/` | Legacy and shared screens |
| `app/src/main/assets/scripts/` | Stack, runtime and private-dashboard installers |
| `scripts/` | Supervisor, boot, Hermes and 9Router scripts |

Pull requests are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md), [docs/building.md](docs/building.md) and the [modification guide](docs/MODIFYING.md).

## Screenshots

| **Home** | **Services** |
| :---: | :---: |
| <img src="docs/screenshots/home.jpg" width="180" alt="Home screen showing server status, system metrics, and stack installer"> | <img src="docs/screenshots/proces.jpg" width="180" alt="Services tab showing supervised processes"> |

| **Runtimes** | **Terminal** |
| :---: | :---: |
| <img src="docs/screenshots/runtime.jpg" width="180" alt="Runtimes tab for managing Go, Python, Hermes AI, and 9Router installations"> | <img src="docs/screenshots/terminal.jpg" width="180" alt="Built-in Debian bash terminal displaying system info via neofetch"> |

| **Settings** | |
| :---: | :---: |
| <img src="docs/screenshots/setting.jpg" width="180" alt="Settings screen for root access, chroot filesystem path, and device optimizations"> | |

> Screenshots are from an earlier UI build on a rooted Redmi 10C running LineageOS (Android 17).

## Credits and license

- Original app: [AndroidVPS](https://github.com/bayurifkialghifari/android-vps) by Bayu Rifki Alghifari
- [Homedroid](https://github.com/sudiptacmd/homedroid), [libsu](https://github.com/topjohnwu/libsu), [cloudflared](https://github.com/cloudflare/cloudflared)
- [Hermes Agent](https://github.com/NousResearch/hermes-agent) by Nous Research, and 9Router
- [FileBrowser Quantum](https://github.com/gtsteffaniak/filebrowser) and Debian rootfs from [Anlinux-Resources](https://github.com/EXALAB/Anlinux-Resources)

Licensed under [GPL-3.0](LICENSE). Modifications © 2026 rafiikysn. No warranty. See [NOTICE](NOTICE) and [CHANGELOG.md](CHANGELOG.md).
