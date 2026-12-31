package com.karuhundeveloper.androidvps.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ScheduledJob(
    val id: String,
    val name: String,
    val schedule: String,
    val command: String,
    val workdir: String,
    val enabled: Boolean,
    val createdAt: Long,
    /** True for entries discovered in Debian's cron files rather than stored in the app. */
    val external: Boolean = false,
    /** Where the entry lives, for display: /etc/crontab, /etc/cron.d/php, root crontab. */
    val origin: String = "app",
    val user: String = "root",
    val sourceFile: String = "",
)

/**
 * Cron-backed scheduled commands.
 *
 * The app can add jobs, written to `/etc/cron.d/avps-<id>` inside Debian, and it also reads
 * the tree's real cron state: `/etc/crontab`, `/etc/cron.d` and user crontabs under
 * `/var/spool/cron/crontabs`. Toggling, deleting or running an external entry edits or uses
 * that actual file, so the UI and the server never drift apart.
 *
 * Output for jobs run from the app is appended to `/root/.avps/logs/jobs/<id>.log`.
 *
 * Debian's cron is installed on demand the first time a job is added. The app supervises the
 * daemon through /usr/sbin/cron -f, so it starts and stops with the rest of the stack.
 */
class ScheduleManager(
    private val paths: Paths,
    private val chroot: Chroot,
    private val rootfs: Rootfs,
) {
    private val store = File(paths.files, "schedules.json")
    private val gfs = GuestFs(paths)
    private val cronDir = "etc/cron.d"
    private val jobDir = "root/.avps/jobs"
    private val logDir = "root/.avps/logs/jobs"

    /** Jobs created in the app; schedules.json is their source of truth. */
    private var managed = emptyList<ScheduledJob>()
    /** Jobs parsed from the Debian cron files. */
    private var external = emptyList<ScheduledJob>()

    private val _jobs = MutableStateFlow<List<ScheduledJob>>(emptyList())
    private val _busy = MutableStateFlow<String?>(null)
    private val _message = MutableStateFlow<String?>(null)

    val jobs: StateFlow<List<ScheduledJob>> = _jobs.asStateFlow()

    /** "cron" while installing the package, or the job id while it runs manually. */
    val busy: StateFlow<String?> = _busy.asStateFlow()
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Called after the job list changes so the controller can start or stop the daemon. */
    var onChanged: (() -> Unit)? = null

    init {
        load()
        writeCronFiles()
        runCatching { refresh() }
    }

    val cronInstalled: Boolean
        get() = gfs.exists("usr/sbin/cron") || gfs.exists("usr/bin/cron")

    fun find(id: String): ScheduledJob? = _jobs.value.firstOrNull { it.id == id }

    /** Re-reads Debian's cron files and merges them with app-managed jobs. Call from IO. */
    fun refresh() {
        if (!gfs.exists("etc/cron.d") && !gfs.exists("etc/crontab")) {
            if (external.isNotEmpty()) {
                external = emptyList()
                publish()
            }
            return
        }
        recoverManaged()
        val found = mutableListOf<ScheduledJob>()
        parseFile("etc/crontab", hasUser = true)?.let { found += it }
        for (name in gfs.list(cronDir)) {
            if (name.startsWith(".") || name.startsWith("avps-")) continue
            parseFile("$cronDir/$name", hasUser = true)?.let { found += it }
        }
        for (name in gfs.list("var/spool/cron/crontabs")) {
            if (name.startsWith(".")) continue
            parseFile("var/spool/cron/crontabs/$name", hasUser = false)?.let { found += it }
        }
        external = found
        publish()
    }

    /** Refreshes from disk and reports how many jobs the app can now see. */
    suspend fun sync(): Int = withContext(Dispatchers.IO) {
        val before = _jobs.value.count { it.enabled }
        refresh()
        normalizeCronOwners()
        val count = _jobs.value.size
        _message.value = "Synced $count cron jobs from Debian."
        if (_jobs.value.count { it.enabled } != before) onChanged?.invoke()
        count
    }

    /** Chroot trees extracted by older installs may be owned by the app uid; cron ignores them. */
    private fun normalizeCronOwners() {
        val files = mutableListOf(gfs.abs("etc/crontab"))
        for (name in gfs.list(cronDir)) {
            if (name.startsWith(".")) continue
            files += gfs.abs("$cronDir/$name")
        }
        if (files.isEmpty()) return
        Root.exec("chown root:root " + files.joinToString(" ") { Root.q(it) } + " 2>/dev/null; true")
    }

    /** Validates and stores a new job. Installs cron first when needed. */
    suspend fun add(
        name: String,
        schedule: String,
        command: String,
        workdir: String,
    ): String? {
        val cleanName = name.trim()
        val cleanSchedule = schedule.trim().replace(Regex("\\s+"), " ")
        val cleanCommand = command.trim()
        val cleanWorkdir = workdir.trim().ifBlank { "/root" }
        validate(cleanName, cleanSchedule, cleanCommand, cleanWorkdir)?.let { return it }

        _busy.value = "cron"
        val installError = withContext(Dispatchers.IO) { ensureCron() }
        _busy.value = null
        if (installError != null) return installError

        val job = ScheduledJob(
            id = "j" + UUID.randomUUID().toString().replace("-", "").take(8),
            name = cleanName,
            schedule = cleanSchedule,
            command = cleanCommand,
            workdir = cleanWorkdir,
            enabled = true,
            createdAt = System.currentTimeMillis(),
        )
        managed = managed + job
        save()
        writeCronFiles()
        publish()
        _message.value = "Added ${job.name}."
        onChanged?.invoke()
        return null
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val job = find(id) ?: return
        if (job.external) {
            if (editExternal(job, enabled)) {
                refresh()
                _message.value = if (enabled) "Enabled ${job.name}." else "Paused ${job.name}."
                onChanged?.invoke()
            } else {
                _message.value = "Could not update ${job.sourceFile}."
            }
            return
        }
        managed = managed.map { if (it.id == id) it.copy(enabled = enabled) else it }
        save()
        writeCronFiles()
        publish()
        _message.value = if (enabled) "Enabled ${job.name}." else "Paused ${job.name}."
        onChanged?.invoke()
    }

    fun remove(id: String) {
        val job = find(id) ?: return
        if (job.external) {
            if (removeExternal(job)) {
                gfs.delete("$logDir/$id.log")
                gfs.delete("$logDir/$id.log.1")
                refresh()
                _message.value = "Deleted ${job.name}."
                onChanged?.invoke()
            } else {
                _message.value = "Could not update ${job.sourceFile}."
            }
            return
        }
        managed = managed.filterNot { it.id == id }
        save()
        writeCronFiles()
        gfs.delete("$logDir/$id.log")
        gfs.delete("$logDir/$id.log.1")
        publish()
        _message.value = "Deleted ${job.name}."
        onChanged?.invoke()
    }

    /** Runs the command immediately, appends to the same log, and returns the output. */
    suspend fun runNow(id: String): String = withContext(Dispatchers.IO) {
        val job = find(id) ?: return@withContext "Job not found."
        _busy.value = id
        val output = StringBuilder()
        val exit = runCatching {
            chroot.shell(
                "cd ${quote(job.workdir)} && { echo; echo \"== manual run " +
                    "$(date -Is)\"; ${job.command}; } 2>&1",
            ) { line -> output.appendLine(line) }
        }.getOrElse { error ->
            output.appendLine(error.message ?: error.toString())
            -1
        }
        val text = output.toString().trimEnd()
        appendLog(job, text, exit)
        _busy.value = null
        _message.value = "${job.name} finished with exit $exit."
        "exit $exit\n" + text.ifBlank { "(no output)" }
    }

    fun readLog(id: String, maxLines: Int = 80): List<String> {
        val text = gfs.readText("$logDir/$id.log") ?: return listOf("No runs yet.")
        return text.lines().takeLast(maxLines).ifEmpty { listOf("No runs yet.") }
    }

    /**
     * Rewrites `/etc/cron.d/avps-*` and their runner scripts to match the enabled managed
     * jobs, and removes files for deleted or paused jobs. External cron files are untouched.
     * Cron notices changed files within a minute.
     */
    fun writeCronFiles() {
        // rootfs.installed is only filled in after the first probe, and init() runs before it.
        if (!gfs.exists("etc")) return
        runCatching {
            gfs.mkdirs(cronDir)
            gfs.mkdirs(jobDir)
            gfs.mkdirs(logDir)
            val enabled = managed.filter { it.enabled }
            val keepCron = enabled.map { "avps-${it.id}" }.toSet()
            val keepScripts = enabled.map { "avps-${it.id}.sh" }.toSet()
            gfs.list(cronDir).forEach { name ->
                if (name.startsWith("avps-") && name !in keepCron) gfs.delete("$cronDir/$name")
            }
            gfs.list(jobDir).forEach { name ->
                if (name.startsWith("avps-") && name !in keepScripts) gfs.delete("$jobDir/$name")
            }
            for (job in enabled) {
                // Written through the root shell, so the files end up owned by root — cron
                // ignores files in /etc/cron.d owned by anyone else or writable by others.
                gfs.writeText("$jobDir/avps-${job.id}.sh", runnerScript(job), "755")
                gfs.writeText("$cronDir/avps-${job.id}", cronLine(job), "644")
            }
            // Overwriting an old file keeps its owner; force root in case it was chowned before.
            val owned = enabled.flatMap { listOf("$jobDir/avps-${it.id}.sh", "$cronDir/avps-${it.id}") }
            if (owned.isNotEmpty()) {
                Root.exec("chown root:root " + owned.joinToString(" ") { Root.q(gfs.abs(it)) } + " 2>/dev/null; true")
            }
        }
    }

    private fun publish() {
        _jobs.value = managed + external
    }

    private fun parseFile(relative: String, hasUser: Boolean): List<ScheduledJob>? {
        val text = gfs.readText(relative) ?: return null
        val lines = text.split("\n")
        val out = mutableListOf<ScheduledJob>()
        var index = 0
        for (raw in lines) {
            index++
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            var candidate = trimmed
            var disabled = false
            var forcedId: String? = null
            if (trimmed.startsWith(DISABLED_PREFIX)) {
                val rest = trimmed.removePrefix(DISABLED_PREFIX)
                val space = rest.indexOf(' ')
                if (space <= 0) continue
                forcedId = rest.substring(0, space)
                candidate = rest.substring(space + 1).trimStart()
                disabled = true
            }
            if (candidate.startsWith("#")) continue
            val entry = parseCronLine(candidate, relative, hasUser) ?: continue
            val id = forcedId ?: externalId(relative, index, candidate)
            val name = externalName(relative, entry.command, out.size + 1)
            out += ScheduledJob(
                id = id,
                name = name,
                schedule = entry.schedule,
                command = entry.command,
                workdir = entry.workdir,
                enabled = !disabled,
                createdAt = 0L,
                external = true,
                origin = originLabel(relative),
                user = entry.user,
                sourceFile = relative,
            )
        }
        return out
    }

    private data class CronEntry(val schedule: String, val user: String, val command: String, val workdir: String)

    private fun parseCronLine(text: String, relative: String, hasUser: Boolean): CronEntry? {
        val line = text.trim()
        if (line.startsWith("#")) return null
        // Environment assignments such as SHELL=/bin/sh or PATH=... are not jobs.
        if (Regex("^[A-Za-z_][A-Za-z0-9_]*\\s*=").containsMatchIn(line)) return null
        val defaultUser = if (hasUser) "root" else relative.substringAfterLast('/').ifBlank { "root" }
        val schedule: String
        var rest: String
        if (line.startsWith("@")) {
            val match = Regex("^(@[A-Za-z]+)\\s+(.*)$").find(line) ?: return null
            schedule = match.groupValues[1].lowercase(Locale.US)
            if (schedule !in SPECIAL_SCHEDULES) return null
            rest = match.groupValues[2].trimStart()
        } else {
            val match = Regex("^(\\S+)\\s+(\\S+)\\s+(\\S+)\\s+(\\S+)\\s+(\\S+)\\s+(.*)$").find(line) ?: return null
            val fields = (1..5).map { match.groupValues[it] }
            if (fields.any { !FIELD.matches(it) }) return null
            schedule = fields.joinToString(" ")
            rest = match.groupValues[6].trimStart()
        }
        val user: String
        val command: String
        if (hasUser) {
            val firstSpace = rest.indexOf(' ').let { if (it < 0) rest.indexOf('\t') else it }
            if (firstSpace <= 0) return null
            user = rest.substring(0, firstSpace).trim()
            command = rest.substring(firstSpace + 1).trimStart()
        } else {
            user = defaultUser
            command = rest
        }
        if (command.isBlank() || user.isBlank()) return null
        return CronEntry(schedule, user, command, "/root")
    }

    private fun externalId(relative: String, lineNo: Int, line: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest("$relative|$lineNo|$line".toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "x" + hex.take(10)
    }

    private fun externalName(relative: String, command: String, index: Int): String {
        val file = relative.substringAfterLast('/')
        return when {
            relative.startsWith("etc/cron.d/") -> if (index <= 1) file else "$file #$index"
            relative == "etc/crontab" -> "crontab · ${commandLabel(command)}"
            relative.startsWith("var/spool/cron/crontabs/") -> "$file · ${commandLabel(command)}"
            else -> commandLabel(command)
        }
    }

    private fun commandLabel(command: String): String {
        var c = command.trim().removePrefix("cd / && ").trim()
        while (true) {
            val m = Regex("^[A-Za-z_][A-Za-z0-9_]*=\\S*\\s+").find(c) ?: break
            c = c.removeRange(m.range).trimStart()
        }
        val paths = Regex("/[A-Za-z0-9._/-]+").findAll(c).map { it.value }.toList()
        val base = paths.lastOrNull()?.substringAfterLast('/')?.ifBlank { null }
        if (base != null) return base.take(36)
        val first = c.substringBefore(' ').substringBefore(';').substringBefore("&&")
        return first.ifBlank { c }.take(36)
    }

    private fun originLabel(relative: String): String = when {
        relative == "etc/crontab" -> "/etc/crontab"
        relative.startsWith("etc/cron.d/") -> "/etc/cron.d/${relative.substringAfterLast('/')}"
        relative.startsWith("var/spool/cron/crontabs/") ->
            "${relative.substringAfterLast('/')} crontab"
        else -> relative
    }

    private fun editExternal(job: ScheduledJob, enabled: Boolean): Boolean {
        val relative = job.sourceFile
        val text = gfs.readText(relative) ?: return false
        val lines = text.split("\n").toMutableList()
        var changed = false
        for (i in lines.indices) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.startsWith(DISABLED_PREFIX)) {
                val rest = trimmed.removePrefix(DISABLED_PREFIX)
                val space = rest.indexOf(' ')
                if (space <= 0) continue
                if (rest.substring(0, space) != job.id) continue
                if (enabled) {
                    lines[i] = rest.substring(space + 1).trimStart()
                    changed = true
                }
                break
            }
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (externalId(relative, i + 1, trimmed) == job.id) {
                if (!enabled) {
                    lines[i] = "$DISABLED_PREFIX${job.id} $trimmed"
                    changed = true
                }
                break
            }
        }
        if (!changed) return false
        writeExternal(relative, lines.joinToString("\n"))
        return true
    }

    private fun removeExternal(job: ScheduledJob): Boolean {
        val relative = job.sourceFile
        val text = gfs.readText(relative) ?: return false
        val lines = text.split("\n").toMutableList()
        var changed = false
        for (i in lines.indices) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.startsWith(DISABLED_PREFIX)) {
                val rest = trimmed.removePrefix(DISABLED_PREFIX)
                val space = rest.indexOf(' ')
                if (space > 0 && rest.substring(0, space) == job.id) {
                    lines.removeAt(i)
                    changed = true
                    break
                }
            } else if (trimmed.isNotEmpty() && !trimmed.startsWith("#") &&
                externalId(relative, i + 1, trimmed) == job.id
            ) {
                lines.removeAt(i)
                changed = true
                break
            }
        }
        if (!changed) return false
        writeExternal(relative, lines.joinToString("\n"))
        return true
    }

    private fun writeExternal(relative: String, content: String) {
        val mode = fileMode(relative)
        gfs.writeText(relative, content, mode)
        // /etc/crontab and /etc/cron.d files are ignored by cron unless owned by root.
        if (relative == "etc/crontab" || relative.startsWith("etc/cron.d/")) {
            Root.exec("chown root:root ${Root.q(gfs.abs(relative))} 2>/dev/null; true")
        }
    }

    private fun fileMode(relative: String): String {
        val result = Root.exec("stat -c %a ${Root.q(gfs.abs(relative))} 2>/dev/null")
        return result.text.trim().takeIf { it.matches(Regex("[0-7]{3,4}")) } ?: "644"
    }

    /**
     * If schedules.json is empty or stale but app-managed cron files are still present,
     * recover them from the runner scripts so cron and the UI stay in sync.
     */
    private fun recoverManaged() {
        val names = gfs.list(cronDir).filter { it.startsWith("avps-") }
        if (names.isEmpty()) return
        var changed = false
        for (name in names) {
            val id = name.removePrefix("avps-")
            if (id.isBlank() || managed.any { it.id == id }) continue
            val cronText = gfs.readText("$cronDir/$name") ?: continue
            val line = cronText.lines().map { it.trim() }
                .firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
            val match = Regex("^(.*?)\\s+root\\s+/bin/sh\\s+\\S+$").find(line) ?: continue
            val schedule = match.groupValues[1].trim()
            val script = gfs.readText("$jobDir/avps-$id.sh") ?: continue
            val scriptLines = script.lines()
            val jobName = scriptLines.firstOrNull { it.startsWith("# AndroidVPS scheduled job:") }
                ?.substringAfter(":").orEmpty().trim().ifBlank { "Recovered $id" }
            val cdLine = scriptLines.firstOrNull { it.trimStart().startsWith("cd ") && it.contains(" && ") }
                ?.trimStart() ?: continue
            val cdMatch = Regex("^cd '([^']*)' && (.*)$").find(cdLine) ?: continue
            managed = managed + ScheduledJob(
                id = id,
                name = jobName,
                schedule = schedule,
                command = cdMatch.groupValues[2],
                workdir = cdMatch.groupValues[1].ifBlank { "/root" },
                enabled = true,
                createdAt = 0L,
            )
            changed = true
        }
        if (changed) save()
    }

    /**
     * The script owns redirection and rotation, so a command can contain `%`, quotes, or
     * redirections without affecting crontab parsing.
     */
    private fun runnerScript(job: ScheduledJob): String = buildString {
        val log = logPath(job)
        appendLine("#!/bin/sh")
        appendLine("# AndroidVPS scheduled job: ${job.name.replace('\n', ' ')}")
        appendLine("export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
        appendLine("L=${quote(log)}")
        appendLine("mkdir -p /root/.avps/logs/jobs")
        appendLine("if [ -f \"\$L\" ] && [ \"\$(wc -c < \"\$L\")\" -gt 2097152 ]; then mv -f \"\$L\" \"\$L.1\"; fi")
        appendLine("{")
        appendLine("  echo")
        appendLine("  echo \"== cron \$(date -Is)\"")
        appendLine("  cd ${quote(job.workdir)} && ${job.command}")
        appendLine("} >> \"\$L\" 2>&1")
    }

    private fun cronLine(job: ScheduledJob): String = buildString {
        appendLine("# AndroidVPS scheduled job: ${job.name.replace('\n', ' ')}")
        appendLine("# Managed by the app. Edits to this file are overwritten.")
        appendLine("${job.schedule} root /bin/sh ${quote("/root/.avps/jobs/avps-${job.id}.sh")}")
    }

    private fun logPath(job: ScheduledJob): String = "/root/.avps/logs/jobs/${job.id}.log"

    private fun appendLog(job: ScheduledJob, text: String, exit: Int) {
        runCatching {
            gfs.mkdirs(logDir)
            val rel = "$logDir/${job.id}.log"
            val current = gfs.readText(rel).orEmpty()
            val kept = if (current.length > 2 * 1024 * 1024) {
                gfs.writeText("$logDir/${job.id}.log.1", current)
                ""
            } else {
                current
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            gfs.writeText(rel, kept + "\n== manual run $stamp\nexit $exit\n$text\n")
        }
    }

    /** Installs the Debian cron package. Returns an error message, or null on success. */
    private fun ensureCron(): String? {
        if (!gfs.exists("etc/os-release")) return "Install Debian first."
        if (cronInstalled) return null
        val output = StringBuilder()
        val code = runCatching {
            chroot.shell(
                "export DEBIAN_FRONTEND=noninteractive; " +
                    "apt-get update >/dev/null 2>&1; " +
                    "apt-get install -y --no-install-recommends cron",
            ) { line -> if (line.isNotBlank()) output.appendLine(line) }
        }.getOrElse { error ->
            output.appendLine(error.message ?: error.toString())
            -1
        }
        if (cronInstalled) return null
        val detail = output.toString().trim().takeLast(300)
        return if (detail.isBlank()) {
            "Could not install cron (exit $code)."
        } else {
            "Could not install cron: $detail"
        }
    }

    private fun validate(
        name: String,
        schedule: String,
        command: String,
        workdir: String,
    ): String? {
        if (name.isBlank()) return "Give the job a name."
        if (name.length > 48) return "Keep the name under 48 characters."
        if (schedule.isBlank()) return "Add a cron schedule."
        if (schedule.startsWith("@")) {
            if (schedule !in SPECIAL_SCHEDULES) {
                return "Use a five-field cron schedule or a preset like @reboot."
            }
        } else {
            val fields = schedule.split(' ')
            if (fields.size != 5 || fields.any { !FIELD.matches(it) }) {
                return "Use a five-field cron schedule, for example 0 3 * * *."
            }
        }
        if (command.isBlank()) return "Add the command to run."
        if (command.length > 1000) return "Keep the command under 1000 characters."
        if (command.contains('\n') || command.contains('\r')) return "The command must be one line."
        if (!workdir.startsWith("/") || workdir.contains("..") || !WORKDIR.matches(workdir)) {
            return "Working directory must be an absolute path inside Debian."
        }
        return null
    }

    private fun save() {
        val array = JSONArray()
        for (job in managed) {
            array.put(
                JSONObject().apply {
                    put("id", job.id)
                    put("name", job.name)
                    put("schedule", job.schedule)
                    put("command", job.command)
                    put("workdir", job.workdir)
                    put("enabled", job.enabled)
                    put("createdAt", job.createdAt)
                },
            )
        }
        runCatching { store.writeText(array.toString(2)) }
            .onFailure { _message.value = "Could not save jobs: ${it.message}" }
    }

    private fun load() {
        if (!store.exists()) return
        runCatching {
            val array = JSONArray(store.readText())
            managed = (0 until array.length()).mapNotNull { index ->
                val o = array.optJSONObject(index) ?: return@mapNotNull null
                ScheduledJob(
                    id = o.optString("id").ifBlank { "j" + index },
                    name = o.optString("name"),
                    schedule = o.optString("schedule"),
                    command = o.optString("command"),
                    workdir = o.optString("workdir", "/root").ifBlank { "/root" },
                    enabled = o.optBoolean("enabled", true),
                    createdAt = o.optLong("createdAt", 0L),
                )
            }
            publish()
        }.onFailure { _message.value = "Could not read jobs: ${it.message}" }
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    companion object {
        private const val DISABLED_PREFIX = "# avps-disabled:"
        private val FIELD = Regex("[0-9A-Za-z*/,._-]+")
        private val WORKDIR = Regex("^/[A-Za-z0-9._/-]*$")
        private val SPECIAL_SCHEDULES = setOf(
            "@reboot", "@yearly", "@annually", "@monthly", "@weekly", "@daily", "@midnight", "@hourly",
        )
    }
}
