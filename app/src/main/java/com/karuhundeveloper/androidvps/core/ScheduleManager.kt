package com.karuhundeveloper.androidvps.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
)

/**
 * Cron-backed scheduled commands.
 *
 * Jobs are stored on the host in `files/schedules.json`. Every enabled job is written to
 * `/etc/cron.d/avps-<id>` inside Debian, so the stock `cron` daemon runs it while the server
 * is up. Output is appended to `/root/.avps/logs/jobs/<id>.log`, which the UI can show.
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
    }

    val cronInstalled: Boolean
        get() = gfs.exists("usr/sbin/cron") || gfs.exists("usr/bin/cron")

    fun find(id: String): ScheduledJob? = _jobs.value.firstOrNull { it.id == id }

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
        _jobs.value = _jobs.value + job
        save()
        writeCronFiles()
        _message.value = "Added ${job.name}."
        onChanged?.invoke()
        return null
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val job = find(id) ?: return
        _jobs.value = _jobs.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        save()
        writeCronFiles()
        _message.value = if (enabled) "Enabled ${job.name}." else "Paused ${job.name}."
        onChanged?.invoke()
    }

    fun remove(id: String) {
        val job = find(id) ?: return
        _jobs.value = _jobs.value.filterNot { it.id == id }
        save()
        writeCronFiles()
        gfs.delete("$logDir/$id.log")
        gfs.delete("$logDir/$id.log.1")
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
     * Rewrites `/etc/cron.d/avps-*` and their runner scripts to match the enabled jobs, and
     * removes files for deleted or paused jobs. Cron notices changed files within a minute.
     */
    fun writeCronFiles() {
        // rootfs.installed is only filled in after the first probe, and init() runs before it.
        if (!gfs.exists("etc")) return
        runCatching {
            gfs.mkdirs(cronDir)
            gfs.mkdirs(jobDir)
            gfs.mkdirs(logDir)
            val enabled = _jobs.value.filter { it.enabled }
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
        val fields = schedule.split(' ')
        if (fields.size != 5 || fields.any { !FIELD.matches(it) }) {
            return "Use a five-field cron schedule, for example 0 3 * * *."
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
        for (job in _jobs.value) {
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
            _jobs.value = (0 until array.length()).mapNotNull { index ->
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
        }.onFailure { _message.value = "Could not read jobs: ${it.message}" }
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    companion object {
        private val FIELD = Regex("^[0-9A-Za-z*/,\\-]+$")
        private val WORKDIR = Regex("^/[A-Za-z0-9._/-]*$")
    }
}
