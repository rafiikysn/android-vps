package com.vps.android.core

import android.content.Context
import android.content.Intent
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Exit code plus merged stdout/stderr of one root command. */
data class RootResult(val code: Int, val lines: List<String>) {
    val text: String get() = lines.joinToString("\n")
    val ok: Boolean get() = code == 0

    fun value(key: String): String? =
        lines.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim()
}

/**
 * The only entry point for privileged work.
 *
 * The root manager is whatever the user actually installed: Magisk, KernelSU, KernelSU-Next,
 * APatch or a plain su binary. None of them is assumed. `su` is tried from PATH first, then the
 * literal paths each manager uses, because APatch and KernelSU resolve `/system/bin/su` through
 * a kernel redirect that only succeeds on exec, not on stat.
 *
 * One long-lived root shell is kept so a probe costs a single round trip. A timed-out or dead
 * shell is thrown away and re-created on the next request instead of being cached as
 * "no root", which is how a slow grant dialog used to leave the app stuck without root.
 */
object Root {

    private val candidates = listOf(
        "su",
        "/system/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/adb/magisk/su",
        "/debug_ramdisk/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
    )

    @Volatile private var suPath: String? = null
    @Volatile private var managerName: String = ""
    @Volatile private var shell: Proc? = null
    private val lock = Any()
    private var lastFailure = 0L
    const val EOF_LINE = "__AVPS_SHELL_EOF__"

    /** The manager that granted root, or null when nothing is granted yet. */
    fun manager(): String? = managerName.ifBlank { null }

    /** Package name of an installed root manager, or null when none is visible. */
    fun installedManagerPackage(ctx: Context): String? {
        val pm = ctx.packageManager
        for (pkg in listOf(
            "me.bmax.apatch",
            "com.topjohnwu.magisk",
            "me.weishu.kernelsu",
            "com.rifsxd.ksunext",
        )) {
            val found = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() != null
            if (found) return pkg
        }
        return null
    }

    /** APatch never shows an su prompt; the user has to enable the app in its SuperUser tab. */
    fun isApatch(ctx: Context): Boolean = installedManagerPackage(ctx) == "me.bmax.apatch"

    /** Open the installed root manager so the user can grant access manually (APatch). */
    fun openManager(ctx: Context): Boolean {
        val pkg = installedManagerPackage(ctx) ?: return false
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { ctx.startActivity(intent) }.isSuccess
    }

    /** Path of the su binary/hook that worked, for the diagnostics card. */
    fun suBinary(): String? = suPath

    private class Proc(val process: Process) {
        val stdin = OutputStreamWriter(process.outputStream, Charsets.UTF_8)
        val queue = LinkedBlockingQueue<String>()
        @Volatile var dead = false

        init {
            Thread({
                try {
                    BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            queue.put(line)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    dead = true
                    runCatching { queue.put(Root.EOF_LINE) }
                }
            }, "avps-root-reader").apply { isDaemon = true }.start()
        }

        fun write(text: String): Boolean = runCatching {
            stdin.write(text)
            stdin.flush()
            true
        }.getOrDefault(false)

        fun kill() {
            runCatching { process.destroyForcibly() }
            dead = true
        }
    }

    /** True when a shell is usable right now. Never prompts and never blocks. */
    fun hasShell(): Boolean {
        val p = shell ?: return false
        return !p.dead && p.process.isAlive
    }

    /**
     * Asks the root manager for a grant, showing the Magisk/KernelSU/APatch prompt when needed.
     * Blocks while the user answers, so it must not run on the main thread.
     */
    suspend fun requestRoot(): Boolean = withContext(Dispatchers.IO) {
        if (hasShell()) return@withContext true
        ensureShell(prompt = true)
        hasShell()
    }

    /** True once the root manager has granted this app (kept for callers that only need a bool). */
    fun isRoot(): Boolean = hasShell()

