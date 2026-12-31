# AndroidVPS Rooted

![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84) ![Root required](https://img.shields.io/badge/root-required-orange) ![Version 2.0.0](https://img.shields.io/badge/version-2.0.0-blue) ![License GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)

**Turn a rooted Android phone into a pocket Debian server.** Debian 12 arm64 runs in a native chroot and is managed from a Kotlin and Jetpack Compose app.

> Modified version of [AndroidVPS](https://github.com/bayurifkialghifari/android-vps) by Bayu Rifki Alghifari, based on v0.8.1, GPL-3.0. Maintained by **rafiikysn**; not affiliated with the original author.

**[Download the latest APK](https://github.com/rafiikysn/android-vps/releases/latest)**


## Features

AndroidVPS gives you one place to run and look after a Debian server on a rooted phone.

| Area | What it covers |
| --- | --- |
| **Server** | Start and stop the chroot, check status and metrics, arrange Home shortcuts, enable auto-start on boot. |
| **Services and projects** | Run and control nginx/Caddy, PHP-FPM, Node.js, databases and other supervised services; deploy PHP, static, Node.js, Python, Go and worker projects on their own ports. |
| **Runtimes and databases** | Install or switch PHP, Node.js, Go, Python, Hermes AI, 9Router, Caddy, MariaDB, PostgreSQL, OpenSSH and Supervisor; manage MariaDB databases. |
| **Remote access** | SSH, MCP server, Cloudflare Tunnel, ngrok, Tailscale, Tailscale Funnel and the Tinyauth-protected Private Dashboard. |
| **Sharing and bot** | FileHome, Samba shares, optional activity forwarding and a Telegram bot with commands. |
| **Automation and device** | Cron jobs synced with Debian, charge limiter with bypass charging, phantom-killer control and battery optimization. |

For step-by-step instructions, settings explanations and troubleshooting, read the **[User Manual](MANUAL.md)**.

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
7. Use **Settings → Power** for the charge limiter and bypass charging, and **Settings → Android phantom killer** to disable the phantom-process monitor. For detailed instructions on every screen and feature, read the [User Manual](MANUAL.md).

## Default ports

| Service | Port |
| --- | --- |
| nginx / Caddy | 8088 |
| Tinyauth | 3000 |
| Funnel Proxy | 8888 |
| Tailscale Funnel | 443 public Main, 8443 public Private Multi-App |
| FileHome | 8081 |
| AI Pocket | 8080 |
| Node.js demo | 3000 on fresh installs, or the detected/cached port (commonly 3010 on older trees) |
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
./gradlew assembleDebug -Pandroid.aapt2FromMavenOverride=$ANDROID_HOME/build-tools/36.0.0/aapt2
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The APK is written to `app/build/outputs/apk/debug/`. The `-Pandroid.aapt2FromMavenOverride` flag is needed on some Linux setups where Gradle's bundled aapt2 daemon fails to start; point it at the aapt2 binary in your Android SDK build-tools 36.0.0 directory.

| Folder | Contents |
| --- | --- |
| `app/src/main/java/com/vps/android/core/` | Server, chroot, runtime, project, cron, tunnel, MCP and networking logic |
| `app/src/main/java/com/vps/android/service/` | Foreground services, bot and charge limiter |
| `app/src/main/java/com/vps/android/ui/v33/` | Current Compose UI |
| `app/src/main/java/com/vps/android/ui/screens/` | Legacy and shared screens |
| `app/src/main/assets/scripts/` | Stack, runtime and private-dashboard installers |
| `scripts/` | Supervisor, boot, Hermes and 9Router scripts |

Pull requests are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md), [docs/building.md](docs/building.md) and the [modification guide](docs/MODIFYING.md).

## Screenshots

| **Home** | **Services** |
| :---: | :---: |
| <img src="docs/screenshots/home-v2.jpg" width="180" alt="Home screen showing server status, system metrics, shortcuts and running services"> | <img src="docs/screenshots/services-v2.jpg" width="180" alt="Services tab listing managed services, ports and status"> |

| **Runtimes** | **Terminal** |
| :---: | :---: |
| <img src="docs/screenshots/runtime-v2.jpg" width="180" alt="Runtimes tab with PHP and Node.js versions plus install buttons for Go and other runtimes"> | <img src="docs/screenshots/terminal-v2.jpg" width="180" alt="Built-in Debian bash terminal with root prompt and quick keys"> |

| **Settings** | |
| :---: | :---: |
| <img src="docs/screenshots/settings-v2.jpg" width="180" alt="Settings screen showing theme, server options and access controls"> | |

> Screenshots are from AndroidVPS 2.0.0 running on Android 17.

## Credits and license

- Original app: [AndroidVPS](https://github.com/bayurifkialghifari/android-vps) by Bayu Rifki Alghifari
- [Homedroid](https://github.com/sudiptacmd/homedroid), [libsu](https://github.com/topjohnwu/libsu), [cloudflared](https://github.com/cloudflare/cloudflared)
- [Hermes Agent](https://github.com/NousResearch/hermes-agent) by Nous Research, and 9Router
- [FileBrowser Quantum](https://github.com/gtsteffaniak/filebrowser) and Debian rootfs from [Anlinux-Resources](https://github.com/EXALAB/Anlinux-Resources)

Licensed under [GPL-3.0](LICENSE). Modifications © 2026 rafiikysn. No warranty. See [NOTICE](NOTICE) and [CHANGELOG.md](CHANGELOG.md).
