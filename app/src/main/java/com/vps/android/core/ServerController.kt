package com.vps.android.core

import android.content.Context
import com.vps.android.service.TelegramBotService
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.vps.android.service.ServerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SvcStatus { STOPPED, STARTING, RUNNING, ERROR }

data class ServiceUi(
    val id: String,
    val label: String,
    val detail: String,
    val port: Int?,
    val status: SvcStatus = SvcStatus.STOPPED,
    val message: String? = null,
    val logs: List<String> = emptyList(),
    val autoStart: Boolean = false,
    val endpoint: String? = null,
    /** pid of the real process, from a pid file or /proc. */
    val pid: Int? = null,
    /** "managed" = defined in /etc/vps, "detected" = running but started outside the app. */
    val origin: String = "managed",
    val watchdog: Boolean = false,
    val health: Boolean = false,
    val healthOk: Boolean? = null,
    val published: List<String> = emptyList(),
    /** True when the service is bound to 0.0.0.0 (reachable from the LAN). */
    val lanAccess: Boolean = false,
    /** True when this service has a per-service LAN toggle (loopback-capable app). */
    val lanToggleable: Boolean = false,
)

data class ProcessUi(
    val pid: Int,
    val cmd: String,
    val port: Int? = null,
    val serviceId: String? = null,
) {
    val name: String get() = cmd.substringBefore(' ').substringAfterLast('/')
}

/**
 * One visible installer run (stack, Tailscale, ngrok, PaperMC, FileHome, Samba).
 * Every long operation publishes progress here so a screen never hides what the app is doing.
 */
data class InstallJob(
    val tag: String,
    val label: String,
    val running: Boolean = false,
    val log: List<String> = emptyList(),
    val error: String? = null,
    val finishedAt: Long? = null,
)

data class ServerState(
    val phase: Rootfs.Phase = Rootfs.Phase.Absent,
    val stackInstalled: Boolean = false,
    val installing: Boolean = false,
    /** Bumped whenever a publish/unpublish succeeds so Tunnel/Service screens refetch immediately. */
    val publishRev: Int = 0,
    /** Live/Last install jobs keyed by tag: stack, tailscale, ngrok, paper, filehome, samba. */
    val installs: Map<String, InstallJob> = emptyMap(),
    val running: Boolean = false,
    val services: List<ServiceUi> = emptyList(),
    val processes: List<ProcessUi> = emptyList(),
    val activity: List<String> = emptyList(),
    val tokenSet: Boolean = false,
    val localIp: String? = null,
    val webServer: String = "nginx",
    val sshEnabled: Boolean = false,
    val sshInstalled: Boolean = false,
    val sshPort: Int = 2222,
    val sshPasswordAuth: Boolean = false,
    val mcpEnabled: Boolean = false,
    val mcpPort: Int = 8790,
    val mcpAllowLan: Boolean = false,
    val mcpAllowShell: Boolean = false,
    val mcpRunning: Boolean = false,
    val mcpEndpoint: String? = null,
    val mcpError: String? = null,
    val error: String? = null,
    // Root / chroot state
    val rootGranted: Boolean = false,
    val rootManager: String = "",
    val rootfsPath: String = RootfsStore.DEFAULT,
    val rootfsReady: Boolean = false,
    val osName: String = "",
    val chrootPid: Int? = null,
    val rebootAutostart: Boolean = false,
    val candidates: List<String> = emptyList(),
    val adoptPath: String? = null,
)

/** One supervised program. Rendered into `/etc/vps/services.d/<id>.sh`. */
private data class ServiceDef(
    val id: String,
    val label: String,
    val detail: String,
    val port: Int?,
    val argv: List<String>,
    val env: Map<String, String> = emptyMap(),
    val workdir: String = "/root",
    val autoStart: Boolean = false,
    val endpoint: String? = null,
)

class ServerController(private val ctx: Context) {

    val paths = Paths(ctx).also { it.ensure() }
    val chroot = Chroot(paths)
    val fs = GuestFs(paths)
    val rootfs = Rootfs(ctx, paths)
    val lock = ServiceLock(paths)
    val vps = VpsFiles(paths, chroot)
    val prober = Prober(paths)
    val terminal = TerminalSession(chroot, paths)
    val settings = Settings(ctx)
    val funnelProxy = FunnelProxyManager(ctx, paths, chroot)
    val privateDashboard = PrivateDashboardManager(ctx, paths, chroot, settings)

    private val secrets by lazy { SecurePrefs.open(ctx, "avps_secrets") }

    val runtimes = RuntimeManager(ctx, paths, chroot, rootfs, fs)
    val projects = ProjectManager(ctx, paths, chroot, runtimes, rootfs)
    val schedules = ScheduleManager(paths, chroot, rootfs)
    val databases = DatabaseManager(ctx, paths, chroot)
    val tunnels = TunnelManager(ctx, paths, secrets)
    val health = HealthMonitor(projects)
    val metrics = MetricsSampler(paths) { serverRootPids() }
    val mcp = McpServer(this)
    val sharing = SharingManager(ctx, paths)
    val bot by lazy { BotEngine(ctx, paths, settings, secrets) }
    val chargeControl = ChargeControl(ctx)
    val chargeLimiter = ChargeLimiter(ctx, chargeControl, settings)
    val tailscale = TailscaleManager(chroot)
    val ngrok = NgrokManager(chroot)
    val paper = PaperManager(chroot)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val projectTerminals = mutableMapOf<String, TerminalSession>()
    private var stackJob: Job? = null
    private var rootfsJob: Job? = null
    private var probeJob: Job? = null
    private var lastRootRetry = 0L
    private val starting = java.util.concurrent.atomic.AtomicBoolean(false)
    private val watchdogFails = mutableMapOf<String, Int>()
    private val healthMisses = mutableMapOf<String, Int>()
    private var lastHealthTick = 0L

    // Only services with a known bind switch are toggleable. Auth/proxy plumbing and
    // databases stay pinned to 127.0.0.1; nginx is toggleable but still enforces Tinyauth.
    private val lanToggleableIds = setOf("aipocket", "filehome", "node", "nginx")
    private val lanLockedIds = setOf(
        "caddy", "tinyauth", FunnelProxyManager.SERVICE_ID, "mariadb", "postgres",
    )

    private fun lanToggleable(id: String): Boolean =
        id in lanToggleableIds && id !in lanLockedIds

    private fun lanAccessFor(id: String, port: Int?): Boolean =
        if (lanToggleable(id)) settings.serviceLanAccess(id)
        else port != null && port in lastProbe.lanPorts

    /**
     * The demo server may bind 3000 (fresh installs) or 3010 (older trees). Remember the
     * last observed port so stopping the service does not make the UI and start command
     * jump back to a different port.
     */
    private fun demoNodePort(probe: Probe): Int {
        val pid = probe.procs.firstOrNull { it.cmd.contains("/root/app/server.js") }?.pid
        if (pid != null) {
            probe.portOwners.entries.firstOrNull { it.value == pid }?.key?.let { port ->
                if (settings.getInt("node.port", 0) != port) settings.putInt("node.port", port)
                return port
            }
        }
        val cached = settings.getInt("node.port", 0)
        return if (cached in 1..65535) cached else 3000
    }

    @Volatile
    var lastProbe: Probe = Probe()

    private val _state = MutableStateFlow(
        ServerState(
            tokenSet = token().isNotBlank(),
            localIp = localIp(),
            webServer = settings.webServer,
            sshEnabled = settings.sshEnabled,
            sshInstalled = lastProbe.hasSsh,
            sshPort = settings.sshPort,
            sshPasswordAuth = settings.sshPasswordAuth,
            mcpEnabled = settings.mcpEnabled,
            mcpPort = settings.mcpPort,
            mcpAllowLan = settings.mcpAllowLan,
            mcpAllowShell = settings.mcpAllowShell,
            rootfsPath = paths.rootfsPath,
            activity = listOf("Starting up. Checking root access…"),
        ),
    )
    val state: StateFlow<ServerState> = _state.asStateFlow()

    init {
        runtimes.onDefaultChanged = { kind ->
            if (kind == RuntimeKind.PHP) prepareRuntime()
        }
        runtimes.onChanged = {
            scope.launch {
                refreshState()
                databases.refresh()
            }
        }
        runtimes.onServiceInstalled = { kind ->
            if (kind == RuntimeKind.HERMES || kind == RuntimeKind.NINEROUTER) {
                vps.setEnabled(kind.key, true)
                scope.launch { refreshState() }
            }
        }
        projects.onChanged = { change, id -> handleProjectChange(change, id) }
        projects.onStopService = { id -> stopService(id) }
        chroot.extraBinds = { projects.dependencyBinds() }
        schedules.onChanged = {
            reconcile()
            if (_state.value.running) startService("cron")
        }
        tunnels.onApplied = { if (_state.value.running) startService("tunnel") }
        tunnels.onConnectorToken = { token -> setToken(token) }
        metrics.start(scope)
        health.start(scope) { _state.value.running }
        if (settings.chargeLimitEnabled) {
            com.vps.android.service.ChargeLimitService.start(ctx)
        }
        // Root is requested from MainActivity.onResume instead of Application.onCreate so the
        // root manager prompt has a foreground activity to attach to.
        startProbeLoop()
    }

    // ---- boot sequence ------------------------------------------------------------------

    /** Root check, rootfs adoption, then the first status scan. */
    private suspend fun bootstrap() {
        val granted = Root.requestRoot()
        _state.update { it.copy(rootGranted = granted, rootManager = Root.manager().orEmpty()) }
        if (!granted) {
            logActivity("Root is required. Grant it in your root manager (Magisk / KernelSU / APatch), then grant access from Home.")
            _state.update { it.copy(phase = Rootfs.Phase.Absent) }
            return
        }
        adoptConfiguredRootfs()
        if (rootfs.installed) vps.installScripts()
        refreshInstallHistory()
        refreshState()
    }

    /**
     * Called from Activity.onResume. The user may have just granted root in the manager app, so
     * look again without making them restart AndroidVPS.
     */
    fun onAppResume() {
        if (Root.hasShell()) {
            if (!_state.value.rootGranted) {
                _state.update { it.copy(rootGranted = true, rootManager = Root.manager().orEmpty()) }
                scope.launch {
                    adoptConfiguredRootfs()
                    if (rootfs.installed) vps.installScripts()
                    refreshInstallHistory()
                    refreshState()
                }
            }
            return
        }
        scope.launch {
            val granted = Root.requestRoot()
            if (granted) {
                _state.update { it.copy(rootGranted = true, rootManager = Root.manager().orEmpty()) }
                adoptConfiguredRootfs()
                if (rootfs.installed) vps.installScripts()
                refreshInstallHistory()
                refreshState()
            } else {
                _state.update { it.copy(rootGranted = false, rootManager = "") }
            }
        }
    }

    /**
     * Chooses the tree to run.
     *
     * Priority 1 is the remembered path; then /data/local/debian, adopted silently because
     * that is where Termux users already keep Debian. Other finds are offered in a dialog.
     */
    suspend fun adoptConfiguredRootfs() {
        val stored = paths.store.stored()
        if (stored != null && paths.store.isRootfs(stored)) {
            adopt(stored, announce = false)
            return
        }
        if (paths.store.isRootfs(RootfsStore.DEFAULT)) {
            adopt(RootfsStore.DEFAULT, announce = true)
            return
        }
        val found = withContext(Dispatchers.IO) {
            val scanned = paths.store.scanFast().toMutableList()
            if (paths.legacyRootfs.isDirectory) scanned += paths.legacyRootfs.path
            scanned.distinct()
        }
        if (found.isEmpty()) {
            _state.update {
                it.copy(phase = Rootfs.Phase.Absent, rootfsReady = false, candidates = emptyList())
            }
            logActivity("No Linux tree found. Download Debian 12 arm64 to ${RootfsStore.DEFAULT}.")
            return
        }
        _state.update {
            it.copy(
                candidates = found,
                adoptPath = found.first(),
                phase = Rootfs.Phase.Absent,
                rootfsReady = false,
            )
        }
        logActivity("Found ${found.size} existing rootfs. Pick one to adopt.")
    }

    /** Adopts an existing tree: no download, no reinstall, all files stay where they are. */
    fun adopt(path: String) = adopt(path, announce = true)

    private fun adopt(path: String, announce: Boolean) {
        val clean = path.trimEnd('/')
        paths.store.save(clean)
        rootfs.refreshInstalled()
        vps.ensureLayout()
        vps.installScripts()
        _state.update {
            it.copy(
                rootfsPath = clean,
                rootfsReady = true,
                phase = Rootfs.Phase.Ready,
                candidates = emptyList(),
                adoptPath = null,
                stackInstalled = fs.exists("root/.avps-stack"),
            )
        }
        if (announce) logActivity("Using existing Debian at $clean")
        scope.launch {
            // Probe first: service definitions are written from the fresh probe, so a tree
            // that already has Hermes/9Router gets their entries on the very first pass.
            refreshState()
            projects.ensureConfigs()
            schedules.writeCronFiles()
            withContext(Dispatchers.IO) { schedules.refresh() }
        }
    }

    /** Re-scans for Linux trees on demand (after copying one in by hand, for example). */
    fun rescanRootfs() {
        scope.launch {
            adoptConfiguredRootfs()
            refreshState()
        }
    }

    fun dismissAdoption() {
        _state.update { it.copy(candidates = emptyList(), adoptPath = null) }
    }

    /** Menu action: ask the root manager again after the user granted/denied it. */
    fun requestRootAccess() {
        _state.update { it.copy(activity = it.activity + "Requesting root access…") }
        scope.launch { bootstrap() }
    }

    /** True when the installed manager (APatch) only grants root from its own SuperUser tab. */
    fun isApatchManager(): Boolean = Root.isApatch(ctx)

    /** Bring the root manager to the foreground so the user can grant access. */
    fun openRootManager(): Boolean = Root.openManager(ctx)