    private fun ensureShell(prompt: Boolean = true): Boolean = synchronized(lock) {
        if (hasShell()) return true
        shell?.let { it.kill() }
        shell = null

        for (candidate in candidates) {
            val timeout = if (candidate == "su" || candidate == "/system/bin/su") 120_000L else 12_000L
            when (startOn(candidate, timeout)) {
                Grant.GRANTED -> return true
                // A su that launched and was denied/exited is the device's su: do not loop on
                // the other paths, that would only pop the manager dialog again.
                Grant.ANSWERED -> break
                Grant.MISSING -> Unit
            }
        }
        lastFailure = System.currentTimeMillis()
        false
    }

    private enum class Grant { GRANTED, ANSWERED, MISSING }

    private fun startOn(candidate: String, timeoutMs: Long): Grant {
        val process = runCatching {
            ProcessBuilder(candidate, "-c", "sh").redirectErrorStream(false).start()
        }.getOrNull() ?: return Grant.MISSING
        val proc = Proc(process)
        shell = proc
        val probe = run(
            proc,
            "id -u; [ -d /data/adb/ap ] && echo avps:APatch; " +
                "[ -d /data/adb/ksu ] && echo avps:KernelSU; " +
                "[ -d /data/adb/magisk ] && echo avps:Magisk; true",
            timeoutMs,
        )
        val uid = probe.lines.firstOrNull { it.trim().toIntOrNull() != null }?.trim()
        if (probe.code == 0 && uid == "0") {
            suPath = candidate
            managerName = probe.lines.firstOrNull { it.startsWith("avps:") }
                ?.removePrefix("avps:")?.trim().orEmpty()
            return Grant.GRANTED
        }
        proc.kill()
        shell = null
        return Grant.ANSWERED
    }

