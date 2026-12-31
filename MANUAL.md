# AndroidVPS User Manual

This is the instruction manual for AndroidVPS 2.0.0. It explains what each screen is for, what the buttons do, and how to set up the features step by step.

AndroidVPS runs Debian 12 (arm64) in a chroot on a rooted Android phone. The app is the control panel for that Debian system: you use it to start and stop the server, manage services, install runtimes, create projects, share files, connect remotely and control charging.

For installing the app, building it from source and license information, see [README.md](README.md).

> **Before you begin:** AndroidVPS uses real root access. Services inside Debian run as root on the device, and a chroot is not a security sandbox. Only install software you trust, protect your tokens and passwords, and keep your own backups.

## Contents

1. [Getting started](#1-getting-started)
2. [Home screen](#2-home-screen)
3. [Services](#3-services)
4. [Projects](#4-projects)
5. [Runtimes and databases](#5-runtimes-and-databases)
6. [Scheduled jobs (cron)](#6-scheduled-jobs-cron)
7. [Terminal](#7-terminal)
8. [SSH, MCP and tunnels](#8-ssh-mcp-and-tunnels)
9. [Private Dashboard (One-Gate)](#9-private-dashboard-one-gate)
10. [File sharing](#10-file-sharing)
11. [Telegram bot](#11-telegram-bot)
12. [Optional extras: Hermes, 9Router, AI Pocket, PaperMC](#12-optional-extras-hermes-9router-ai-pocket-papermc)
13. [Device controls](#13-device-controls)
14. [Settings, updates and about](#14-settings-updates-and-about)
15. [Data and backups](#15-data-and-backups)
16. [Port reference](#16-port-reference)
17. [Common problems](#17-common-problems)

## 1. Getting started

### What you need

- Android 10 or newer, arm64 device.
- Root access through Magisk, KernelSU or APatch.
- Free storage for Debian and whatever you install inside it.

### First launch

1. Open AndroidVPS and allow superuser access when your root manager asks.
   - **APatch:** Android may not show a root prompt. Tap **Open APatch**, enable AndroidVPS under SuperUser, then return to the app.
   - If root is still missing, the Home card shows **Root access needed** with **Grant root access** or **Open APatch**.
2. Wait for AndroidVPS to scan for an existing Debian rootfs. Common paths such as `/data/local/debian` are detected automatically.
   - If your Debian install is found, choose **Use this** to adopt it in place, or **Download new** to install a fresh copy.
   - If nothing is found, tap **Install Debian**. The app downloads and unpacks Debian 12 arm64 and shows progress while it works.
3. When the server stack prompt appears, install it. The stack includes nginx, PHP, a Node.js demo, Supervisor and cron. Enable **Include MariaDB** only if you want MariaDB now.
4. Tap **Start server**. The Home status card changes to **Chroot detected** and shows the running service and process counts.

AndroidVPS asks for notification permission after root is ready. Allow it so the server, charge limiter and Telegram bot can show their ongoing notifications.

### If root was already granted

After a reboot, open the app once. If **Auto-start on boot** is enabled, the server starts from `/data/adb/service.d/vps_autostart.sh`; otherwise return to Home and tap **Start server**.

## 2. Home screen

The Home tab is the main status page. It has four areas.

| Area | What it shows |
| --- | --- |
| Status card | Root state, Debian version, rootfs path, LAN IP, root manager, and running service/process counts. |
| Server button | **Start server** or **Stop server**. |
| Metrics | CPU usage, RAM usage, disk usage and current network rate. |
| Services preview | The services you use most, with their status and port. Tap one to open its details. |

### Start and stop the server

- **Start server** launches the chroot supervisor with every service marked auto-start. Services without auto-start can still be started individually from Services.
- **Stop server** stops the supervisor, its services and the mount namespace. Debian files remain on disk. The next start brings the server back.

### Shortcuts

The shortcut row holds tiles for screens and services.

- Tap **Add** to open the shortcut picker. Available tiles include Tailscale, Tunnel, PaperMC, Terminal, Settings, Samba, FileHome, Bot and individual services.
- Tap a tile to open it.
- To remove a tile, long-press any shortcut, tap the **×** on the tile you want to remove, then tap **Done**.

### Theme

The moon/sun button at the top right switches between dark and light themes. The full option is in **Settings → Appearance → Theme**.

## 3. Services

Open the **Services** tab to see the managed services and the live process list inside the chroot.

### Reading the service list

Each service card shows:

- The service name and a short description.
- A green dot and **Running**, or **Stopped** / **Not installed**.
- The port or socket it uses.
- A **LAN** pill when LAN access is enabled for that service.

The header shows how many services are running. Tap any card to open its detail sheet.

### Service detail sheet

The detail sheet shows status, port, PID, endpoint information and the latest log lines. The available actions depend on the service:

| Control | What it does |
| --- | --- |
| **Open :port** | Opens the local URL in a browser, for example `http://127.0.0.1:8088` for nginx. |
| **Publish** | Opens the publish flow to expose the service through a tunnel. |
| **Shell** | Switches to the **Terminal** tab. |
| **Logs** | Loads the last log lines. |
| **Copy log** | Copies the visible log text. |
| **Restart** | Restarts a running service. |
| **Stop** / **Start** | Stops a running service or starts a stopped one. |
| **Adopt** | Registers a service that was started outside the app as an app-managed service. |
| **Kill** | Terminates an unmanaged process. |

### Startup and monitoring switches

For managed services, the sheet contains these switches:

- **Start automatically on boot** writes the service to `/etc/vps/services.conf` inside Debian.
- **Restart if it crashes** enables the app's crash watchdog for that service.
- **Health check** enables the health monitor. For web services it checks the service port.
- **LAN access** binds the service to the phone's LAN interface instead of loopback only. When enabled, **Copy LAN URL** appears.

Most services bind to `127.0.0.1` by default. Security-sensitive services such as Tinyauth, Caddy, Funnel Proxy, MariaDB and PostgreSQL do not offer a LAN switch. The nginx gate still requires Tinyauth login when its LAN access is enabled.

### Processes in chroot

Below the service cards is the live process list read from `/proc` inside the active rootfs. Each row shows the process name, PID, whether it belongs to a managed service, and a detected port if any.

- Tap a managed process to open its service sheet.
- Tap an unmanaged process to inspect it. You can **Adopt** it or **Kill** it. Kill is immediate and may cause data loss if the process is writing files.

## 4. Projects

The **Projects** tab manages websites and background applications that run inside Debian. Each project gets its own folder, port, configuration and log.

### Before creating a project

Install the runtime the project needs first:

**Settings → Access → Runtimes & databases → Runtimes**

There are project modes for:

| Mode | Use it for |
| --- | --- |
| PHP | PHP website served through nginx/Caddy and PHP-FPM. |
| Static | HTML/CSS/JS site served by nginx/Caddy. |
| Node.js | Node application run as a supervised process, directly or with PM2. |
| Python | Python application run as a supervised process with a virtual environment. |
| Go | Go binary run as a supervised process. |
| Worker | A Supervisor program block for queue workers or long-running tasks. |

### Create a project

1. Open **Projects** and tap **New** (or **Create the first project**).
2. Enter a project name and slug. The folder name comes from the slug.
3. Choose the runtime, runtime version and mode.
4. Set the port, web root, start command, and optional setup commands or Git URL.
5. Choose where project files are stored:
   - **Internal app storage:** files live at `/root/projects/<slug>` inside Debian.
   - **Shared storage:** files live under `/sdcard/...` and are mounted at `/mnt/projects/<slug>`. This needs Android 11+ and **All files access** permission. Dependency folders such as `node_modules` and `.venv` remain in app storage and are bind-mounted because Android shared storage does not support symlinks.
6. Save. AndroidVPS writes the nginx/Caddy site or Supervisor/PM2 config and prepares the project.

### Daily use

From the project card you can start, stop and restart the project, open its logs, see disk usage, open its folder path and open a **project terminal** for that project. The generated web config points the selected port at the project's web root.

### Removing a project

Open the project menu and choose remove. The generated site or worker config is deleted and the process is stopped. Project files on disk are left alone unless the dialog says otherwise.

## 5. Runtimes and databases

Open **Settings → Access → Runtimes & databases**. The screen has four tabs: **Processes**, **Runtimes**, **Databases** and **Schedules**.

### Processes tab

Shows the running service list with quick actions for logs, stop/start and auto-start. Use it when you want the tabbed server view instead of the Services tab.

### Runtimes tab

Use this tab to install and manage runtimes inside Debian:

- **PHP:** install several versions, choose the default used by PHP-FPM.
- **Node.js:** install several versions, choose the default.
- **Go:** install a specific Go arm64 version.
- **Python 3:** installs `python3`, `python3-venv` and `python3-pip`.
- **Hermes AI:** see [Optional extras](#12-optional-extras-hermes-9router-ai-pocket-papermc).
- **9Router:** see [Optional extras](#12-optional-extras-hermes-9router-ai-pocket-papermc).
- **Caddy, MariaDB, PostgreSQL, OpenSSH and Supervisor:** install the server component when you need it.

Each install opens a live progress dialog with the install log. Installed versions show **Set default** and **Remove**; unused versions can be removed without touching your project files.

### Databases tab

The **Databases** tab manages **MariaDB**.

- Tap **Install MariaDB** if it is not installed, then open **Manage databases**.
- In the database manager you can create a database and user, generate a password, copy the connection URL, list databases, drop a database and refresh the list.
- MariaDB listens on `127.0.0.1:3306` only and is not exposed through the tunnel.

**PostgreSQL** is installed from the **Runtimes** tab and listens on `127.0.0.1:5432`. The built-in database manager is for MariaDB; for PostgreSQL, use its port and the `psql` client inside the chroot.

### Schedules tab

See the next chapter: [Scheduled jobs (cron)](#6-scheduled-jobs-cron).

## 6. Scheduled jobs (cron)

Open **Settings → Access → Runtimes & databases → Schedules**.

AndroidVPS reads Debian's cron files (`/etc/crontab`, `/etc/cron.d` and user crontabs) and keeps the list in the app synchronized with those files. System entries and app-created jobs appear together.

### Create a job

1. Tap **Add job**.
2. Give the job a name. The name is used for its log/file label, for example `nightly-cleanup`.
3. Enter a cron schedule and the command to run inside Debian.
4. Save the job. It is written to Debian's cron configuration with `root:root` ownership.

Cron has five time fields followed by the command:

```
minute hour day-of-month month day-of-week  command
```

For example, `0 3 * * * /root/backup.sh` runs every day at 03:00. Use absolute paths in commands; cron does not load your interactive shell environment.

### Manage jobs

- Use the switch to enable or disable a job. This edits the real Debian cron file, so the cron daemon sees the change.
- Tap **Log** to read the job's captured output.
- Tap **Delete** and confirm to remove the job and its log. Files the command created are kept.
- Tap **Sync** to rescan Debian's cron files and refresh the list.

Jobs run while the server is running, and the `cron` service must be installed and running. If a newly added job is missing, tap **Sync** and check that the job is enabled.

## 7. Terminal

The **Terminal** tab is a real PTY bash shell inside the Debian chroot.

- Tap the terminal area to focus it and show the keyboard.
- **Hide keyboard** closes the keyboard without closing the session.
- **Copy transcript** copies the visible terminal buffer.
- **Ctrl C**, **Ctrl D**, **Ctrl Z**, **Ctrl L**, **Tab** and **Esc** send those key sequences to the shell.
- **Restart shell** starts a new PTY session if the current one exits or becomes unresponsive.

The prompt is `root@localhost:~#` and runs as root inside Debian. Commands affect the same files and services the app manages.

## 8. SSH, MCP and tunnels

### SSH

1. Install **OpenSSH** from **Settings → Access → Runtimes & databases → Runtimes**.
2. Return to **Settings → Access** and turn on **SSH**.
3. Connect from a terminal using the phone's LAN IP and port **2222**.

The SSH switch stays off and shows `not installed · port 2222` until OpenSSH is installed.

### MCP server

The **MCP server** switch in **Settings → Access** starts a local Model Context Protocol server on port **8790**. It is bound to loopback and protected by a token. It exposes management tools for services, projects, files, schedules and server status, plus an optional root shell tool that is off by default.

Enable the root shell tool only if your MCP client is trusted. Do not expose port 8790 to untrusted networks.

### Cloudflare Tunnel

1. Open **Home → Tunnel** (or add the Tunnel shortcut) and select the **Cloudflare** tab.
2. In Cloudflare Zero Trust, create a tunnel and copy the connector token. Paste it into **Connector token** and tap **Save token**.
3. To edit hostnames from the app, create a Cloudflare API token with the required permissions, paste it into **Cloudflare API token** and save it.
4. Add each public route with its hostname and local port, then apply the routes.
5. Use **Refresh** to update status. **Disconnect** stops the connector. Route rows have **Test** and **Remove** actions.

The connector appears in Services as **Cloudflare Tunnel**.

### ngrok

1. Open **Home → Tunnel → ngrok**.
2. Paste your ngrok authtoken and tap **Save token**.
3. Tap **Install CLI** if ngrok is not installed yet.
4. Tap **Start ngrok** or **Stop ngrok**. The ngrok inspector listens on port **4040**.
5. Configured tunnels appear under **Tunnels** with their local port.

### Tailscale

Open the **Tailscale** shortcut from Home (add it from Home → Add if needed).

- **Status** shows whether Tailscale is connected and the Tailscale IP/MagicDNS name. Tap **Refresh** to update it.
- Enter an auth key and tap **Connect** to sign in, or tap **Disconnect** to stop Tailscale.

### Tailscale Funnel

Open **Home → Tunnel → Tailscale**. The Tailscale Funnel section has three cards.

**Public Main · Port 443** exposes one main app publicly:

- Copy the public URL and open it in a browser.
- Tap **Edit port** to change which local port Funnel forwards to. The default target is the AI Pocket port.
- Use the main button to turn Funnel on or off.

**Private Multi-App · Port 8443** exposes several apps through the internal Funnel Proxy on `127.0.0.1:8888`:

- Tap **+ Add** to add a local route (name, local port and path).
- Enable or disable each route with its switch, copy its URL, or remove it.
- Turn the multi-app listener on or off with the main button.

Physical Funnel ports and the internal proxy port are rejected as local targets.

## 9. Private Dashboard (One-Gate)

The **Private Dashboard (One-Gate)** card is in **Home → Tunnel → Tailscale → Tailscale Funnel**. It provides one login-protected page for apps running on the phone.

How it is put together:

- **Tinyauth** handles login on `127.0.0.1:3000`.
- **nginx** serves the dashboard on `127.0.0.1:8088`.
- Every app route goes through nginx `auth_request`, so a request without a valid Tinyauth session is rejected.
- Through Tailscale Funnel, the dashboard is reached at a secret path instead of a public root URL.
- Direct app ports do not go through this gate; only routes served by the nginx gate require Tinyauth.

### Configure the dashboard

1. Open the Private Dashboard card and make sure Tinyauth and nginx are running.
2. Tap **Secret path** to change the unguessable URL prefix. Use a long random value.
3. Tap **Credentials** to set the Tinyauth username and password. The password is stored as a bcrypt hash in Tinyauth; the dashboard config never stores the plain password.
4. Tap **+ Add App** to add an app card. Enter its name, local port and icon/description.
5. Turn on each app card you want to show, and turn on the dashboard listener/Funnel route.
6. Tap **Copy** to copy the dashboard URL and open it in a browser. Sign in with the Tinyauth credentials.

### Manage the dashboard

- Toggle an app card to show or hide it.
- Tap a card's menu to edit or remove it.
- Use the restart and stop controls on the card to reload the dashboard stack after changing settings.
- If you change the secret path, copy the new URL. Old links stop working.
- If you forget the Tinyauth password, use **Credentials** to set a new one; the hash is regenerated and Tinyauth restarts.

## 10. File sharing

### FileHome (FileBrowser Quantum)

Open **Settings → Access → FileHome** or pin the FileHome shortcut.

#### First setup

1. Make sure the FileHome service is installed. If not, tap **Install FileHome**; the app downloads the FileBrowser Quantum arm64 binary and starts it.
2. Under **Root directory**, choose the folder FileHome serves: root, `/sdcard`, Android `/mnt/android`, or `/data/local/tmp`.
3. Under **Login**, enter a username and password.
4. Tap **Save & Restart FileHome**.

#### Use it

- Tap **Open in browser** to open `http://127.0.0.1:8081` and sign in.
- **Activity Viewer** logs reads and writes and can forward activity lines to Telegram when the bot is configured.
- FileHome listens on loopback by default. To reach it from another device on the LAN, open it in **Services** and enable **LAN access**.

### Samba

Open **Settings → Access → Samba**.

#### Configure shares

1. Under **Shared paths**, enable the folders you want to share:
   - `root` → `/root` inside Debian.
   - `sdcard` → `/sdcard`, bind-mounted from Android shared storage.
   - `android` → `/mnt/android`, bind-mounted read-only from the Android filesystem root.
   - `tmp` → `/data/local/tmp` inside the chroot.
2. Under **Credentials**, enter the Samba username and password.
3. Tap **Save & Restart Samba**. The app writes `/etc/samba/smb.conf`, updates the Samba account, mounts the selected paths and restarts `smbd`.

#### Connect from another device

Use the phone's LAN IP and port **445**, for example:

```
smb://192.168.1.102
```

Sign in with the username and password you saved. Samba is bound to all interfaces so it can be reached on the LAN. If you only need local access, leave Samba stopped.

> The `root` share exposes the chroot's `/root` home directory. Use a strong password and only enable the shares you need.

If **Save & Restart Samba** says the password is required, enter it again. The password is stored encrypted per app install, so it can be empty after a reinstall or data restore.

## 11. Telegram bot

Open **Settings → Access → Bot** or pin the Bot shortcut. The bot runs as a foreground service using Telegram long polling and only accepts the configured admin chat ID.

### Setup

1. In Telegram, create a bot with **BotFather** and copy its token.
2. Find your numeric Telegram chat ID, for example by messaging a user-info bot.
3. In AndroidVPS, enter the **Bot token** and **Admin chat ID**.
4. Turn on **Enable bot** and tap **Save & Restart Service**.
5. Optionally tap **Test Bot & Hermes** to send a test message and verify the configuration.

### Settings

| Setting | Purpose |
| --- | --- |
| **Enable bot** | Starts or stops the foreground bot service. |
| **Notify server lifecycle** | Sends start/stop messages to the admin chat. |
| **Alert storage access** | Forwards FileHome activity lines to Telegram. |
| **Allow system commands** | Enables `/sh`, `/apt` and `/restart`. These run as root inside Debian; leave off unless needed. |
| **Hermes bridge** | Forwards free text to the Hermes CLI. Configure the AI model, API key and chroot workdir. |

### Commands

| Command | What it does |
| --- | --- |
| `/start`, `/help` | Show help. |
| `/status` | Show server status. |
| `/ip` | Show network information. |
| `/services` | List services and status. |
| `/restart <service>` | Restart a service (requires system commands). |
| `/sh <command>` | Run a shell command in Debian (requires system commands). |
| `/apt <commands>` | Run apt commands (requires system commands). |
| `/storage` | Show storage/activity summary. |
| `/upload <path>` | Start an upload flow. |

## 12. Optional extras: Hermes, 9Router, AI Pocket, PaperMC

### Hermes AI

Install **Hermes AI** from **Settings → Access → Runtimes & databases → Runtimes**. It installs Python, a virtual environment and Hermes in `/opt/hermes`, then runs as a supervised service on port **8642**.

Use it directly on the gateway port, or turn on **Hermes bridge** in the Telegram bot screen so free text messages are sent to the Hermes CLI.

### 9Router

Install **9Router** from the Runtimes tab. The installer prepares Node.js/npm if needed, installs the `9router` package, keeps data in `/opt/9router/data` and runs on port **20128**. The Services and Processes screens show its status and endpoint.

### AI Pocket

AndroidVPS detects an existing AI Pocket installation at `/root/ai-pocket` and can manage it as a service on port **8080**. It does not install AI Pocket for you. The default Public Main Funnel target points to this port.

### PaperMC

Add the **PaperMC** shortcut from **Home → Add** if it is not already pinned.

1. Open the shortcut. If PaperMC is not installed, choose the version with **Change version** and install it. Java (Temurin JRE) is selected automatically for the selected Minecraft version.
2. Configure **General**: MOTD, gamemode, difficulty, max players, online mode, PvP and port (`25565`).
3. **Entities** explains where to edit entity settings (`paper-world-defaults.yml`).
4. **System** sets RAM allocation and GC profile.
5. **Plugins** explains where to place plugin `.jar` files (`/opt/papermc/plugins`); restart PaperMC after adding plugins.
6. Start PaperMC from its service card or the PaperMC screen. It runs on port `25565`.

## 13. Device controls

### Auto-start on boot

**Settings → Server → Auto-start on boot** writes `/data/adb/service.d/vps_autostart.sh` with the active rootfs path. After a reboot the script waits for file-based encryption, then starts the chroot supervisor if it is not already running. Turning the switch off deletes the script.

This requires a root manager that runs `service.d` scripts: Magisk, KernelSU or APatch.

### Battery optimization

**Settings → Server → Battery optimization → Fix** opens Android's battery optimization screen. Exempt AndroidVPS from optimization so the server, charge limiter and bot can keep running with the screen off.

### Charge limiter

**Settings → Power** contains the charge controls.

- **Charge limiter** starts or stops the background monitor. It runs as a foreground service with a low-priority ongoing notification.
- **Stop charging at** shows the current threshold and battery percentage. Tap **Edit** and choose 60%, 70%, 80%, 90% or 100%. Choosing a threshold sets the resume level 5% lower (minimum 30%) and enables the limiter.
- **Bypass charging** supplies USB power without charging the battery where the device/kernel supports charge control.

The limiter checks the battery level periodically while enabled. If the switch does not stay on, check root access and notification permission.

### Android phantom killer

The **Android phantom killer** section controls Android's phantom-process monitor, which can kill long-running background processes on some Android versions.

- The status pill shows **Monitor ON** (warning) or **Disabled**.
- **Disable now** writes `settings put global settings_enable_monitor_phantom_procs false` through root.
- **Enable** restores the stock monitor setting.
- **Manual steps** shows how to change it manually.
- **Copy** copies the shell command.
- The status is read from Android's global setting, so it updates if changed elsewhere.

### Theme

**Settings → Appearance → Theme** offers **Auto**, **Light** and **Dark**. Auto follows the system theme.

## 14. Settings, updates and about

### Settings map

| Section | Contains |
| --- | --- |
| Appearance | Theme. |
| Server | Auto-start on boot, battery optimization, root access status. |
| Access | SSH, MCP server, web server, Runtimes & databases, Bot, Samba, FileHome. |
| Power | Charge limiter, stop threshold, bypass charging. |
| About | Updates, version, license and source links. |

### Root access

**Settings → Server → Root access** shows whether root is granted and the active root manager. If root is missing, use **Grant** (or **Open APatch** on APatch) and return to the app.

### Updates

**Settings → About → Updates → Check** checks recent GitHub releases and reports whether a newer version is available.

The About card shows the installed version. Tap its info button for the About sheet: version, GPL-3.0 license, developer **rafiikysn**, and a **GitHub** button that opens the project source.

## 15. Data and backups

### Where data lives

- App settings: app-private SharedPreferences.
- Secrets (bot tokens, tunnel tokens, sharing passwords): Android Keystore-backed encrypted preferences.
- Active rootfs path: `filesDir/rootfs_config.json`.
- Debian rootfs: the configured directory, usually `/data/local/debian`.
- Service definitions: `/etc/vps/services.conf` inside Debian.
- Cron files: `/etc/crontab`, `/etc/cron.d` and user crontabs inside Debian.
- Project files: `/root/projects` inside Debian, or shared storage for shared-storage projects.
- Runtime data: `/opt` inside Debian.

If encrypted preferences cannot be read (for example after a restore on another installation), the app falls back safely to empty secrets instead of crashing. You will need to re-enter tokens and passwords.

### Backups

Version 2.0.0 has no built-in full backup/restore and no project manifest export. To back up your server:

1. Stop the server from Home.
2. Copy the Debian rootfs directory with root/ADB tools.
3. If you need app settings or secrets, back up the app's data as well.

Uninstalling the app or clearing its data does **not** delete the Debian rootfs directory. Delete that directory manually if you want to remove Debian completely.

## 16. Port reference

| Service | Default address/port |
| --- | --- |
| nginx / Caddy | `127.0.0.1:8088` (nginx LAN toggle available) |
| Tinyauth | `127.0.0.1:3000` |
| Funnel Proxy | `127.0.0.1:8888` |
| Tailscale Funnel Public Main | public 443 |
| Tailscale Funnel Private Multi-App | public 8443 |
| FileHome | `127.0.0.1:8081` (LAN toggle available) |
| AI Pocket | `127.0.0.1:8080` (LAN toggle available) |
| Node.js demo | `127.0.0.1:3000` on fresh installs, or the cached port (often 3010 on older trees) |
| Samba | 445 (LAN) |
| SSH | 2222 |
| MariaDB | `127.0.0.1:3306` |
| PostgreSQL | `127.0.0.1:5432` |
| Hermes AI gateway | 8642 |
| 9Router | 20128 |
| MCP server | `127.0.0.1:8790` |
| PaperMC | 25565 |
| ngrok inspector | 4040 |

## 17. Common problems

| Problem | What to check |
| --- | --- |
| No root prompt | Open your root manager. On APatch, enable AndroidVPS under SuperUser manually and return. |
| Services stop when the screen is off | Exempt AndroidVPS from battery optimization in Settings → Server. |
| Nothing starts after reboot | Enable **Auto-start on boot**, and check `<rootfs>/etc/vps/boot.log`. |
| Port already in use | Open Services, stop the other program on that port, or choose a different port. |
| Cron job does not run | Open Settings → Access → Runtimes & databases → Schedules, tap **Sync**, confirm the job is enabled, and check that `cron` is installed and running. |
| Samba save says password is required | Enter the Samba password again and save. |
| Charge limiter switch turns off | Check root access and allow notification permission. |
| Tunnel or publish fails | Check the provider token/CLI is installed and the local service is running on the expected port. |
| FileHome page does not open | Confirm FileHome is Running on `127.0.0.1:8081`. Enable LAN access if opening from another device. |
| Node.js demo port looks wrong | The app remembers the last detected demo port. If an older tree uses 3010, stop/start keeps 3010 instead of resetting to 3000. |