    /** Fresh download into the configured path when nothing usable exists. */
    fun installRootfs() {
        if (rootfsJob?.isActive == true || _state.value.installing) return
        rootfsJob = scope.launch {
            val granted = Root.requestRoot()
            if (!granted) {
                _state.update { it.copy(error = "Root is required to install Debian into /data/local.") }
                return@launch
            }
            val target = paths.store.stored() ?: RootfsStore.DEFAULT
            _state.update {
                it.copy(installing = true, error = null, phase = Rootfs.Phase.Downloading(0, -1))
            }
            logActivity("Installing Debian 12 arm64 in $target…")
            try {
                rootfs.install(target) { phase -> _state.update { it.copy(phase = phase) } }
                _state.update { it.copy(installing = false, phase = Rootfs.Phase.Ready) }
                adopt(target, announce = false)
                logActivity("Debian installed in $target")
                runtimes.refresh(lastProbe)
                projects.ensureConfigs()
                reconcile()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        installing = false,
                        phase = Rootfs.Phase.Failed(e.message ?: "Install failed"),
                        error = e.message,
                    )
                }
                logActivity("Install failed: ${e.message}")
            }
        }
    }

    /** Installs nginx + PHP-FPM + Node demo + optional MariaDB inside the adopted tree. */
    fun installStack(withMariaDb: Boolean) {
        if (_state.value.installs["stack"]?.running == true || !rootfs.installed) return
        stackJob = scope.launch {
            setJob("stack", "Server stack") { InstallJob("stack", "Server stack", running = true) }
            logActivity("Installing server stack…")
            val script = chroot.installScript("scripts/install-stack.sh", "/etc/vps/install-stack.sh")
            if (!script) {
                failJob("stack", "Server stack", "Could not stage the stack installer.")
                return@launch
            }
            // MariaDB goes through runtime.sh so the admin role + /root/.avps/mariadb.cnf are
            // created the same way as a standalone install; the stack script alone skipped it.
            if (withMariaDb && !chroot.installScript("scripts/runtime.sh", "/etc/vps/runtime.sh")) {
                failJob("stack", "Server stack", "Could not stage the runtime installer.")
                return@launch
            }
            val work = paths.workDir("stack")
            val logFile = File(work, "stack.log").path
            val doneFile = File(work, "stack.rc").path
            val env = "AVPS_MARIADB=0 "
            val command = if (withMariaDb) {
                "${env}bash /etc/vps/install-stack.sh && " +
                    "DEBIAN_FRONTEND=noninteractive bash /etc/vps/runtime.sh mariadb install ''"
            } else {
                "${env}bash /etc/vps/install-stack.sh"
            }
            val pid = chroot.spawn(command, logFile, doneFile)
            val code = streamInstallJob("stack", "Server stack", logFile, doneFile, pid)
            if (code == 0) {
                fs.writeText("root/.avps-stack", "1\n")
                prepareRuntime()
                appendJobLog("stack", "Server stack", listOf("Stack ready."))
                _state.update { it.copy(stackInstalled = true) }
                finishJob("stack", "Server stack", 0, "Stack installed")
                refreshState()
                projects.ensureConfigs()
                reconcile()
                // Bring the new stack up right away when the server is already running, so
                // the landing page at :8088 works without another tap.
                if (_state.value.running) {
                    val ids = buildList {
                        addAll(listOf("nginx", "php", "node", "cron"))
                        if (withMariaDb) add("mariadb")
                    }
                    for (id in ids) {
                        val svc = _state.value.services.firstOrNull { it.id == id } ?: continue
                        if (svc.status != SvcStatus.RUNNING) startServiceNow(id)
                    }
                    refreshState()
                }
            } else {
                finishJob("stack", "Server stack", code)
            }
        }
    }

    // ---- supervisor ---------------------------------------------------------------------

    /**
     * Starts the chroot supervisor.
     *
     * One `unshare -m` process mounts the tree, writes `chroot.pid` and execs
     * `/etc/vps/start-all.sh`, which starts every service marked `=1` in services.conf and
     * then keeps the namespace alive. The app never starts daemons itself: if it is killed,
     * the server keeps running exactly as it would after a reboot.
     */
    fun startAll() {
        scope.launch {
            if (!ensureReady()) return@launch
            if (!starting.compareAndSet(false, true)) return@launch
            try {
                val live = withContext(Dispatchers.IO) { prober.probe() }
                if (live.procs.isNotEmpty() || live.chrootPid != null) {
                    lastProbe = live
                    _state.update { it.copy(running = true, error = null) }
                    ServerService.start(ctx)
                    logActivity("Chroot already running (${live.procs.size} processes)")
                    refreshState()
                    return@launch
                }
                if (lock.runningPid() != null) {
                    _state.update { it.copy(running = true) }
                    logActivity("Server already running (pid ${lock.readPid()})")
                    refreshState()
                    return@launch
                }
                rootfs.refresh()
                vps.installScripts()
                run {
                    val mounts = enabledShares().toMutableList()
                    val fhRoot = settings.getString("filehome_root", "/root")
                    SharingManager.presets().firstOrNull { it.path == fhRoot }?.let {
                        if (mounts.none { m -> m.key == it.key }) mounts += it
                    }
                    withContext(Dispatchers.IO) {
                        sharing.ensureBinds(mounts).onFailure {
                            logActivity("Bind mount failed: ${it.message}")
                        }
                    }
                }
                withContext(Dispatchers.IO) { schedules.refresh() }
                ensureServiceDefs()
                prepareRuntime()
                projects.ensureConfigs()
                schedules.writeCronFiles()
                _state.update { it.copy(running = true, localIp = localIp(), error = null) }
                ServerService.start(ctx)
                val pid = launchSupervisor()
                if (pid <= 0) {
                    _state.update { it.copy(running = false, error = "Could not start the chroot supervisor") }
                    logActivity("Supervisor failed to start. Check the boot log in the tree.")
                    ServerService.stop(ctx)
                    return@launch
                }
                logActivity("Chroot supervisor started (pid $pid)")
                delay(1_200)
                refreshState()
            } finally {
                starting.set(false)
            }
        }
    }

    fun stopAll() {
        scope.launch {
            if (Root.hasShell()) {
                val ids = (_state.value.services.filter { it.origin == "managed" && it.id != "bot" }.map { it.id } +
                    buildDefs(lastProbe).map { it.id }).distinct()
                for (id in ids) {
                    runCatching {
                        chroot.run(listOf("/bin/bash", "/etc/vps/ctl.sh", "stop", id)) { }
                    }
                }
                val live = withContext(Dispatchers.IO) { prober.probe() }
                live.procs.forEach { proc ->
                    if (proc.pid > 1) runCatching { Root.killTree(proc.pid) }
                }
                Root.exec("rm -f ${pathsRoot}/etc/vps/run/*.pid ${pathsRoot}/etc/vps/chroot.pid 2>/dev/null")
                delay(300)
            }
            val pid = lock.readPid()
            lock.stop()
            terminal.close()
            closeProjectTerminals()
            health.clear()
            _state.update {
                it.copy(
                    running = false,
                    chrootPid = null,
                    processes = emptyList(),
                    services = it.services.map { service -> service.copy(status = SvcStatus.STOPPED, pid = null) },
                )
            }
            ServerService.stop(ctx)
            logActivity(if (pid != null) "Server stopped (killed pid $pid)" else "Server stopped")
            refreshState()
        }
    }

    private suspend fun stopServiceNow(id: String) {
        if (!Root.hasShell()) return
        chroot.run(listOf("/bin/bash", "/etc/vps/ctl.sh", "stop", id)) { line ->
            if (line.isNotBlank()) logActivity("$id: ${line.take(140)}")
        }
        val probe = withContext(Dispatchers.IO) { prober.probe() }
        val pids = mutableSetOf<Int>()
        probe.servicePids[id]?.let { pids += it }
        probe.pidOf(id)?.let { pids += it }
        probe.procs.filter { id in ProcMatch.idsFor(it.cmd) }.forEach { pids += it.pid }
        pids.filter { it > 1 }.forEach { runCatching { Root.killTree(it) } }
        Root.exec("rm -f ${Root.q(pathsRoot + "/etc/vps/run/$id.pid")}")
        delay(250)
    }

    private suspend fun startServiceNow(id: String): Boolean {
        if (!ensureReady()) return false
        val before = withContext(Dispatchers.IO) { prober.probe() }
        if (before.isRunning(id)) {
            before.pidOf(id)?.let {
                if (it > 1) Root.writeText("$pathsRoot/etc/vps/run/$id.pid", "$it\n")
            }
            logActivity("$id already running")
            return true
        }
        if (lock.runningPid() == null) {
            startAll()
            delay(2_000)
        }
        if (id == "filehome") {
            withContext(Dispatchers.IO) {
                sharing.ensureFileHomeListen(settings.serviceLanAccess("filehome"))
            }
        }
        val result = chroot.run(listOf("/bin/bash", "/etc/vps/ctl.sh", "start", id)) { line ->
            if (line.isNotBlank()) logActivity("$id: ${line.take(140)}")
        }
        if (result != 0) {
            logActivity("$id did not start (exit $result)")
            return false
        }
        delay(600)
        val after = withContext(Dispatchers.IO) { prober.probe() }
        after.pidOf(id)?.let {
            if (it > 1) Root.writeText("$pathsRoot/etc/vps/run/$id.pid", "$it\n")
        }
        return after.isRunning(id)
    }

    fun startService(id: String) {
        if (id == "bot") {
            val external = externalBotRunning()
            if (external && !TelegramBotService.running.value) {
                logActivity("Bot is already running via the Hermes gateway — no second poller started")
                scope.launch { refreshState() }
                return
            }
            if (settings.getInt("bot_enabled", 1) != 1) {
                logActivity("Bot is disabled")
                return
            }
            if (bot.token.isBlank() || bot.adminChatId.isBlank()) {
                if (lastProbe.hermesVersion != null || "hermes" in lastProbe.definitions) {
                    logActivity("Bot: no in-app credentials — starting the Hermes gateway")
                    scope.launch {
                        startServiceNow("hermes")
                        delay(1_500)
                        refreshState()
                    }
                } else {
                    logActivity("Bot token or admin chat ID is missing")
                }
                return
            }
            TelegramBotService.start(ctx)
            scope.launch { delay(1_200); refreshState() }
            return
        }
        scope.launch {
            startServiceNow(id)
            refreshState()
        }
    }

    fun stopService(id: String) {
        if (id == "bot") {
            TelegramBotService.stop(ctx)
            val external = externalBotRunning()
            scope.launch {
                if (external) {
                    stopServiceNow("hermes")
                    logActivity("Bot stopped via Hermes gateway")
                }
                delay(600)
                refreshState()
            }
            return
        }
        scope.launch {
            stopServiceNow(id)
            refreshState()
        }
    }

    fun restartService(id: String) {
        if (id == "bot") {
            val external = externalBotRunning()
            scope.launch {
                if (external) {
                    TelegramBotService.stop(ctx)
                    stopServiceNow("hermes")
                    delay(800)
                    startServiceNow("hermes")
                    logActivity("Bot restarted via Hermes gateway")
                } else {
                    TelegramBotService.stop(ctx)
                    delay(800)
                    TelegramBotService.start(ctx)
                }
                delay(1_200)
                refreshState()
            }
            return
        }
        scope.launch {
            stopServiceNow(id)
            val ok = startServiceNow(id)
            logActivity(if (ok) "$id restarted" else "$id restart failed")
            refreshState()
        }
    }

    fun killPid(pid: Int) {
        scope.launch {
            if (pid > 1) {
                Root.killTree(pid)
                logActivity("Killed process $pid")
            }
            delay(250)
            refreshState()
        }
    }

    suspend fun readLog(id: String, lines: Int = 40): String = withContext(Dispatchers.IO) {
        if (!Root.hasShell()) return@withContext ""
        val path = Root.q("$pathsRoot/var/log/avps/$id.log")
        Root.exec("tail -n $lines $path 2>/dev/null").lines.joinToString("\n").trim()
    }

    /** Toggles one service's boot flag and writes services.conf immediately. */
    fun setAutoStart(id: String, enabled: Boolean) {
        vps.setEnabled(id, enabled)
        _state.update { state ->
            state.copy(services = state.services.map { if (it.id == id) it.copy(autoStart = enabled) else it })
        }
        logActivity("${if (enabled) "Auto-start on" else "Auto-start off"} for $id")
    }

    /** Takes over a process started outside the app without restarting it. */
    fun adoptService(id: String) {
        scope.launch {
            val svc = _state.value.services.firstOrNull { it.id == id } ?: return@launch
            val pid = svc.pid ?: lastProbe.pidOf(id, svc.port)
            val proc = lastProbe.procs.firstOrNull { it.pid == pid }
            if (pid == null || pid <= 1 || proc == null) {
                logActivity("Could not adopt $id: process no longer running")
                refreshState(); return@launch
            }
            // Detected non-standard apps are stored as det-<port> so buildDefs can show them
            // as managed services after adoption, keeping their real command and workdir.
            val targetId = if (id.startsWith("det-")) id else "det-" + (svc.port?.toString() ?: id)
            val cmd = proc.cmd.trim()
            val workdir = Root.exec("readlink /proc/$pid/cwd 2>/dev/null").lines.firstOrNull()?.trim()
                ?.takeIf { it.startsWith("/") && Root.exists("$pathsRoot$it") } ?: "/root"
            val ok = vps.writeServiceDef(targetId, svc.label, cmd, workdir, svc.port)
            if (ok) {
                Root.writeText("${paths.rootfsPath.trimEnd('/')}/etc/vps/run/$targetId.pid", "$pid\n")
                vps.setEnabled(targetId, true)
                logActivity("Adopted ${svc.label} as $targetId (pid $pid) — kept running")
            } else logActivity("Could not write service definition for ${svc.label}")
            refreshState()
        }
    }

    private fun externalBotRunning(): Boolean =
        lastProbe.hermesGatewayRunning && lastProbe.hermesTelegramConnected &&
            lastProbe.hermesGatewayPid != null

    private val pathsRoot get() = paths.rootfsPath.trimEnd('/')

    /** Kills a detected/unmanaged process immediately. */
    fun killService(id: String) {
        scope.launch {
            val svc = _state.value.services.firstOrNull { it.id == id } ?: return@launch
            val pid = svc.pid ?: lastProbe.pidOf(id, svc.port)
            if (pid != null && pid > 1) {
                Root.killTree(pid)
                Root.exec("rm -f ${Root.q("${pathsRoot}/etc/vps/run/$id.pid")}")
                logActivity("Killed $id (pid $pid)")
            }
            refreshState()
        }
    }

    fun setServiceWatchdog(id: String, on: Boolean) {
        settings.setServiceWatchdog(id, on)
        watchdogFails.remove(id)
        _state.update { st -> st.copy(services = st.services.map { if (it.id == id) it.copy(watchdog = on) else it }) }
        logActivity("${if (on) "Watchdog on" else "Watchdog off"} for $id")
    }

    fun setServiceHealth(id: String, on: Boolean) {
        settings.setServiceHealth(id, on)
        healthMisses.remove(id)
        _state.update { st -> st.copy(services = st.services.map {
            if (it.id == id) it.copy(health = on, healthOk = if (on) null else it.healthOk) else it
        }) }
        logActivity("${if (on) "Health check on" else "Health check off"} for $id")
    }

    /**
     * Switches one supported service between loopback-only and LAN access. The service
     * definition (and FileHome's config) is rewritten before a restart so a crash cannot
     * leave a stale bind address behind.
     */
    fun setServiceLanAccess(id: String, enabled: Boolean) {
        if (!lanToggleable(id)) {
            logActivity("LAN access is locked for $id")
            return
        }
        if (enabled == settings.serviceLanAccess(id)) return
        settings.setServiceLanAccess(id, enabled)
        val label = _state.value.services.firstOrNull { it.id == id }?.label ?: id
        _state.update { st -> st.copy(services = st.services.map {
            if (it.id == id) it.copy(lanAccess = enabled) else it
        }) }
        logActivity("$label: LAN access ${if (enabled) "on" else "off"}")
        scope.launch {
            if (id == "nginx") {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        privateDashboard.updateConfig(privateDashboard.loadConfig()).getOrThrow()
                    }
                }
                if (res.isFailure) {
                    settings.setServiceLanAccess(id, !enabled)
                    _state.update { st -> st.copy(services = st.services.map {
                        if (it.id == id) it.copy(lanAccess = !enabled) else it
                    }) }
                    logActivity("nginx listen update failed: ${res.exceptionOrNull()?.message}")
                    return@launch
                }
            }
            if (id == "filehome") {
                withContext(Dispatchers.IO) {
                    sharing.ensureFileHomeListen(enabled).onFailure {
                        logActivity("FileHome listen update failed: ${it.message}")
                    }
                }
            }
            ensureServiceDefs()
            reconcile()
            if (_state.value.running) {
                stopServiceNow(id)
                delay(300)
                val ok = startServiceNow(id)
                if (!ok) logActivity("$id did not restart after LAN change")
            }
            refreshState()
        }
    }

    /**
     * Publishes a running service through the chosen provider and verifies the result.
     * Returns a human-readable summary with the public URL, or a failure whose message is
     * the exact reason (CLI output, missing token, service stopped, ...).
     */
    suspend fun publishService(id: String, provider: String, port: Int, hostname: String? = null): Result<String> =
        runCatching {
            val svc = _state.value.services.firstOrNull { it.id == id }
                ?: error("Service $id was not found")
            check(svc.status == SvcStatus.RUNNING) {
                "${svc.label} is not running. Start it, then publish again."
            }
            val tag = when (provider) {
                "tailscale" -> {
                    val ts = tailscale.status()
                    check(ts.connected) {
                        "Tailscale is not connected" +
                            (ts.error?.let { ": $it" } ?: " — open Tailscale and connect this device first.")
                    }
                    val res = tailscale.funnelOnResult(port, 443)
                    if (res.isFailure) {
                        error("Tailscale Funnel failed: ${res.exceptionOrNull()?.message ?: "unknown error"}")
                    }
                    val fs = tailscale.funnelStatusChecked()
                    fs.error?.let { error("Could not verify Funnel: $it") }
                    val match = fs.entries.firstOrNull { it.publicPort == 443 && it.targetPort == port }
                        ?: error(
                            "Tailscale accepted the command but funnel status has no 443 route to :$port. " +
                                "Run `tailscale funnel status` in Terminal to check.",
                        )
                    funnelProxy.saveMainPort(port)
                    "Tailscale Funnel ${match.url} → 127.0.0.1:$port"
                }
                "ngrok" -> {
                    val token = secrets.getString("ngrok_token", "").orEmpty()
                    check(token.isNotBlank()) {
                        "ngrok authtoken is not set. Save it in Tunnel → ngrok, then publish again."
                    }
                    check(ngrok.installed()) {
                        "ngrok CLI is not installed. Open Tunnel → ngrok → Install CLI first."
                    }
                    check(ngrok.addTunnel(id, port, token)) { "Could not write ngrok.yml inside the chroot." }
                    ensureServiceDefs()
                    reconcile()
                    if (_state.value.running) {
                        stopServiceNow("ngrok")
                        delay(500)
                        val started = startServiceNow("ngrok")
                        if (!started) {
                            val last = readLog("ngrok", 3).lines().lastOrNull { it.isNotBlank() }
                            error(
                                "ngrok did not start" +
                                    (last?.let { ": ${it.take(220)}" } ?: ". Check its log in Services → ngrok."),
                            )
                        }
                        "ngrok tunnel for 127.0.0.1:$port started — the public URL is in Services → ngrok log"
                    } else {
                        "ngrok config saved for 127.0.0.1:$port — start the server to bring the tunnel up"
                    }
                }
                else -> {
                    check(token().isNotBlank()) {
                        "Cloudflare connector token is not set. Save it in Tunnel → Cloudflare first."
                    }
                    check(_state.value.running) {
                        "Start the server first so the Cloudflare Tunnel connector (cloudflared) is running."
                    }
                    check(tunnels.state.value.busy == null) {
                        "Cloudflare is still applying the previous change — wait a moment and retry."
                    }
                    val zones = tunnels.state.value.zones
                    check(zones.isNotEmpty()) {
                        "No Cloudflare zone is loaded. Open Tunnel → Cloudflare and refresh zones first."
                    }
                    val host = hostname ?: "$id.${zones.first().name}"
                    val err = tunnels.addRoute(host, port)
                    err?.let { error(it) }
                    tunnels.applyRoutes()
                    var waited = 0
                    while (tunnels.state.value.busy != null && waited < 30_000) {
                        delay(400)
                        waited += 400
                    }
                    check(tunnels.state.value.busy == null) {
                        "Cloudflare is still applying the route — check Tunnel → Cloudflare for the result."
                    }
                    tunnels.state.value.error?.let { error("Cloudflare failed: $it") }
                    "Cloudflare route https://$host → 127.0.0.1:$port applied"
                }
            }
            _state.update { st ->
                st.copy(
                    services = st.services.map {
                        if (it.id == id) it.copy(published = (it.published + tag).distinct()) else it
                    },
                    publishRev = st.publishRev + 1,
                )
            }
            logActivity("Published $id via $provider ($tag)")
            refreshState()
            tag
        }

    /** Turns off Tailscale Funnel only on [publicPort], leaving the other Funnel door alive. */
    suspend fun disableTailscaleFunnel(publicPort: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val res = tailscale.funnelOffResult(publicPort)
            if (res.isFailure) {
                error("Tailscale Funnel --https=$publicPort off failed: ${res.exceptionOrNull()?.message ?: "unknown error"}")
            }
            val fs = tailscale.funnelStatusChecked()
            fs.error?.let { error("Could not verify Funnel after --https=$publicPort off: $it") }
            if (fs.entries.any { it.publicPort == publicPort }) {
                error("Funnel --https=$publicPort off reported success but port $publicPort is still public: " +
                    fs.entries.filter { it.publicPort == publicPort }.joinToString { it.url })
            }
            if (publicPort == 443) {
                _state.update { st ->
                    st.copy(
                        services = st.services.map {
                            it.copy(published = it.published.filterNot { tag -> tag.startsWith("Tailscale Funnel") })
                        },
                    )
                }
            }
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Tailscale Funnel port $publicPort turned off")
            scope.launch { refreshState() }
            Unit
        }
    }

    fun funnelMainPort(): Int = funnelProxy.mainPort()

    /** Changes the local target behind Public Main (443), updating the live Funnel if it is on. */
    suspend fun setFunnelMainPort(port: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            funnelProxy.validatePort(port)?.let { error(it) }
            val fs = tailscale.funnelStatusChecked()
            fs.error?.let { error("Could not read Funnel status: $it") }
            val mainOn = fs.entries.any { it.publicPort == 443 }
            if (mainOn) {
                val res = tailscale.funnelOnResult(port, 443)
                if (res.isFailure) {
                    error("Could not point public 443 to 127.0.0.1:$port: ${res.exceptionOrNull()?.message ?: "unknown error"}")
                }
                val after = tailscale.funnelStatusChecked()
                after.error?.let { error("Could not verify Funnel 443: $it") }
                val entry = after.entries.firstOrNull { it.publicPort == 443 }
                    ?: error("Tailscale accepted the command but Funnel 443 is not listed")
                if (entry.targetPort != port) {
                    error("Funnel 443 points to 127.0.0.1:${entry.targetPort}, expected 127.0.0.1:$port")
                }
            }
            if (!funnelProxy.saveMainPort(port)) error("Could not save main port")
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Funnel main target set to 127.0.0.1:$port" + if (mainOn) " (443 updated)" else "")
            scope.launch { refreshState() }
            Unit
        }
    }

    /** Turns Public Main (port 443) on/off in isolation from Private Multi-App (8443). */
    suspend fun setFunnelMain(enabled: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (enabled) {
                val ts = tailscale.status()
                check(ts.connected) {
                    "Tailscale is not connected" + (ts.error?.let { ": $it" } ?: " — connect from Tailscale first.")
                }
                val port = funnelProxy.mainPort()
                val res = tailscale.funnelOnResult(port, 443)
                if (res.isFailure) {
                    error("Tailscale Funnel failed: ${res.exceptionOrNull()?.message ?: "unknown error"}")
                }
                val fs = tailscale.funnelStatusChecked()
                fs.error?.let { error("Could not verify Funnel 443: $it") }
                val entry = fs.entries.firstOrNull { it.publicPort == 443 }
                    ?: error("tailscale accepted the command but Funnel 443 has no public route")
                if (entry.targetPort != port) {
                    error("Funnel 443 points to 127.0.0.1:${entry.targetPort}, expected 127.0.0.1:$port")
                }
                _state.update { it.copy(publishRev = it.publishRev + 1) }
                logActivity("Funnel Public Main on: ${entry.url} → 127.0.0.1:$port")
                scope.launch { refreshState() }
                "${entry.url} → 127.0.0.1:$port"
            } else {
                disableTailscaleFunnel(443).getOrThrow()
                "Public Main (port 443) turned off."
            }
        }
    }

    /** Turns Private Multi-App (port 8443 → internal proxy 8888) on/off without touching 443. */
    suspend fun setFunnelPrivate(enabled: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (enabled) {
                val ts = tailscale.status()
                check(ts.connected) {
                    "Tailscale is not connected" + (ts.error?.let { ": $it" } ?: " — connect from Tailscale first.")
                }
                val probe = lastProbe
                check(probe.hasNginx || probe.hasCaddy) {
                    "No nginx/Caddy is installed inside the chroot; the reverse proxy on :${FunnelProxyManager.PROXY_PORT} needs one."
                }
                val useCaddy = funnelProxyUsesCaddy(probe)
                funnelProxy.prepare(useCaddy, funnelProxy.routes()).getOrThrow()
                ensureServiceDefs()
                if (_state.value.running) {
                    applyProxyRunning(useCaddy).getOrThrow()
                }
                val res = tailscale.funnelOnResult(FunnelProxyManager.PROXY_PORT, 8443)
                if (res.isFailure) {
                    error("Tailscale Funnel failed: ${res.exceptionOrNull()?.message ?: "unknown error"}")
                }
                val fs = tailscale.funnelStatusChecked()
                fs.error?.let { error("Could not verify Funnel 8443: $it") }
                val entry = fs.entries.firstOrNull { it.publicPort == 8443 }
                    ?: error("tailscale accepted the command but Funnel 8443 has no public route")
                if (entry.targetPort != FunnelProxyManager.PROXY_PORT) {
                    error("Funnel 8443 points to 127.0.0.1:${entry.targetPort}, expected proxy on 127.0.0.1:${FunnelProxyManager.PROXY_PORT}")
                }
                _state.update { it.copy(publishRev = it.publishRev + 1) }
                logActivity("Funnel Private Multi-App on: ${entry.url} → proxy 127.0.0.1:${FunnelProxyManager.PROXY_PORT}")
                scope.launch { refreshState() }
                "${entry.url} → proxy 127.0.0.1:${FunnelProxyManager.PROXY_PORT}"
            } else {
                disableTailscaleFunnel(8443).getOrThrow()
                "Private Multi-App (port 8443) turned off."
            }
        }
    }

    /** Ensures the dedicated proxy on :8888 is running; reloads it if already up. */
    private suspend fun applyProxyRunning(useCaddy: Boolean): Result<String> = runCatching {
        ensureServiceDefs()
        funnelProxy.syncConfig(useCaddy, funnelProxy.routes())
        if (!_state.value.running) return@runCatching "saved; server is stopped"
        val svc = _state.value.services.firstOrNull { it.id == FunnelProxyManager.SERVICE_ID }
        if (svc?.status == SvcStatus.RUNNING) {
            if (!funnelProxy.reload(useCaddy)) {
                stopServiceNow(FunnelProxyManager.SERVICE_ID)
                delay(300)
                if (!startServiceNow(FunnelProxyManager.SERVICE_ID)) {
                    val log = readLog(FunnelProxyManager.SERVICE_ID, 3).lines().lastOrNull { it.isNotBlank() }
                    error("Could not start Funnel Proxy on :${FunnelProxyManager.PROXY_PORT}" +
                        (log?.let { ": ${it.take(200)}" } ?: ""))
                }
            }
            "proxy reloaded on 127.0.0.1:${FunnelProxyManager.PROXY_PORT}"
        } else {
            if (!startServiceNow(FunnelProxyManager.SERVICE_ID)) {
                val log = readLog(FunnelProxyManager.SERVICE_ID, 3).lines().lastOrNull { it.isNotBlank() }
                error("Could not start Funnel Proxy on :${FunnelProxyManager.PROXY_PORT}" +
                    (log?.let { ": ${it.take(200)}" } ?: ""))
            }
            "proxy running on 127.0.0.1:${FunnelProxyManager.PROXY_PORT}"
        }
    }

    /** Saves (adds or edits) a Private Multi-App sub-route, regenerates and reloads the proxy. */
    suspend fun saveFunnelRoute(
        routeId: String?,
        subPath: String,
        label: String,
        port: Int,
    ): Result<FunnelRoute> = withContext(Dispatchers.IO) {
        runCatching {
            funnelProxy.validatePort(port)?.let { error(it) }
            val path = funnelProxy.normalizePath(subPath)
                ?: error("Sub-path must look like /workspace (letters, digits, . _ ~ -)")
            val current = funnelProxy.routes()
            if (current.any { it.path.equals(path, ignoreCase = true) && it.id != routeId }) {
                error("Sub-path $path already exists")
            }
            val existing = routeId?.let { id -> current.firstOrNull { it.id == id } }
            if (routeId != null && existing == null) error("Route was not found")
            val route = FunnelRoute(
                id = existing?.id ?: funnelProxy.newRouteId(),
                path = path,
                label = label.trim().take(60),
                port = port,
                enabled = existing?.enabled ?: true,
            )
            val candidate = if (existing != null) current.map { if (it.id == existing.id) route else it }
            else current + route
            val probe = lastProbe
            check(probe.hasNginx || probe.hasCaddy) {
                "No nginx/Caddy is installed inside the chroot; the reverse proxy on :${FunnelProxyManager.PROXY_PORT} needs one."
            }
            val useCaddy = funnelProxyUsesCaddy(probe)
            funnelProxy.prepare(useCaddy, candidate).getOrThrow()
            funnelProxy.commitRoutes(candidate)
            val applied = applyProxyRunning(useCaddy).getOrThrow()
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Funnel route ${route.path} → 127.0.0.1:${route.port} saved ($applied)")
            scope.launch { refreshState() }
            route
        }
    }

    suspend fun deleteFunnelRoute(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val current = funnelProxy.routes()
            val route = current.firstOrNull { it.id == id } ?: error("Route was not found")
            val candidate = current.filterNot { it.id == id }
            val useCaddy = funnelProxyUsesCaddy(lastProbe)
            funnelProxy.prepare(useCaddy, candidate).getOrThrow()
            funnelProxy.commitRoutes(candidate)
            applyProxyRunning(useCaddy).getOrThrow()
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Funnel route ${route.path} deleted")
            scope.launch { refreshState() }
            Unit
        }
    }

    suspend fun setFunnelRouteEnabled(id: String, enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val current = funnelProxy.routes()
            val route = current.firstOrNull { it.id == id } ?: error("Route was not found")
            val candidate = current.map { if (it.id == id) it.copy(enabled = enabled) else it }
            val useCaddy = funnelProxyUsesCaddy(lastProbe)
            funnelProxy.prepare(useCaddy, candidate).getOrThrow()
            funnelProxy.commitRoutes(candidate)
            applyProxyRunning(useCaddy).getOrThrow()
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Funnel route ${route.path} ${if (enabled) "enabled" else "disabled"}")
            scope.launch { refreshState() }
            Unit
        }
    }

    suspend fun privateDashboardStatus(): PrivateDashboardStatus =
        withContext(Dispatchers.IO) { privateDashboard.status() }

    suspend fun privateDashboardConfig(): PrivateDashboardConfig =
        withContext(Dispatchers.IO) { privateDashboard.loadConfig() }

    /** Keeps the FunnelProxy route on port 8088 in sync with the dashboard secret path. */
    private suspend fun syncDashboardFunnelRoute(secretPath: String): String {
        val probe = lastProbe
        check(probe.hasNginx || probe.hasCaddy) {
            "No nginx/Caddy is installed inside the chroot"
        }
        val useCaddy = funnelProxyUsesCaddy(probe)
        val current = funnelProxy.routes()
        val existing = current.firstOrNull { it.port == PrivateDashboardManager.NGINX_PORT }
            ?: current.firstOrNull { it.id == "privategate" }
        val conflict = current.firstOrNull {
            it.id != existing?.id && it.path.equals(secretPath, ignoreCase = true)
        }
        check(conflict == null) { "Sub-path $secretPath is already used by Funnel route ${conflict?.path}" }
        val route = FunnelRoute(
            id = existing?.id ?: "privategate",
            path = secretPath,
            label = existing?.label?.takeIf { it.isNotBlank() } ?: "Private Dashboard",
            port = PrivateDashboardManager.NGINX_PORT,
            enabled = true,
        )
        val candidate = if (existing != null) {
            current.map { if (it.id == existing.id) route else it }
        } else {
            current + route
        }
        funnelProxy.prepare(useCaddy, candidate).getOrThrow()
        funnelProxy.commitRoutes(candidate)
        return applyProxyRunning(useCaddy).getOrThrow()
    }

    suspend fun setPrivateDashboardEnabled(enabled: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val res = privateDashboard.setGateEnabled(enabled).getOrThrow()
            if (enabled) {
                val cfg = privateDashboard.loadConfig()
                syncDashboardFunnelRoute(cfg.secretPath)
            }
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity(if (enabled) "Private Dashboard gate enabled" else "Private Dashboard gate disabled")
            scope.launch { refreshState() }
            res
        }
    }

    suspend fun setPrivateDashboardSecretPath(rawPath: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val newPath = privateDashboard.validateSecretPath(rawPath)
            val cfg = privateDashboard.loadConfig()
            val current = funnelProxy.routes()
            val existing = current.firstOrNull { it.port == PrivateDashboardManager.NGINX_PORT }
                ?: current.firstOrNull { it.id == "privategate" }
            val conflict = current.firstOrNull {
                it.id != existing?.id && it.path.equals(newPath, ignoreCase = true)
            }
            check(conflict == null) { "Sub-path $newPath is already used by Funnel route ${conflict?.path}" }
            val host = privateDashboard.updateConfig(cfg.copy(secretPath = newPath)).getOrThrow()
            val proxy = syncDashboardFunnelRoute(newPath)
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Private Dashboard secret path updated to $newPath")
            scope.launch { refreshState() }
            "Secret path updated to $newPath · https://$host$newPath/"
        }
    }

    suspend fun savePrivateDashboardCard(
        cardId: String?,
        name: String,
        description: String,
        subPath: String,
        port: Int,
        stripPrefix: Boolean = true,
    ): Result<PrivateDashboardCard> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = privateDashboard.loadConfig()
            val existing = cardId?.let { id ->
                cfg.cards.firstOrNull { it.id == id } ?: error("Card was not found")
            }
            val (path, cleanDesc) = privateDashboard.validateCard(
                cfg.cards, existing?.id, name, description, subPath, port,
            ).getOrThrow()
            val card = PrivateDashboardCard(
                id = existing?.id ?: privateDashboard.newCardId(),
                name = name.trim().take(60),
                description = cleanDesc,
                subPath = path,
                port = port,
                enabled = existing?.enabled ?: true,
                stripPrefix = stripPrefix,
            )
            val candidate = if (existing != null) {
                cfg.copy(cards = cfg.cards.map { if (it.id == existing.id) card else it })
            } else {
                cfg.copy(cards = cfg.cards + card)
            }
            privateDashboard.updateConfig(candidate).getOrThrow()
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Private Dashboard card ${card.name} saved → ${card.subPath} :${card.port}")
            scope.launch { refreshState() }
            card
        }
    }

    suspend fun deletePrivateDashboardCard(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = privateDashboard.loadConfig()
            val card = cfg.cards.firstOrNull { it.id == id } ?: error("Card was not found")
            privateDashboard.updateConfig(cfg.copy(cards = cfg.cards.filterNot { it.id == id })).getOrThrow()
            _state.update { it.copy(publishRev = it.publishRev + 1) }
            logActivity("Private Dashboard card ${card.name} deleted")
            scope.launch { refreshState() }
            Unit
        }
    }

    suspend fun setPrivateDashboardCardEnabled(id: String, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cfg = privateDashboard.loadConfig()
                val card = cfg.cards.firstOrNull { it.id == id } ?: error("Card was not found")
                val candidate = cfg.copy(
                    cards = cfg.cards.map { if (it.id == id) it.copy(enabled = enabled) else it },
                )
                privateDashboard.updateConfig(candidate).getOrThrow()
                _state.update { it.copy(publishRev = it.publishRev + 1) }
                logActivity("Private Dashboard card ${card.name} ${if (enabled) "enabled" else "disabled"}")
                scope.launch { refreshState() }
                Unit
            }
        }

    suspend fun setPrivateDashboardCredentials(user: String, password: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                privateDashboard.changeCredentials(user, password).getOrThrow()
                _state.update { it.copy(publishRev = it.publishRev + 1) }
                logActivity("Private Dashboard Tinyauth credentials updated")
                scope.launch { refreshState() }
                Unit
            }
        }

    /** Listening localhost ports inside the chroot for the Add Sub-Route auto-detect list. */
    suspend fun detectListeningPorts(): List<DetectedPort> = withContext(Dispatchers.IO) {
        val probe = runCatching { prober.probe() }.getOrDefault(lastProbe)
        val out = mutableListOf<DetectedPort>()
        for ((port, pid) in probe.portOwners) {
            if (port <= 0 || port == FunnelProxyManager.PROXY_PORT || port == 443 || port == 8443) continue
            val proc = probe.procs.firstOrNull { it.pid == pid } ?: continue
            val ids = ProcMatch.idsFor(proc.cmd)
            if ("tailscaled" in ids || proc.cmd.lowercase().contains("tailscaled") ||
                proc.cmd.lowercase().contains("funnel-proxy")
            ) continue
            val name = ids.firstOrNull()?.let { knownDetectedLabel(it, probe, pid) }
                ?: detectedAppName(probe, pid, proc.name)
            out += DetectedPort(port = port, name = name, cmd = proc.cmd.take(200))
        }
        out.distinctBy { it.port }.sortedBy { it.port }
    }

    fun setChargeLimit(enabled: Boolean, stopAt: Int? = null, resumeAt: Int? = null, bypass: Boolean? = null) {
        val previous = settings.chargeLimitEnabled
        stopAt?.let { settings.chargeStopAt = it }
        resumeAt?.let { settings.chargeResumeAt = it }
        bypass?.let { settings.chargeBypass = it }
        settings.chargeLimitEnabled = enabled
        if (enabled) {
            com.vps.android.service.ChargeLimitService.start(ctx)
            chargeLimiter.tick()
        } else {
            chargeLimiter.restore()
            if (previous) com.vps.android.service.ChargeLimitService.stop(ctx)
        }
        logActivity("Charge limiter ${if (enabled) "enabled" else "disabled"}")
    }

    fun setPhantomKiller(enabled: Boolean): Boolean =
        if (enabled) PhantomKiller.enable() else PhantomKiller.disable()

    /** Installs an optional extra via a guest shell script; progress is published to [ServerState.installs]. */
    private fun installExtra(tag: String, label: String, script: String) {
        if (_state.value.installs[tag]?.running == true) {
            logActivity("$label install is already running")
            return
        }
        scope.launch {
            if (!ensureReady()) {
                failJob(tag, label, "Root and Debian are required.")
                return@launch
            }
            val hostScript = "${pathsRoot}/etc/vps/install-$tag.sh"
            if (!Root.writeText(hostScript, script.replace("\r\n", "\n"), "755")) {
                failJob(tag, label, "Could not stage the $label installer.")
                return@launch
            }
            val work = paths.workDir(tag)
            val logFile = File(work, "$tag.log").path
            val doneFile = File(work, "$tag.rc").path
            logActivity("Installing $label…")
            val pid = chroot.spawn("/bin/sh $hostScript", logFile, doneFile, tag)
            val code = streamInstallJob(tag, label, logFile, doneFile, pid)
            finishJob(tag, label, code)
            if (code == 0) {
                ensureServiceDefs()
                refreshState()
                reconcile()
            }
        }
    }

    fun installTailscale() = installExtra("tailscale", "Tailscale CLI", TAILSCALE_INSTALL)

    fun installNgrok() = installExtra("ngrok", "ngrok CLI", NGROK_INSTALL)

    fun installPaper(version: String) {
        settings.paperVersion = version
        installExtra("paper", "PaperMC $version", paper.installScript(version))
    }

    fun saveNgrokToken(token: String): Result<Unit> = runCatching {
        val clean = token.trim()
        check(clean.isNotBlank()) { "ngrok authtoken is required" }
        runCatching { secrets.edit().putString("ngrok_token", clean).apply() }
        check(ngrok.writeConfig(clean, ngrok.readTunnels())) { "Could not write ngrok.yml" }
        ensureServiceDefs()
        reconcile()
        logActivity("ngrok authtoken saved")
    }.onFailure { logActivity("ngrok token failed: ${it.message}") }

    fun ngrokToken(): String = runCatching { secrets.getString("ngrok_token", "").orEmpty() }.getOrDefault("")

    private val TAILSCALE_INSTALL = """
        set -e
        mkdir -p /opt/tailscale /var/lib/tailscale /run/tailscale /usr/local/bin
        echo "Fetching Tailscale release index…"
        JSON=$(curl -fsSL "https://pkgs.tailscale.com/stable/?mode=json")
        TARBALL=$(printf '%s' "${'$'}JSON" | grep -oE '"ARM64":"[^"]+"' | head -n1 | cut -d'"' -f4)
        [ -n "${'$'}TARBALL" ] || { echo "Could not resolve ARM64 tarball"; exit 1; }
        curl -fsSL -o /tmp/tailscale.tgz "https://pkgs.tailscale.com/stable/${'$'}TARBALL"
        mkdir -p /tmp/ts-extract
        tar -xzf /tmp/tailscale.tgz -C /tmp/ts-extract --strip-components=1
        install -m 755 /tmp/ts-extract/tailscale /usr/local/bin/tailscale
        install -m 755 /tmp/ts-extract/tailscaled /usr/local/bin/tailscaled
        printf '%s\n' "${'$'}TARBALL" > /opt/tailscale/.tailscale_version
        rm -rf /tmp/tailscale.tgz /tmp/ts-extract
        echo "Tailscale CLI installed"
    """.trimIndent()

    private val NGROK_INSTALL = """
        set -e
        mkdir -p /opt/ngrok /usr/local/bin
        echo "Downloading ngrok v3 (arm64)…"
        curl -fsSL -o /tmp/ngrok.tgz "https://bin.equinox.io/c/bNyj1mQVY4c/ngrok-v3-stable-linux-arm64.tgz"
        tar -xzf /tmp/ngrok.tgz -C /usr/local/bin ngrok
        chmod 755 /usr/local/bin/ngrok
        /usr/local/bin/ngrok version > /opt/ngrok/.ngrok_version 2>/dev/null || echo "3.x" > /opt/ngrok/.ngrok_version
        rm -f /tmp/ngrok.tgz
        echo "ngrok CLI installed"
    """.trimIndent()

    /** Global reboot switch: writes /data/adb/service.d/vps_autostart.sh. */
    fun setRebootAutostart(enabled: Boolean) {
        scope.launch {
            if (!ensureReady()) return@launch
            val result = vps.setRebootAutostart(enabled)
            result.onSuccess {
                _state.update { it.copy(rebootAutostart = enabled) }
                logActivity(
                    if (enabled) {
                        "Boot autostart enabled. Active from the next reboot."
                    } else {
                        "Boot autostart disabled. Nothing starts after a reboot."
                    },
                )
            }.onFailure { error ->
                _state.update { it.copy(error = error.message) }
                logActivity("Boot autostart failed: ${error.message}")
            }
        }
    }

    private fun launchSupervisor(): Int {
        val rootfsPath = paths.rootfsPath.trimEnd('/')
        val bootLog = "$rootfsPath/etc/vps/boot.log"
        val command = MountManager.supervisorCommand(
            rootfsPath,
            shared = paths.shared.path,
            projects = paths.sharedProjects.path.takeIf { paths.sharedProjects.isDirectory },
        )
        Root.mkdirs("$rootfsPath/etc/vps/run")
        Root.exec("rm -f ${Root.q("$rootfsPath/etc/vps/chroot.pid")}")
        val hasSetsid = Root.exec("command -v setsid >/dev/null && echo yes").lines.firstOrNull() == "yes"
        val launcher = if (hasSetsid) "nohup setsid /system/bin/sh -c " else "nohup /system/bin/sh -c "
        val wrapper = launcher + Root.q(command) +
            " > " + Root.q(bootLog) + " 2>&1 < /dev/null & echo \$!"
        val pid = Root.exec(wrapper).lines.firstOrNull()?.trim()?.toIntOrNull() ?: -1
        // The supervisor writes chroot.pid itself; fall back to the launcher pid if it did not.
        if (pid > 0 && Root.readText("$rootfsPath/etc/vps/chroot.pid") == null) {
            Root.writeText("$rootfsPath/etc/vps/chroot.pid", "$pid\n")
        }
        return pid
    }

    // ---- runtime / service definitions ---------------------------------------------------

    private var defsSignature: String? = null
    private var syncedFileHomeLan: Boolean? = null

    /**
     * Writes one definition file per service under `/etc/vps/services.d/` and fills in new
     * ids in `services.conf`.
     *
     * Called from the 5-second probe loop, so it is a no-op unless something that affects a
     * definition actually changed (installed runtime, port setting, project list, token).
     */
    private fun ensureServiceDefs() {
        if (!rootfs.installed) return
        val probe = lastProbe
        if (sharing.fileHomeInstalled()) {
            val lan = settings.ensureServiceLanAccess("filehome")
            if (syncedFileHomeLan != lan) {
                sharing.ensureFileHomeListen(lan)
                    .onSuccess { syncedFileHomeLan = lan }
                    .onFailure { logActivity("FileHome listen update failed: ${it.message}") }
            }
        } else {
            syncedFileHomeLan = null
        }
        if (probe.aiPocketInstalled) settings.ensureServiceLanAccess("aipocket")
        if (probe.hasAppDemo) settings.ensureServiceLanAccess("node")
        if (probe.hasNginx) settings.ensureServiceLanAccess("nginx")
        val signature = buildString {
            append(probe.osName).append('|')
            append(probe.phpVersions).append(probe.nodeVersions).append('|')
            append(probe.hasNginx).append(probe.hasTinyauth).append(probe.hasSsh).append(probe.hasMariaDb)
            append(probe.hasCaddy).append(probe.hasCron).append(probe.hasSupervisor)
            append(probe.hasAppDemo).append(probe.hasPostgres).append('|')
            append(probe.hermesVersion).append(probe.nineRouterVersion).append('|')
            append(probe.tailscaleVersion).append(probe.ngrokVersion).append(probe.paperVersion)
            append(probe.aiPocketInstalled).append('|')
            append(settings.paperVersion).append(ngrok.readTunnels()).append('|')
            append(settings.webServer).append(settings.sshPort).append(settings.sshPasswordAuth)
            append(token().isNotBlank()).append(schedules.cronInstalled)
            append(schedules.jobs.value.count { it.enabled }).append('|')
            append(sharing.sambaInstalled()).append(sharing.fileHomeInstalled())
            append(settings.getString("samba_shares", "root,sdcard"))
            append(settings.getString("filehome_root", "/root"))
            append(settings.serviceLanAccess("aipocket"))
            append(settings.serviceLanAccess("filehome"))
            append(settings.serviceLanAccess("node"))
            append(settings.serviceLanAccess("nginx")).append('|')

            for (project in projects.state.value) {
                append(project.id).append(project.enabled).append(project.port)
                append(project.version).append(project.command).append(project.path).append(';')
            }
        }
        if (signature == defsSignature) return
        val defaults = linkedMapOf<String, Boolean>()
        fun define(
            id: String,
            label: String,
            command: String,
            workdir: String,
            port: Int?,
            autoStart: Boolean,
            env: Map<String, String> = emptyMap(),
        ) {
            vps.writeServiceDef(id, label, command, workdir, port, env)
            defaults[id] = autoStart
        }

        val webId = if (settings.webServer == "caddy" && probe.hasCaddy) "caddy" else "nginx"
        if (webId == "caddy") {
            define(
                "caddy", "Caddy",
                "/usr/local/bin/caddy run --config /etc/caddy/Caddyfile --adapter caddyfile",
                "/", 8088, true,
            )
        } else if (probe.hasNginx) {
            define("nginx", "nginx", "/usr/sbin/nginx -g 'daemon off;'", "/", 8088, true)
        }
        if (probe.hasTinyauth) {
            define(
                "tinyauth", "Tinyauth", "/usr/local/bin/tinyauth-start",
                "/var/lib/tinyauth", PrivateDashboardManager.TINYAUTH_PORT, true,
            )
        }
        if (probe.hasNginx || probe.hasCaddy) {
            val proxyCaddy = funnelProxyUsesCaddy(probe)
            funnelProxy.syncConfig(proxyCaddy, funnelProxy.routes())
            define(
                FunnelProxyManager.SERVICE_ID, "Funnel Proxy", funnelProxy.proxyCommand(proxyCaddy),
                "/", FunnelProxyManager.PROXY_PORT, true,
            )
        }
        phpBinary(probe)?.let { php ->
            define("php", "PHP-FPM", "$php -F -R", "/", null, true)
        }
        if (probe.hasAppDemo) {
            val node = if (probe.hasUsrLocalNode) "/usr/local/bin/node" else "/usr/bin/node"
            val host = if (settings.serviceLanAccess("node")) "0.0.0.0" else "127.0.0.1"
            define(
                "node", "Node.js", "$node /root/app/server.js", "/root/app",
                demoNodePort(probe), true, env = mapOf("HOST" to host),
            )
        }
        if (probe.hasMariaDb) {
            define(
                "mariadb", "MariaDB",
                "/usr/sbin/mariadbd --user=root --datadir=/var/lib/mysql " +
                    "--socket=/run/mysqld/mysqld.sock --port=3306 --bind-address=127.0.0.1 " +
                    "--innodb-use-native-aio=0",
                "/", 3306, false,
            )
        }
        if (probe.hasPostgres) {
            // initdb owns the cluster as `postgres`, and postgres refuses to run as root.
            define(
                "postgres", "PostgreSQL",
                "setpriv --reuid=postgres --regid=postgres --init-groups /bin/sh -c " +
                    "'PGV=\$(ls -1 /usr/lib/postgresql | sort -V | tail -n1); " +
                    "exec /usr/lib/postgresql/\$PGV/bin/postgres -D /var/lib/postgresql/\$PGV/main'",
                "/", 5432, false,
            )
        }
        if (probe.hasSsh) {
            define(
                "ssh", "OpenSSH",
                "/usr/sbin/sshd -D -p ${settings.sshPort} -o UsePAM=no -o PermitRootLogin=yes " +
                    "-o StrictModes=no -o PasswordAuthentication=" +
                    (if (settings.sshPasswordAuth) "yes" else "no"),
                "/", settings.sshPort, true,
            )
        }
        if (schedules.cronInstalled) {
            define("cron", "Cron", "/usr/sbin/cron -f", "/", null, true)
        }
        if (probe.hasSupervisor && projects.state.value.any { it.enabled && it.isWorker }) {
            define(
                "supervisord", "Supervisor",
                "/usr/bin/supervisord -n -c /etc/supervisor/supervisord.conf", "/", null, true,
            )
        }
        probe.hermesVersion?.let {
            define(
                "hermes", "Hermes AI",
                "${probe.hermesBin} gateway run",
                "/root", null, true,
                env = mapOf("HOME" to "/root", "HERMES_HOME" to "/root/.hermes"),
            )
        }
        probe.nineRouterVersion?.let {
            define(
                "9router", "9Router", (probe.nineRouterBin ?: "9router") + " --tray --skip-update -n -l", "/root", 20128, true,
                env = mapOf(
                    "PORT" to "20128",
                    "HOST" to "0.0.0.0",
                    "HOME" to "/root",
                ) + if (Root.exists("${paths.rootfsPath.trimEnd('/')}/opt/9router/data")) {
                    // Only the app's installer uses this folder; manual installs keep their own.
                    mapOf("NINEROUTER_DATA_DIR" to "/opt/9router/data")
                } else {
                    emptyMap()
                },
            )
        }
        if (token().isNotBlank() && File(paths.exe("cloudflared")).exists()) {
            chroot.copyHostFile(paths.exe("cloudflared"), "/usr/local/bin/cloudflared")
            define(
                "tunnel", "Cloudflare Tunnel",
                "/usr/local/bin/cloudflared tunnel --no-autoupdate run --token ${token()}",
                "/", null, true,
            )
        }
        if (probe.tailscaleVersion != null) {
            define("tailscaled", "Tailscale", tailscale.daemonCommand(), "/", null, true)
        }
        if (probe.ngrokVersion != null) {
            define("ngrok", "ngrok", ngrok.daemonCommand(), "/", 4040, false)
        }
        if (sharing.sambaInstalled()) {
            define("samba", "Samba", sharing.sambaCommand(), "/", SharingManager.SAMBA_PORT, true)
        }
        if (sharing.fileHomeInstalled()) {
            val lan = settings.serviceLanAccess("filehome")
            sharing.ensureFileHomeListen(lan).onFailure {
                logActivity("FileHome listen update failed: ${it.message}")
            }
            define("filehome", "FileHome", sharing.fileHomeCommand(), "/", SharingManager.FILEHOME_PORT, true)
        }
        if (probe.aiPocketInstalled) {
            val host = if (settings.serviceLanAccess("aipocket")) "0.0.0.0" else "127.0.0.1"
            define(
                "aipocket", "AI Pocket",
                "python3 dev-server.py 8080", "/root/ai-pocket", 8080, true,
                env = mapOf("AIPOCKET_HOST" to host, "AIPOCKET_NO_RELOAD" to "1"),
            )
        }
        if (probe.paperVersion != null) {
            val ram = settings.getInt("paper_ram_mb", 2048)
            val gc = settings.getString("paper_gc", "aikar") ?: "aikar"
            define("paper", "PaperMC", paper.startCommand(ram, gc), PaperManager.DIR, 25565, true)
        }
        // Project processes are ordinary supervised services too.
        for (project in projects.state.value.filter { it.enabled && it.hasProcess }) {
            val argv = projects.processArgv(project)
            if (argv.isEmpty()) continue
            vps.writeServiceDef(
                id = project.serviceId,
                label = project.name,
                command = argv.joinToString(" ") { Root.q(it) },
                workdir = project.path,
                port = project.port,
                env = projects.processEnv(project),
            )
            defaults[project.serviceId] = true
        }
        vps.applyDefaults(defaults)
        defsSignature = signature
    }

    private fun funnelProxyUsesCaddy(probe: Probe): Boolean =
        probe.hasCaddy && (settings.webServer == "caddy" || !probe.hasNginx)

    private fun phpBinary(probe: Probe): String? {
        val version = runtimes.defaultVersion(RuntimeKind.PHP)
        if (version != null && probe.phpVersions.contains(version)) return "/usr/sbin/php-fpm$version"
        val any = probe.phpVersions.maxOrNull() ?: return null
        return "/usr/sbin/php-fpm$any"
    }

    /**
     * Hands the app ownership of the folders whose config the Kotlin generators write directly
     * (nginx/Caddy vhosts, supervisor programs, cron files, project scaffolding).
     *
     * They live inside a root-owned tree, so without this a `File.writeText()` would fail with
     * EACCES. Chowning to the app uid keeps the tree root-owned while letting the generators
     * work unchanged, and root-created files are re-chowned on every adoption.
     */
    private fun prepareAppWritable() {
        // Kept as a no-op: under SELinux the app uid cannot write into the rootfs even after
        // a chown, and chowning /etc/cron.d would make cron ignore the job files. Every
        // rootfs write now goes through the root shell (GuestFs / Root).
    }

    private fun prepareRuntime() {
        if (!rootfs.installed) return
        for (dir in listOf(
            "run/php", "run/mysqld", "run/postgresql", "run/sshd", "var/log/nginx",
            "var/log/postgresql", "var/www/html", "var/lib/mysql", "root/app",
            "etc/nginx/conf.d", "etc/caddy/conf.d", "root/.avps/workers", "root/.avps/logs",
            "root/.avps/logs/jobs", "root/.avps/jobs", "etc/supervisor/conf.d", "etc/cron.d",
            "etc/vps/run", "var/log/avps",
        )) {
            fs.mkdirs(dir)
        }
        syncPhpSocket()
        ensureCaddyImport()
    }

    private fun ensureCaddyImport() {
        val text = fs.readText("etc/caddy/Caddyfile") ?: return
        if (!text.contains("import /etc/caddy/conf.d/*.caddy")) {
            fs.writeText("etc/caddy/Caddyfile", text.trimEnd() + "\nimport /etc/caddy/conf.d/*.caddy\n")
        }
    }

    /** nginx points at /run/php/php-fpm.sock; keep it linked to the default PHP version. */
    private fun syncPhpSocket() {
        val version = runtimes.defaultVersion(RuntimeKind.PHP) ?: return
        chroot.shell(
            "mkdir -p /run/php; rm -f /run/php/php-fpm.sock; " +
                "ln -sf /run/php/php$version-fpm.sock /run/php/php-fpm.sock",
        ) { }
    }

    private fun handleProjectChange(change: ProjectChange, projectId: String?) {
        ensureServiceDefs()
        reconcile()
        when (change) {
            ProjectChange.REMOVED -> projectId?.let { closeProjectTerminal(it) }
            ProjectChange.REFRESHED -> closeProjectTerminals()
            else -> Unit
        }
        if (_state.value.running) {
            when (change) {
                ProjectChange.STOPPED, ProjectChange.REMOVED -> projectId?.let { stopService(it) }
                ProjectChange.RESTARTED -> {
                    if (projectId != null) {
                        stopService(projectId)
                        startService(projectId)
                    }
                }
                else -> Unit
            }
        }
        if (_state.value.running) {
            reloadWebServer()
            reloadSupervisor()
        }
    }

    private var reloadJob: Job? = null

    /** Ask the active web server to reread its vhost directory. */
    private fun reloadWebServer() {
        if (!_state.value.running) return
        reloadJob?.cancel()
        reloadJob = scope.launch {
            if (settings.webServer == "caddy") {
                chroot.run(
                    listOf(
                        "/usr/local/bin/caddy", "reload", "--config", "/etc/caddy/Caddyfile",
                        "--adapter", "caddyfile",
                    ),
                ) { line -> if (line.isNotBlank()) logActivity("caddy: ${line.take(140)}") }
            } else {
                var failed: String? = null
                val test = chroot.run(listOf("/usr/sbin/nginx", "-t")) { line ->
                    if (line.contains("emerg") || line.contains("error")) failed = line
                }
                if (test == 0) {
                    chroot.run(listOf("/usr/sbin/nginx", "-s", "reload")) { line ->
                        if (line.isNotBlank()) logActivity("nginx: ${line.take(140)}")
                    }
                } else {
                    logActivity("nginx config test failed: ${failed ?: "exit $test"}")
                }
            }
        }
    }

    /** supervisord only rereads program blocks when told to. */
    private fun reloadSupervisor() {
        if (!projects.state.value.any { it.enabled && it.isWorker }) return
        if (!_state.value.services.any { it.id == "supervisord" && it.status == SvcStatus.RUNNING }) return
        scope.launch {
            delay(1_500)
            chroot.run(listOf("/usr/bin/supervisorctl", "update")) { line ->
                if (line.isNotBlank()) logActivity("supervisor: ${line.take(140)}")
            }
        }
    }

    // ---- probing ------------------------------------------------------------------------

    private fun startProbeLoop() {
        if (probeJob?.isActive == true) return
        var lastStatus = emptyMap<String, SvcStatus>()
        probeJob = scope.launch {
            while (isActive) {
                if (!Root.hasShell() && System.currentTimeMillis() - lastRootRetry > 10_000L) {
                    lastRootRetry = System.currentTimeMillis()
                    val ok = Root.requestRoot()
                    _state.update {
                        it.copy(rootGranted = ok, rootManager = Root.manager().orEmpty())
                    }
                }
                refreshState()
                val snap = _state.value.services.associate { it.id to it.status }
                watchdogTick(lastStatus, snap)
                lastStatus = snap
                healthTick()
                delay(PROBE_INTERVAL)
            }
        }
    }

    /** Restarts a service only when it died on its own and its watchdog toggle is on. */
    private suspend fun watchdogTick(prev: Map<String, SvcStatus>, curr: Map<String, SvcStatus>) {
        for ((id, status) in curr) {
            if (status == SvcStatus.RUNNING) { watchdogFails.remove(id); continue }
            if (!settings.serviceWatchdog(id)) continue
            if (prev[id] != SvcStatus.RUNNING) continue
            val attempt = (watchdogFails[id] ?: 0) + 1
            watchdogFails[id] = attempt
            if (attempt > 3) {
                logActivity("$id crashed repeatedly; watchdog gave up after 3 tries")
                continue
            }
            delay(2_000L * attempt)
            logActivity("Watchdog restarting $id (attempt $attempt/3)")
            startService(id)
        }
    }

    /** Periodic auto health probe (every 30s) for services with the toggle enabled. */
    private fun healthTick() {
        val now = System.currentTimeMillis()
        if (now - lastHealthTick < 30_000) return
        lastHealthTick = now
        val services = _state.value.services
        for (s in services) {
            if (!settings.serviceHealth(s.id) || s.status != SvcStatus.RUNNING) {
                healthMisses.remove(s.id)
                continue
            }
            val ok = probeHealth(s)
            val misses = if (ok) 0 else (healthMisses[s.id] ?: 0) + 1
            healthMisses[s.id] = misses
            _state.update { st -> st.copy(services = st.services.map {
                if (it.id == s.id) it.copy(healthOk = misses < 3) else it
            }) }
        }
    }

    private fun probeHealth(s: ServiceUi): Boolean {
        val port = s.port
        if (port == null || port <= 0) {
            val pid = s.pid ?: lastProbe.pidOf(s.id) ?: return false
            return Root.exec("[ -d /proc/$pid ] && echo yes").lines.firstOrNull() == "yes"
        }
        // HTTP first for web services; TCP connect as fallback.
        runCatching {
            val req = okhttp3.Request.Builder().url("http://127.0.0.1:$port/").get().build()
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(1, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(1, java.util.concurrent.TimeUnit.SECONDS)
                .build().newCall(req).execute().use { it.code < 500 }
        }.getOrNull()?.let { if (it) return true }
        return runCatching {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 1000) }
            true
        }.getOrDefault(false)
    }

    /** Fire-and-forget refresh for UI click handlers. */
    fun syncNow() { scope.launch { refreshState() } }

    /** Reads files, pids and ports; every UI state change comes from here. */
    suspend fun refreshState() {
        if (!Root.hasShell()) {
            _state.update { it.copy(rootGranted = false) }
            return
        }
        val probe = withContext(Dispatchers.IO) { prober.probe() }
        lastProbe = probe
        rootfs.installed = probe.rootfsReady
        runtimes.refresh(probe)
        // Definitions follow the probe: Hermes/9Router show up in Processes the moment they
        // are installed, and a service removed by hand disappears on the next refresh.
        ensureServiceDefs()
        val defs = buildDefs(probe)
        val existing = _state.value.services.associateBy { it.id }
        val services = defs.map { def ->
            val running = probe.isRunning(def.id, def.port)
            val previous = existing[def.id]
            ServiceUi(
                id = def.id,
                label = def.label,
                detail = def.detail,
                port = def.port,
                status = if (running) SvcStatus.RUNNING else SvcStatus.STOPPED,
                message = previous?.message,
                logs = previous?.logs.orEmpty(),
                autoStart = probe.isEnabled(def.id) || (probe.flags[def.id] == null && def.autoStart),
                endpoint = def.endpoint,
                pid = probe.pidOf(def.id, def.port),
                origin = "managed",
                watchdog = settings.serviceWatchdog(def.id),
                health = settings.serviceHealth(def.id),
                healthOk = previous?.healthOk,
                published = previous?.published.orEmpty(),
                lanAccess = lanAccessFor(def.id, def.port),
                lanToggleable = lanToggleable(def.id),
            )
        }.toMutableList()

        // Processes started manually (terminal, adb, systemd-style) that have no service
        // definition yet: show them as Detected so they can be adopted or killed.
        val knownIds = defs.map { it.id }.toSet()
        val managedPids = services.mapNotNull { it.pid }.toSet()
        val detected = probe.procs.filter { p -> p.pid > 1 && p.pid !in managedPids }
            .flatMap { p -> ProcMatch.idsFor(p.cmd).map { id -> id to p } }
            .distinctBy { (id, _) -> id }
            .filter { (id, _) -> id !in knownIds }
        for ((id, proc) in detected) {
            val port = probe.portOwners.entries.firstOrNull { it.value == proc.pid }?.key
            services += ServiceUi(
                id = id,
                label = knownDetectedLabel(id, probe, proc.pid),
                detail = "auto-detected · ${proc.name}" + (port?.let { " · :$it" } ?: ""),
                port = port,
                status = SvcStatus.RUNNING,
                pid = proc.pid,
                origin = "detected",
                autoStart = false,
            )
        }
        // Generic auto-discovery: any chroot process listening on a TCP port that has no
        // definition or ProcMatch rule appears as a Detected app on the first probe
        // (hand-started services such as AI Pocket included), ready to Open/Publish/Adopt.
        val managedPorts = defs.mapNotNull { it.port }.toSet()
        val runningPids = services.mapNotNull { it.pid }.toSet()
        val generic = probe.portOwners.entries
            .filter { (port, pid) ->
                port !in managedPorts && pid !in runningPids && pid > 1 &&
                    probe.procs.any { p ->
                        p.pid == pid && ProcMatch.idsFor(p.cmd).isEmpty() &&
                            !p.cmd.contains("androidvps", ignoreCase = true)
                    }
            }
            .sortedBy { it.key }
        for ((port, pid) in generic) {
            if (services.any { it.port == port }) continue
            val proc = probe.procs.firstOrNull { it.pid == pid } ?: continue
            val name = detectedAppName(probe, pid, proc.name)
            services += ServiceUi(
                id = "det-$port",
                label = name,
                detail = "auto-detected · ${proc.name} · :$port",
                port = port,
                status = SvcStatus.RUNNING,
                pid = pid,
                origin = "detected",
                autoStart = false,
            )
        }
        val inAppBot = TelegramBotService.running.value
        val externalBot = lastProbe.hermesGatewayRunning && lastProbe.hermesTelegramConnected &&
            lastProbe.hermesGatewayPid != null
        val appBotEnabled = settings.getInt("bot_enabled", 1) == 1
        if (appBotEnabled || externalBot) {
            services += ServiceUi(
                id = "bot",
                label = "Bot",
                detail = when {
                    inAppBot && externalBot -> "Telegram · in-app + Hermes gateway"
                    inAppBot -> "Telegram · long polling · " + bot.mode
                    externalBot -> "Telegram · Hermes gateway (existing)"
                    else -> "Telegram · long polling · " + bot.mode
                },
                port = null,
                status = if (inAppBot || externalBot) SvcStatus.RUNNING else SvcStatus.STOPPED,
                pid = if (externalBot) lastProbe.hermesGatewayPid else null,
                autoStart = appBotEnabled || externalBot,
                origin = "managed",
            )
        }
        val portByPid = probe.portOwners.entries.associate { (port, pid) -> pid to port }
        val processes = probe.procs.sortedBy { it.pid }.map { p ->
            ProcessUi(
                pid = p.pid,
                cmd = p.cmd.trim(),
                port = portByPid[p.pid],
                serviceId = ProcMatch.idsFor(p.cmd).firstOrNull { it in knownIds },
            )
        }
        _state.update {
            it.copy(
                services = services,
                processes = processes,
                running = probe.chrootPid != null || probe.procs.isNotEmpty(),
                chrootPid = probe.chrootPid,
                rootGranted = true,
                rootManager = Root.manager().orEmpty(),
                rootfsPath = probe.rootfsPath,
                rootfsReady = probe.rootfsReady,
                osName = probe.osName ?: _state.value.osName,
                phase = if (probe.rootfsReady) Rootfs.Phase.Ready else it.phase,
                rebootAutostart = probe.rebootAutostart,
                stackInstalled = if (probe.rootfsReady) fs.exists("root/.avps-stack") else false,
                localIp = localIp(),
            )
        }
    }

    private fun buildDefs(probe: Probe): List<ServiceDef> {
        if (!probe.rootfsReady) return emptyList()
        val defs = mutableListOf<ServiceDef>()
        if (settings.webServer == "caddy" && probe.hasCaddy) {
            defs += ServiceDef("caddy", "Caddy", "Web server · port 8088", 8088, listOf("caddy"))
        } else if (probe.hasNginx) {
            defs += ServiceDef("nginx", "nginx", "Web server · port 8088", 8088, listOf("nginx"), autoStart = true)
        }
        if (probe.hasTinyauth) {
            defs += ServiceDef(
                "tinyauth", "Tinyauth", "Auth gate · port 3000",
                PrivateDashboardManager.TINYAUTH_PORT, listOf("tinyauth"), autoStart = true,
            )
        }
        if (probe.hasNginx || probe.hasCaddy) {
            val proxyCaddy = funnelProxyUsesCaddy(probe)
            defs += ServiceDef(
                FunnelProxyManager.SERVICE_ID, "Funnel Proxy",
                "Reverse proxy · port ${FunnelProxyManager.PROXY_PORT}",
                FunnelProxyManager.PROXY_PORT,
                listOf(if (proxyCaddy) "caddy" else "nginx"),
                autoStart = true,
                endpoint = "http://127.0.0.1:${FunnelProxyManager.PROXY_PORT}",
            )
        }
        phpBinary(probe)?.let { bin ->
            val ver = runtimes.defaultVersion(RuntimeKind.PHP) ?: "default"
            defs += ServiceDef(
                "php", "PHP-FPM", "FastCGI · /run/php/php$ver-fpm.sock", null, listOf(bin),
                autoStart = true,
            )
        }
        if (probe.hasAppDemo) {
            val port = demoNodePort(probe)
            defs += ServiceDef(
                "node", "Node.js", "Demo app · port $port", port,
                listOf("node"), autoStart = true,
                endpoint = "http://127.0.0.1:$port",
            )
        }
        if (probe.hasMariaDb) {
            defs += ServiceDef("mariadb", "MariaDB", "SQL · port 3306", 3306, listOf("mariadbd"))
        }
        if (probe.hasPostgres) {
            defs += ServiceDef("postgres", "PostgreSQL", "SQL · port 5432", 5432, listOf("postgres"))
        }
        if (schedules.cronInstalled && schedules.jobs.value.any { it.enabled }) {
            defs += ServiceDef("cron", "Cron", "Scheduled jobs", null, listOf("cron"), autoStart = true)
        }
        if (probe.hasSsh) {
            defs += ServiceDef(
                "ssh", "OpenSSH", "Remote shell · port ${settings.sshPort}", settings.sshPort,
                listOf("sshd"), autoStart = true,
            )
        }
        if (projects.state.value.any { it.enabled && it.isWorker } && probe.hasSupervisor) {
            defs += ServiceDef("supervisord", "Supervisor", "Workers", null, listOf("supervisord"), autoStart = true)
        }
        probe.hermesVersion?.let { version ->
            defs += ServiceDef(
                "hermes", "Hermes AI", "Nous Research agent · gateway", null,
                listOfNotNull(probe.hermesBin), autoStart = true,
                endpoint = null,
            )
        }
        probe.nineRouterVersion?.let { version ->
            defs += ServiceDef(
                "9router", "9Router", "AI router · port 20128 ($version)", 20128,
                listOf("9router"), autoStart = true,
                endpoint = "http://127.0.0.1:20128",
            )
        }
        if (token().isNotBlank()) {
            defs += ServiceDef("tunnel", "Cloudflare Tunnel", "Connector · token", null, listOf("cloudflared"), autoStart = true)
        }
        if (probe.tailscaleVersion != null) {
            Root.mkdirs(paths.rootfsPath.trimEnd('/') + "/run/tailscale")
            defs += ServiceDef("tailscaled", "Tailscale", "Mesh VPN · userspace", null,
                listOf("tailscaled"), autoStart = true)
        }
        if (probe.ngrokVersion != null) {
            defs += ServiceDef("ngrok", "ngrok", "Tunnels · :4040", 4040,
                listOf("ngrok"), autoStart = false)
        }
        if (sharing.sambaInstalled()) {
            defs += ServiceDef(
                "samba", "Samba", "SMB shares · :${SharingManager.SAMBA_PORT}",
                SharingManager.SAMBA_PORT, listOf("smbd"), autoStart = true,
            )
        }
        if (sharing.fileHomeInstalled()) {
            defs += ServiceDef(
                "filehome", "FileHome", "Web files · :${SharingManager.FILEHOME_PORT}",
                SharingManager.FILEHOME_PORT, listOf("filebrowser"), autoStart = true,
                endpoint = "http://127.0.0.1:${SharingManager.FILEHOME_PORT}",
            )
        }
        if (probe.aiPocketInstalled) {
            defs += ServiceDef(
                "aipocket", "AI Pocket", "Web app · port 8080", 8080,
                listOf("python3"), autoStart = true, endpoint = "http://127.0.0.1:8080",
            )
        }
        // Apps adopted from auto-detection keep a det-<port> definition on disk.
        // Pre-existing installs (e.g. a hand-installed FileBrowser) land here too, so they
        // are managed with their real command/workdir/port instead of app defaults.
        for (id in probe.definitions.filter { it.startsWith("det-") }) {
            if (defs.any { it.id == id }) continue
            val port = id.removePrefix("det-").toIntOrNull()
            val pid = port?.let { probe.portOwners[it] }
            val label = detectedAppName(probe, pid, "App")
            defs += ServiceDef(
                id, label, "Adopted app · port ${port ?: 0}", port,
                emptyList(), autoStart = true,
                endpoint = port?.let { "http://127.0.0.1:$it" },
            )
        }
        if (probe.paperVersion != null) {
            defs += ServiceDef("paper", "PaperMC", "Minecraft · :25565", 25565,
                listOf("java"), autoStart = true, endpoint = "http://127.0.0.1:25565")
        }
        for (project in projects.state.value.filter { it.enabled && it.hasProcess }) {
            defs += ServiceDef(
                id = project.serviceId,
                label = project.name,
                detail = "${project.runtime.label} · port ${project.port}",
                port = project.port,
                argv = projects.processArgv(project),
                env = projects.processEnv(project),
                workdir = project.path,
                autoStart = true,
            )
        }
        return defs
    }

    fun reconcile() {
        ensureServiceDefs()
        _state.update { state ->
            state.copy(services = buildDefs(lastProbe).map { def ->
                val running = lastProbe.isRunning(def.id)
                state.services.firstOrNull { it.id == def.id }?.copy(
                    label = def.label,
                    detail = def.detail,
                    port = def.port,
                    status = if (running) SvcStatus.RUNNING else SvcStatus.STOPPED,
                    lanAccess = lanAccessFor(def.id, def.port),
                    lanToggleable = lanToggleable(def.id),
                ) ?: ServiceUi(
                    id = def.id,
                    label = def.label,
                    detail = def.detail,
                    port = def.port,
                    autoStart = lastProbe.isEnabled(def.id) || def.autoStart,
                    endpoint = def.endpoint,
                    lanAccess = lanAccessFor(def.id, def.port),
                    lanToggleable = lanToggleable(def.id),
                )
            })
        }
    }

    // ---- settings / misc ----------------------------------------------------------------

    // ---- v2 features: Samba, FileHome, Telegram bot --------------------------------------

    private fun secret(key: String): String =
        runCatching { secrets.getString(key, "").orEmpty() }.getOrDefault("")

    private fun putSecret(key: String, value: String) {
        runCatching { secrets.edit().putString(key, value).apply() }
    }

    fun botToken(): String = secret("bot_token")
    fun botAdminChatId(): String = secret("bot_admin_chat_id")
    fun botApiKey(): String = secret("bot_ai_api_key")
    fun sambaPassword(): String = secret("samba_password")
    fun fileHomePassword(): String = secret("filehome_password")

    fun enabledShares(): List<ShareEntry> {
        val on = settings.getString("samba_shares", "root,sdcard").split(',').filter { it.isNotBlank() }.toSet()
        return SharingManager.presets().filter { it.key in on }
    }

    /** Starts a freshly configured service and fails loudly when it does not stay up. */
    private suspend fun startAndVerify(id: String): Result<Unit> {
        if (!_state.value.running) return Result.success(Unit)
        if (startServiceNow(id)) return Result.success(Unit)
        val last = readLog(id, 4).lines().lastOrNull { it.isNotBlank() }
        return Result.failure(
            IllegalStateException(if (last != null) "$id did not start: $last" else "$id did not start. Check its log."),
        )
    }

    /**
     * Runs a Samba/FileHome operation as a controller-scoped job so leaving the screen or
     * rotating the phone cannot cancel it silently. Progress and the final error stay visible.
     */
    private fun startSharingJob(
        tag: String,
        label: String,
        startMessage: String,
        afterSuccess: String,
        block: suspend (step: (String) -> Unit) -> Result<Unit>,
    ) {
        if (_state.value.installs[tag]?.running == true) {
            logActivity("$label is busy — wait for the current operation to finish")
            return
        }
        scope.launch {
            setJob(tag, label) { InstallJob(tag, label, running = true, log = listOf(startMessage)) }
            logActivity("$label: $startMessage")
            val step: (String) -> Unit = { line ->
                val clean = line.trim()
                if (clean.isNotEmpty()) {
                    appendJobLog(tag, label, listOf(clean))
                    logActivity("$label: ${clean.take(150)}")
                }
            }
            val res = runCatching { block(step) }.getOrElse { Result.failure(it) }
            res.fold(
                {
                    appendJobLog(tag, label, listOf(afterSuccess))
                    finishJob(tag, label, 0, "$label ready")
                },
                { err ->
                    val msg = err.message ?: "Operation failed"
                    appendJobLog(tag, label, listOf(msg))
                    failJob(tag, label, msg)
                    logActivity("$label failed: ${msg.take(160)}")
                },
            )
            refreshState()
        }
    }

    /** One-click Samba install: apt install, write the shares, then start and verify. */
    fun installSamba(user: String, password: String, shares: List<String>) {
        startSharingJob("samba", "Samba", "Installing Samba (apt)…", "Installed and started. Open smb://<this phone> and sign in.") { step ->
            if (!ensureReady()) return@startSharingJob Result.failure(IllegalStateException("Root and Debian are required"))
            val cleanUser = user.trim().ifBlank { "avps" }
            val pw = password.trim().ifBlank { sambaPassword() }
            if (pw.isBlank()) return@startSharingJob Result.failure(IllegalStateException("Samba password is required"))
            val entries = SharingManager.presets().filter { it.key in shares }
            if (entries.isEmpty()) return@startSharingJob Result.failure(IllegalStateException("Enable at least one shared path"))
            step("Running apt-get install samba inside Debian…")
            var res = runCatching { sharing.installSamba { line -> step(line) }.getOrThrow() }
                .fold({ Result.success(Unit) }, { Result.failure(it) })
            if (res.isSuccess) {
                step("Writing smb.conf and account script…")
                res = sharing.configureSamba(entries, cleanUser, pw)
            }
            if (res.isSuccess) {
                settings.putString("samba_shares", shares.joinToString(","))
                settings.putString("samba_user", cleanUser)
                putSecret("samba_password", pw)
                ensureServiceDefs()
                reconcile()
                step("Starting smbd and verifying the process…")
                res = startAndVerify("samba")
            }
            res
        }
    }

    /** Saves the Samba config, mounts the selected paths and restarts smbd. */
    fun saveSamba(user: String, password: String, shares: List<String>) {
        startSharingJob("samba", "Samba", "Saving Samba settings and restarting smbd…", "Saved. Open smb://<this phone> and sign in.") { step ->
            if (!ensureReady()) return@startSharingJob Result.failure(IllegalStateException("Root and Debian are required"))
            val cleanUser = user.trim().ifBlank { "avps" }
            val pw = password.trim().ifBlank { sambaPassword() }
            if (pw.isBlank()) return@startSharingJob Result.failure(IllegalStateException("Samba password is required"))
            val entries = SharingManager.presets().filter { it.key in shares }
            if (entries.isEmpty()) return@startSharingJob Result.failure(IllegalStateException("Enable at least one shared path"))
            step("Writing smb.conf and account script…")
            val res = sharing.configureSamba(entries, cleanUser, pw)
            if (res.isFailure) return@startSharingJob res
            settings.putString("samba_shares", shares.joinToString(","))
            settings.putString("samba_user", cleanUser)
            putSecret("samba_password", pw)
            ensureServiceDefs()
            reconcile()
            if (_state.value.running) {
                step("Restarting smbd…")
                stopServiceNow("samba")
                delay(600)
            }
            startAndVerify("samba")
        }
    }

    fun installFileHome(root: String, user: String, password: String, activityLog: Boolean) {
        startSharingJob("filehome", "FileHome", "Installing FileHome (FileBrowser Quantum)…", "Installed and started. Open http://127.0.0.1:${SharingManager.FILEHOME_PORT} and sign in.") { step ->
            if (!ensureReady()) return@startSharingJob Result.failure(IllegalStateException("Root is not ready"))
            step("Preparing shared folder $root…")
            settings.ensureServiceLanAccess("filehome")
            val lanAccess = settings.serviceLanAccess("filehome")
            var res = sharing.installFileHome(root, user, password, activityLog, lanAccess) { line -> step(line) }
            if (res.isSuccess) {
                settings.putString("filehome_root", root)
                settings.putInt("filehome_activity", if (activityLog) 1 else 0)
                settings.putString("filehome_user", user.trim().ifBlank { "avps" })
                if (password.isNotBlank()) putSecret("filehome_password", password)
                ensureServiceDefs()
                reconcile()
                step("Starting FileHome and verifying port ${SharingManager.FILEHOME_PORT}…")
                res = startAndVerify("filehome")
            }
            res
        }
    }

    fun saveFileHome(root: String, user: String, password: String, activityLog: Boolean) {
        startSharingJob("filehome", "FileHome", "Saving FileHome settings and restarting…", "Saved. Open http://127.0.0.1:${SharingManager.FILEHOME_PORT} and sign in.") { step ->
            if (!ensureReady()) return@startSharingJob Result.failure(IllegalStateException("Root and Debian are required"))
            val cleanUser = user.trim().ifBlank { "avps" }
            val pw = password.trim().ifBlank { fileHomePassword() }
            if (pw.isBlank()) return@startSharingJob Result.failure(IllegalStateException("FileHome password is required"))
            step("Writing config.yaml…")
            settings.ensureServiceLanAccess("filehome")
            val res = sharing.configureFileHome(
                root, cleanUser, pw, activityLog, settings.serviceLanAccess("filehome"),
            )
            if (res.isFailure) return@startSharingJob res
            settings.putString("filehome_root", root)
            settings.putInt("filehome_activity", if (activityLog) 1 else 0)
            settings.putString("filehome_user", cleanUser)
            putSecret("filehome_password", pw)
            ensureServiceDefs()
            reconcile()
            if (_state.value.running) {
                step("Restarting FileHome…")
                stopServiceNow("filehome")
                delay(600)
            }
            startAndVerify("filehome")
        }
    }

    /** Persists bot settings; when [restart] is true the foreground service is restarted. */
    fun saveBot(
        enabled: Boolean,
        mode: String,
        token: String,
        adminChatId: String,
        bridge: Boolean,
        model: String,
        apiKey: String,
        workdir: String,
        notifyLifecycle: Boolean,
        alertStorage: Boolean,
        allowSystemCommands: Boolean,
    ) {
        settings.putInt("bot_enabled", if (enabled) 1 else 0)
        settings.putString(BotEngine.MODE_KEY, mode)
        settings.putInt("bot_hermes_bridge", if (bridge) 1 else 0)
        settings.putString(BotEngine.MODEL_KEY, model)
        settings.putString(BotEngine.WORKDIR_KEY, workdir.trim().ifBlank { "/root/hermes-workspace" })
        settings.putInt("bot_notify_lifecycle", if (notifyLifecycle) 1 else 0)
        settings.putInt("bot_alert_storage", if (alertStorage) 1 else 0)
        settings.putInt("bot_allow_system_commands", if (allowSystemCommands) 1 else 0)
        if (token.isNotBlank()) putSecret("bot_token", token.trim())
        if (adminChatId.isNotBlank()) putSecret("bot_admin_chat_id", adminChatId.trim())
        if (apiKey.isNotBlank()) putSecret("bot_ai_api_key", apiKey.trim())
        TelegramBotService.stop(ctx)
        if (enabled) {
            scope.launch {
                delay(700)
                if (bot.token.isNotBlank() && bot.adminChatId.isNotBlank()) {
                    val external = lastProbe.hermesGatewayRunning && lastProbe.hermesTelegramConnected &&
                        lastProbe.hermesGatewayPid != null
                    if (external && !TelegramBotService.running.value) {
                        logActivity("Bot already running via Hermes gateway — skipped duplicate poller")
                    } else {
                        TelegramBotService.start(ctx)
                    }
                } else {
                    logActivity("Bot token or admin chat ID is missing")
                }
                refreshState()
            }
        } else {
            scope.launch { refreshState() }
        }
        logActivity(if (enabled) "Bot saved · ${mode}" else "Bot disabled")
    }

    /** Sends a test message through getMe + sendMessage and reports the result in activity. */
    fun testBot() {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val me = bot.getMe() ?: error("getMe failed — check the token")
                    val chat = bot.adminChatId.toLongOrNull() ?: error("admin chat ID is not numeric")
                    bot.sendLong(chat, "Test from AndroidVPS · @$me\nMode: ${bot.mode} · Model: ${bot.model}")
                    me
                }
            }
            logActivity(
                if (res.isSuccess) "Bot OK · @${res.getOrNull()}"
                else "Bot test failed: ${res.exceptionOrNull()?.message}"
            )
        }
    }


    private suspend fun ensureReady(): Boolean {
        if (!Root.hasShell()) {
            val granted = Root.requestRoot()
            _state.update { it.copy(rootGranted = granted) }
            if (!granted) {
                logActivity("Root is required.")
                return false
            }
        }
        if (!rootfs.refreshInstalled()) {
            _state.update { it.copy(rootfsReady = false) }
            logActivity("No Debian rootfs at ${paths.rootfsPath}.")
            return false
        }
        _state.update { it.copy(rootfsReady = true, rootfsPath = paths.rootfsPath) }
        return true
    }

    fun setRootfsPath(path: String) {
        val clean = path.trimEnd('/')
        if (!Root.exists("$clean/etc/os-release")) {
            _state.update { it.copy(error = "$clean has no /etc/os-release") }
            return
        }
        adopt(clean)
    }

    fun token(): String = runCatching { secrets.getString("cf_token", "").orEmpty() }.getOrDefault("")

    fun setToken(value: String) {
        val token = value.trim()
        runCatching { secrets.edit().putString("cf_token", token).apply() }
        _state.update { it.copy(tokenSet = token.isNotBlank()) }
        ensureServiceDefs()
        reconcile()
        if (token.isNotBlank() && _state.value.running) startService("tunnel")
    }

    fun setWebServer(value: String) {
        if (value == settings.webServer) return
        settings.webServer = value
        _state.update { it.copy(webServer = value) }
        ensureServiceDefs()
        reconcile()
        if (_state.value.running) {
            stopService(if (value == "caddy") "nginx" else "caddy")
            startService(value)
        }
        logActivity("Web server set to $value")
    }

    fun setSshEnabled(enabled: Boolean) {
        if (enabled && !lastProbe.hasSsh) {
            _state.update { it.copy(error = "OpenSSH is not installed in Debian") }
            logActivity("SSH not enabled: OpenSSH is not installed in Debian")
            return
        }
        settings.sshEnabled = enabled
        _state.update { it.copy(sshEnabled = enabled) }
        ensureServiceDefs()
        reconcile()
        if (!enabled) stopService("ssh") else if (_state.value.running) startService("ssh")
        logActivity(if (enabled) "SSH enabled" else "SSH disabled")
    }

    fun setSshPasswordAuth(enabled: Boolean) {
        settings.sshPasswordAuth = enabled
        _state.update { it.copy(sshPasswordAuth = enabled) }
        ensureServiceDefs()
        if (settings.sshEnabled && _state.value.running) {
            stopService("ssh")
            startService("ssh")
        }
    }

    fun setSshPort(port: Int) {
        val safe = port.coerceIn(1024, 65535)
        settings.sshPort = safe
        _state.update { it.copy(sshPort = safe) }
        ensureServiceDefs()
        if (settings.sshEnabled && _state.value.running) {
            stopService("ssh")
            startService("ssh")
        }
    }

    fun mcpToken(): String {
        val existing = runCatching { secrets.getString("mcp_token", "").orEmpty() }.getOrDefault("")
        if (existing.isNotBlank()) return existing
        return regenerateMcpToken()
    }

    fun regenerateMcpToken(): String {
        val random = ByteArray(32)
        java.security.SecureRandom().nextBytes(random)
        val token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(random)
        runCatching { secrets.edit().putString("mcp_token", token).apply() }
        return token
    }

    fun setMcpEnabled(enabled: Boolean) {
        settings.mcpEnabled = enabled
        _state.update { it.copy(mcpEnabled = enabled) }
        if (enabled) {
            startMcp()
            logActivity("MCP server enabled")
        } else {
            stopMcp()
            logActivity("MCP server disabled")
        }
    }

    fun setMcpPort(port: Int) {
        val safe = port.coerceIn(1024, 65535)
        if (safe == settings.mcpPort) return
        settings.mcpPort = safe
        _state.update { it.copy(mcpPort = safe) }
        if (settings.mcpEnabled) startMcp()
    }

    fun setMcpAllowLan(enabled: Boolean) {
        if (enabled == settings.mcpAllowLan) return
        settings.mcpAllowLan = enabled
        _state.update { it.copy(mcpAllowLan = enabled) }
        if (settings.mcpEnabled) startMcp()
        logActivity(if (enabled) "MCP server opened to the LAN" else "MCP server is loopback-only")
    }

    fun setMcpAllowShell(enabled: Boolean) {
        settings.mcpAllowShell = enabled
        _state.update { it.copy(mcpAllowShell = enabled) }
        logActivity(if (enabled) "MCP shell tool enabled" else "MCP shell tool disabled")
    }

    private fun startMcp() {
        val error = mcp.start(settings.mcpPort, settings.mcpAllowLan)
        _state.update {
            it.copy(mcpRunning = mcp.running.value, mcpEndpoint = mcp.endpoint.value, mcpError = error)
        }
    }

    private fun stopMcp() {
        mcp.stop()
        _state.update { it.copy(mcpRunning = false, mcpEndpoint = null, mcpError = null) }
    }

    /** Wipes the active tree. Only offered while the server is stopped. */
    fun reset() {
        stopAll()
        closeProjectTerminals()
        val target = paths.rootfsPath.trimEnd('/')
        rootfsJob = scope.launch {
            _state.update { it.copy(installing = true, phase = Rootfs.Phase.Absent) }
            lock.stop()
            val removed = Root.removeUnlessMounted(target)
            if (!removed.ok) {
                _state.update { it.copy(installing = false) }
                logActivity(
                    if (removed.code == 3) "Not removed: something is still mounted in $target. Reboot and retry."
                    else "Could not remove $target",
                )
                refreshState()
                return@launch
            }
            projects.clear()
            Root.exec("rm -rf ${Root.q("$target.staging")}")
            runCatching { File(paths.tmp, "debian-arm64.tar.xz").delete() }
            rootfs.installed = false
            _state.update {
                ServerState(
                    tokenSet = token().isNotBlank(),
                    localIp = localIp(),
                    rootfsPath = paths.rootfsPath,
                    rootGranted = it.rootGranted,
                    activity = listOf("Root filesystem removed."),
                )
            }
            logActivity("Removed $target")
            refreshState()
        }
    }

    fun exportLogs(): String = buildString {
        appendLine("AndroidVPS diagnostics")
        appendLine("root=${Root.isRoot()} rootfs=${paths.rootfsPath} ready=${lastProbe.rootfsReady}")
        appendLine("chrootPid=${lastProbe.chrootPid} rebootAutostart=${lastProbe.rebootAutostart}")
        appendLine("os=${lastProbe.osName}")
        appendLine("ip=${_state.value.localIp}")
        appendLine()
        appendLine("== services ==")
        for (service in _state.value.services) {
            appendLine(
                "${service.id} status=${service.status} port=${service.port} " +
                    "autostart=${service.autoStart} pid=${lastProbe.servicePids[service.id]}",
            )
        }
        appendLine()
        appendLine("== boot log ==")
        Root.readText("${paths.rootfsPath.trimEnd('/')}/etc/vps/boot.log")?.lines()
            ?.takeLast(60)?.forEach { appendLine(it) }
        appendLine()
        appendLine("== activity ==")
        _state.value.activity.forEach(::appendLine)
        appendLine()
        appendLine("== installs ==")
        _state.value.installs.values.forEach { job ->
            appendLine("-- ${job.tag}: ${job.label} running=${job.running} error=${job.error} --")
            job.log.takeLast(40).forEach(::appendLine)
        }
        appendLine()
        appendLine("== projects ==")
        for (project in projects.state.value) {
            appendLine(
                "${project.name} runtime=${project.runtime.key} version=${project.version} " +
                    "mode=${project.mode.key} port=${project.port} enabled=${project.enabled} path=${project.path}",
            )
        }
    }

    // ---- project terminals --------------------------------------------------------------

    fun projectTerminal(project: Project): TerminalSession = synchronized(projectTerminals) {
        projectTerminals.getOrPut(project.id) {
            TerminalSession(
                chroot = chroot,
                paths = paths,
                title = "Project terminal · ${project.name}",
                workdir = project.path,
                login = false,
                env = { projects.find(project.id)?.let { projects.processEnv(it) } ?: emptyMap() },
            )
        }
    }

    fun closeProjectTerminal(id: String) {
        synchronized(projectTerminals) { projectTerminals.remove(id)?.close() }
    }

    private fun closeProjectTerminals() {
        synchronized(projectTerminals) {
            projectTerminals.values.forEach { it.close() }
            projectTerminals.clear()
        }
    }

    /** Roots for the CPU sampler: the app process plus every guest process we can see. */
    private fun serverRootPids(): List<Int> = buildList {
        add(android.os.Process.myPid())
        lastProbe.chrootPid?.let { add(it) }
        lastProbe.servicePids.values.forEach { add(it) }
    }

    private fun localIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    private fun logActivity(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _state.update { it.copy(activity = (it.activity + "$time  $message").takeLast(200)) }
    }

    // ---- install job tracking -----------------------------------------------------------

    private fun setJob(tag: String, label: String, update: (InstallJob) -> InstallJob) {
        _state.update { st ->
            val current = st.installs[tag] ?: InstallJob(tag, label)
            st.copy(installs = st.installs + (tag to update(current)))
        }
    }

    private fun appendJobLog(tag: String, label: String, lines: List<String>) {
        if (lines.isEmpty()) return
        setJob(tag, label) { it.copy(log = (it.log + lines).takeLast(300)) }
    }

    private fun failJob(tag: String, label: String, error: String) {
        setJob(tag, label) {
            it.copy(running = false, error = error, finishedAt = System.currentTimeMillis())
        }
        logActivity("$label: $error")
    }

    private fun finishJob(tag: String, label: String, code: Int, onSuccess: String? = null) {
        if (code == 0) {
            setJob(tag, label) {
                it.copy(running = false, error = null, finishedAt = System.currentTimeMillis())
            }
            if (onSuccess != null) logActivity(onSuccess)
            return
        }
        val existing = _state.value.installs[tag]?.error?.takeIf { it.isNotBlank() }
        val last = _state.value.installs[tag]?.log?.lastOrNull { it.isNotBlank() }
        val base = if (code == -1) "Installer stopped before reporting an exit code." else "Installer failed (exit $code)."
        val message = existing ?: if (last != null) "$base Last output: ${last.take(180)}" else base
        setJob(tag, label) {
            it.copy(running = false, error = message, finishedAt = System.currentTimeMillis())
        }
        logActivity("$label failed (exit $code)")
    }

    /**
     * Follows a spawned installer log until it exits, publishing every line into
     * [ServerState.installs] so the UI stays in sync. Returns the exit code, or -1 when
     * the installer never started / went silent for too long.
     */
    private suspend fun streamInstallJob(
        tag: String,
        label: String,
        logPath: String,
        donePath: String,
        pid: Int,
    ): Int {
        if (pid <= 0) {
            setJob(tag, label) {
                it.copy(
                    running = false,
                    error = "Could not start the installer process.",
                    finishedAt = System.currentTimeMillis(),
                )
            }
            logActivity("$label: could not start installer")
            return -1
        }
        setJob(tag, label) { InstallJob(tag, label, running = true) }
        var read = 0
        var quiet = 0
        while (scope.isActive) {
            delay(600)
            val lines = chroot.readLog(logPath, read)
            if (lines.isNotEmpty()) {
                read += lines.size
                quiet = 0
                val clean = lines.map { it.trimEnd() }.filter { it.isNotBlank() }
                if (clean.isNotEmpty()) {
                    appendJobLog(tag, label, clean)
                    clean.takeLast(2).forEach { logActivity("$label: ${it.take(150)}") }
                }
            } else {
                quiet++
                if (quiet >= 900) {
                    setJob(tag, label) {
                        it.copy(
                            running = false,
                            error = "No output for ~9 minutes — installer may be stuck. Tap Install to retry.",
                            finishedAt = System.currentTimeMillis(),
                        )
                    }
                    logActivity("$label: no output for ~9 minutes, stopped watching")
                    return -1
                }
            }
            val code = chroot.doneCode(donePath)
            if (code != null) {
                val tail = chroot.readLog(logPath, read)
                    .map { it.trimEnd() }.filter { it.isNotBlank() }
                if (tail.isNotEmpty()) {
                    appendJobLog(tag, label, tail)
                    tail.takeLast(2).forEach { logActivity("$label: ${it.take(150)}") }
                }
                return code
            }
        }
        return -1
    }

    /**
     * Reloads the last installer output from disk so a fresh app process still shows what
     * happened in a previous run (previously it vanished with the in-memory log).
     */
    private fun refreshInstallHistory() {
        val known = listOf(
            "stack" to "Server stack",
            "tailscale" to "Tailscale CLI",
            "ngrok" to "ngrok CLI",
            "paper" to "PaperMC",
            "filehome" to "FileHome",
            "samba" to "Samba",
        )
        for ((tag, label) in known) {
            if (_state.value.installs.containsKey(tag)) continue
            val work = paths.workDir(tag)
            val logFile = File(work, "$tag.log")
            if (!logFile.exists()) continue
            val rcFile = File(work, "$tag.rc")
            val rc = rcFile.takeIf { it.exists() }?.let { runCatching { it.readText().trim().toInt() }.getOrNull() }
            val lines = runCatching {
                logFile.readLines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(200)
            }.getOrDefault(emptyList())
            val error = when {
                rc == null -> "Last run did not finish (no exit code recorded). Check the log below."
                rc != 0 -> "Previous install failed (exit $rc)." +
                    (lines.lastOrNull()?.let { " Last output: ${it.take(180)}" } ?: "")
                else -> null
            }
            val job = InstallJob(
                tag = tag,
                label = label,
                running = false,
                log = lines,
                error = error,
                finishedAt = rcFile.takeIf { it.exists() }?.lastModified(),
            )
            _state.update { it.copy(installs = it.installs + (tag to job)) }
        }
    }

    companion object {
        private const val PROBE_INTERVAL = 2_000L
    }
}