    private fun run(proc: Proc, command: String, timeoutMs: Long): RootResult {
        val mark = "__AVPS_DONE_${System.nanoTime()}_"
        val payload = "{\n$command\n} 2>&1\necho\necho $mark\$?\n"
        if (!proc.write(payload)) return RootResult(-1, listOf("!! shell write failed"))
        val out = ArrayList<String>()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) {
                proc.kill()
                shell = null
                return RootResult(-1, out + "!! timeout after ${timeoutMs}ms")
            }
            val line = proc.queue.poll(remaining, TimeUnit.MILLISECONDS) ?: continue
            if (line == Root.EOF_LINE) {
                proc.kill()
                shell = null
                return RootResult(-2, out + "!! root shell exited")
            }
            if (line.contains(mark)) {
                val tail = line.substringAfter(mark).trim()
                val code = tail.toIntOrNull() ?: -1
                val head = line.substringBefore(mark).trimEnd()
                if (head.isNotEmpty()) out += head
                return RootResult(code, out)
            }
            out += line
        }
    }

    fun exec(command: String, timeoutMs: Long = 30_000): RootResult = synchronized(lock) {
        val proc = shell
        if (proc == null || proc.dead || !proc.process.isAlive) {
            return RootResult(-1, listOf("!! no root shell"))
        }
        val t0 = System.currentTimeMillis()
        val out = run(proc, command, timeoutMs)
        val ms = System.currentTimeMillis() - t0
        if (ms > 2_000 || !out.ok) {
            android.util.Log.i("AndroidVPS", "root exec ${ms}ms code=${out.code} ${command.take(110).replace('\n', ' ')}")
        }
        out
    }

    /** Re-create the shared su shell if it died between commands. Blocks; call from IO only. */
    fun reconnect(): Boolean = synchronized(lock) { ensureShell(prompt = true) }

    /** Absolute path or plain token, single-quoted for the root shell. */
    fun q(value: String): String {
        require(!value.contains('\u0000')) { "NUL in path" }
        return "'" + value.replace("'", "'\\''") + "'"
    }

    fun exists(path: String): Boolean =
        exec("[ -e ${q(path)} ] && echo yes").lines.firstOrNull() == "yes"

    fun readText(path: String): String? {
        val result = exec("cat ${q(path)}")
        return if (result.code == 0) result.text else null
    }

    /** Writes a file as root. The payload travels base64-encoded so quotes and $ are safe. */
    fun writeText(path: String, content: String, mode: String = "644"): Boolean {
        val payload = Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val dir = path.substringBeforeLast('/', "/")
        val script = buildString {
            append("mkdir -p ${q(dir)} && ")
            append("printf %s ${q(payload)} | base64 -d > ${q(path)} && ")
            append("chmod $mode ${q(path)}")
        }
        return exec(script).ok
    }

    fun mkdirs(path: String): Boolean = exec("mkdir -p ${q(path)}").ok

    fun remove(path: String): Boolean = exec("rm -rf -- ${q(path)}").ok

    /**
     * rm -rf that refuses (exit 3) while anything is still mounted at or below [path], so a
     * bind mount such as /sdcard is never emptied by deleting the rootfs. Exit 4 means the
     * check could not run. Runs in a subshell so `exit` does not close the shared root shell.
     */
    fun removeUnlessMounted(path: String): RootResult = exec(
        """
        (
          t=$(readlink -f ${q(path)} 2>/dev/null)
          [ -n "${'$'}t" ] || t=${q(path)}
          [ "${'$'}t" != / ] || exit 4
          for f in /proc/self/mounts /proc/1/mounts; do
            [ -r "${'$'}f" ] || exit 4
            while read -r _ m _; do
              case "${'$'}m" in "${'$'}t"|"${'$'}t"/*) exit 3 ;; esac
            done < "${'$'}f"
          done
          rm -rf -- "${'$'}t"
        )
        """.trimIndent(),
    )

    fun chmod(path: String, mode: String): Boolean = exec("chmod $mode ${q(path)}").ok

    /**
     * Sends SIGKILL to a pid, its direct children and its process group.
     *
     * The chroot supervisor is started with `setsid`, so its pid is also its group id and a
     * group kill reaches every service it spawned. The child sweep covers processes that
     * daemonised into their own session.
     */
    fun killTree(pid: Int): Int {
        if (pid <= 1) return 0
        val script = """
            TARGET=${pid}
            PS=/data/local/tmp/.avps-kill-${'$'}${'$'}.txt
            TR=/data/local/tmp/.avps-tree-${'$'}${'$'}.txt
            ps -A -o PID,PPID > "${'$'}PS" 2>/dev/null
            awk -v root="${'$'}TARGET" '
              { par[${'$'}1]=${'$'}2; kids[${'$'}2]=kids[${'$'}2] " " ${'$'}1 }
              END {
                print root
                n=1; list[1]=root; seen[root]=1
                for(i=1;i<=n;i++){
                  m=split(kids[list[i]], a, " ")
                  for(j=1;j<=m;j++){
                    p=a[j]
                    if(p != "" && !(p in seen)){
                      seen[p]=1; n++; list[n]=p; print p
                    }
                  }
                }
              }' "${'$'}PS" > "${'$'}TR"
            while read -r p; do
              kill -9 "${'$'}p" 2>/dev/null
            done < "${'$'}TR"
            kill -9 -"${'$'}TARGET" 2>/dev/null
            rm -f "${'$'}PS" "${'$'}TR"
            echo ok
        """.trimIndent()
        return if (Root.exec(script).ok) 1 else 0
    }

    /**
     * Spawns an interactive root shell for the terminal tab.
     *
     * A terminal needs byte-level streaming in both directions, so it spawns the granted `su`
     * binary directly. Ordinary commands and installs go through [exec].
     */
    fun interactiveShell(command: String): Process? {
        if (!hasShell()) return null
        val preferred = suPath
        val list = listOfNotNull(preferred) + listOf(
            "su", "/system/bin/su", "/system/xbin/su", "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su", "/data/adb/magisk/su", "/sbin/su",
        )
        val su = list.firstOrNull { it == "su" || File(it).exists() } ?: "su"
        return runCatching {
            ProcessBuilder(su, "-c", command)
                .redirectErrorStream(true)
                .start()
        }.getOrNull()
    }
}