/** Friendly label for a process matched by a fixed ProcMatch id (pre-existing install). */
private fun knownDetectedLabel(id: String, probe: Probe, pid: Int): String = when (id) {
    "nginx" -> "nginx"
    "php" -> "PHP-FPM"
    "node" -> "Node.js"
    "mariadb" -> "MariaDB"
    "postgres" -> "PostgreSQL"
    "hermes" -> "Hermes AI"
    "9router" -> "9Router"
    "tunnel" -> "Cloudflare Tunnel"
    "tailscaled" -> "Tailscale"
    "ngrok" -> "ngrok"
    "paper" -> "PaperMC"
    "samba" -> "Samba"
    "filehome" -> "FileHome"
    "aipocket" -> "AI Pocket"
    "supervisord" -> "Supervisor"
    else -> detectedAppName(probe, pid, id)
}

/** Friendly name for an auto-detected app: project folder first, executable name otherwise. */
private fun detectedAppName(probe: Probe, pid: Int?, fallback: String): String {
    val cwd = pid?.let { probe.cwdByPid[it] }.orEmpty()
    val rel = cwd.removePrefix(probe.rootfsPath.trimEnd('/')).trim('/')
    val dir = rel.substringAfterLast('/').takeIf {
        it.isNotBlank() && it !in setOf("root", "tmp", "data", "debian", "home", "var", "usr")
    }
    val raw = dir ?: fallback.substringBefore('.').ifBlank { "app" }
    val known = mapOf(
        "filehome" to "FileHome", "filebrowser" to "FileHome", "aipocket" to "AI Pocket",
        "9router" to "9Router", "hermes" to "Hermes AI", "tailscale" to "Tailscale",
        "nginx" to "nginx", "caddy" to "Caddy",
    )
    known[raw.lowercase()]?.let { return it }
    val upper = setOf("ai", "api", "vps", "ui", "cli", "ip", "http", "https", "ssh", "dns", "db", "sql", "vpn", "mc")
    return raw.split('-', '_', ' ', '.')
        .filter { it.isNotBlank() }
        .joinToString(" ") { w ->
            if (w.lowercase() in upper) w.uppercase() else w.replaceFirstChar { it.uppercaseChar() }
        }
        .ifBlank { "App" }
}
