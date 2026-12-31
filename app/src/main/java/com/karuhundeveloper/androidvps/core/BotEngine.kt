package com.karuhundeveloper.androidvps.core

import android.content.Context
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Telegram long-polling bot. Runs entirely on the Android side; every command is executed
 * inside the chroot (`chroot <rootfs> env DEBIAN_FRONTEND=noninteractive bash -lc "<cmd>"`)
 * so it can apt install/upgrade and touch the same filesystem Samba/FileHome expose.
 */
class BotEngine(
    private val ctx: Context,
    private val paths: Paths,
    private val settings: Settings,
    private val secrets: android.content.SharedPreferences,
) {
    companion object {
        const val MAX_MSG = 3800
        const val MAX_CHUNKS = 3
        const val SHELL_TIMEOUT_MS = 45_000L
        const val MODEL_KEY = "bot_ai_model"
        const val WORKDIR_KEY = "bot_workdir"
        const val MODE_KEY = "bot_mode"
        const val ADMIN_KEY = "bot_admin_chat_id"
        val KNOWN_COMMANDS = listOf(
            "/start", "/help", "/status", "/ip", "/sh <cmd>", "/apt <cmds>", "/services",
            "/restart <service>", "/upload <path>", "/storage",
        )
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val root get() = paths.rootfsPath.trimEnd('/')
    val token: String get() = runCatching { secrets.getString("bot_token", "").orEmpty() }.getOrDefault("")
    val adminChatId: String get() = runCatching { secrets.getString("bot_admin_chat_id", "").orEmpty() }.getOrDefault("")
    val apiKey: String get() = runCatching { secrets.getString("bot_ai_api_key", "").orEmpty() }.getOrDefault("")
    val mode: String get() = settings.getString(MODE_KEY, "hermes_ai")
    val bridgeEnabled: Boolean get() = settings.getInt("bot_hermes_bridge", 1) != 0
    val model: String get() = settings.getString(MODEL_KEY, "DeepSeek V4 Flash")
    val workdir: String get() = settings.getString(WORKDIR_KEY, "/root/hermes-workspace")
    val notifyLifecycle: Boolean get() = settings.getInt("bot_notify_lifecycle", 1) != 0
    val alertStorage: Boolean get() = settings.getInt("bot_alert_storage", 1) != 0
    val allowSystem: Boolean get() = settings.getInt("bot_allow_system_commands", 1) != 0

    // ---- HTTP plumbing -------------------------------------------------------------------

    private fun api(method: String, body: JSONObject? = null): JSONObject {
        val url = "https://api.telegram.org/bot$token/$method"
        val req = if (body == null) {
            Request.Builder().url(url).get().build()
        } else {
            Request.Builder().url(url)
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
        }
        http.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    fun getMe(): String? = runCatching {
        val r = api("getMe")
        if (r.optBoolean("ok")) r.optJSONObject("result")?.optString("username") else null
    }.getOrNull()

    private fun sendChatAction(chatId: Long, action: String = "typing") {
        runCatching {
            api("sendChatAction", JSONObject().put("chat_id", chatId).put("action", action))
        }
    }

    private fun sendMessageRaw(chatId: Long, text: String) {
        val body = JSONObject()
            .put("chat_id", chatId)
            .put("text", text)
            .put("disable_web_page_preview", true)
        api("sendMessage", body)
    }

    /** Splits a reply into at most 3 messages of 3800 chars; overflow becomes a .txt document. */
    suspend fun sendLong(chatId: Long, text: String) = withContext(Dispatchers.IO) {
        val clean = text.ifBlank { "(no output)" }
        val parts = splitMessage(clean, MAX_MSG)
        val messages = parts.take(MAX_CHUNKS)
        messages.forEachIndexed { index, chunk ->
            val prefix = if (parts.size > 1) "[${index + 1}/${parts.size}]\n" else ""
            sendMessageRaw(chatId, prefix + chunk.take(MAX_MSG - prefix.length))
        }
        if (parts.size > MAX_CHUNKS) {
            val remainder = parts.drop(MAX_CHUNKS).joinToString("\n")
            sendTextFile(chatId, "output.txt", remainder)
        }
    }

    private fun splitMessage(text: String, limit: Int): List<String> {
        val out = ArrayList<String>()
        var rest = text
        while (rest.length > limit) {
            var cut = rest.lastIndexOf('\n', limit)
            if (cut < limit / 2) cut = limit
            out.add(rest.substring(0, cut).trimEnd())
            rest = rest.substring(cut).trimStart('\n')
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out
    }

    private fun sendTextFile(chatId: Long, name: String, content: String) {
        runCatching {
            val tmp = File(ctx.cacheDir, name)
            tmp.writeText(content)
            val multi = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId.toString())
                .addFormDataPart(
                    "document", name,
                    tmp.asRequestBody("text/plain".toMediaType()),
                )
                .build()
            val req = Request.Builder()
                .url("https://api.telegram.org/bot$token/sendDocument")
                .post(multi).build()
            http.newCall(req).execute().close()
            tmp.delete()
        }
    }

    private fun downloadFile(fileId: String, suggestedName: String): File? = runCatching {
        val info = api("getFile", JSONObject().put("file_id", fileId))
        val path = info.optJSONObject("result")?.optString("file_path") ?: return null
        val url = "https://api.telegram.org/file/bot$token/$path"
        val dir = File(Environment.getExternalStorageDirectory(), "Download/TelegramBot")
        dir.mkdirs()
        val out = File(dir, suggestedName)
        http.newCall(Request.Builder().url(url).build()).execute().use { res ->
            res.body?.byteStream()?.use { input -> out.outputStream().use { input.copyTo(it) } }
        }
        out
    }.getOrNull()

    // ---- command execution ---------------------------------------------------------------

    private fun shellRaw(command: String, timeoutMs: Long = SHELL_TIMEOUT_MS): String {
        val script = "chroot ${Root.q(root)} /usr/bin/env PATH=/usr/sbin:/usr/bin:/sbin:/bin " +
            "DEBIAN_FRONTEND=noninteractive HOME=/root TERM=dumb /bin/bash -lc ${Root.q(command)}"
        val res = Root.exec(script, timeoutMs)
        val body = res.text.trim()
        return body.ifBlank { "(exit ${res.code})" }
    }

    private fun inWorkdir(command: String, timeoutMs: Long = SHELL_TIMEOUT_MS): String {
        val dir = workdir.ifBlank { "/root" }
        return shellRaw("cd ${Root.q(dir)} 2>/dev/null || cd /root; $command", timeoutMs)
    }

    private fun hermesReply(prompt: String): String {
        val bin = shellRaw("command -v hermes 2>/dev/null || true", 10_000)
            .lines().firstOrNull { it.startsWith("/") }?.trim()
        if (bin == null) return "Hermes is not installed inside the chroot."
        val modelArg = if (model.isNotBlank()) "--model ${Root.q(model)} " else ""
        val env = buildString {
            append("HOME=/root HERMES_HOME=/root/.hermes")
            if (apiKey.isNotBlank()) append(" OPENAI_API_KEY=${Root.q(apiKey)} HERMES_API_KEY=${Root.q(apiKey)}")
        }
        val cmd = "cd ${Root.q(workdir.ifBlank { "/root" })} 2>/dev/null || cd /root; " +
            "env DEBIAN_FRONTEND=noninteractive $env ${Root.q(bin)} chat -q ${Root.q(prompt)} $modelArg"
        val res = Root.exec("chroot ${Root.q(root)} /usr/bin/env PATH=/usr/sbin:/usr/bin:/sbin:/bin /bin/bash -lc ${Root.q(cmd)}", 120_000)
        val out = res.text.trim()
        return if (out.isBlank()) "(Hermes returned no output, exit ${res.code})" else out
    }

    private fun statusText(): String {
        val os = Root.readText("$root/etc/os-release")
            ?.lineSequence()
            ?.firstOrNull { it.startsWith("PRETTY_NAME=") }
            ?.substringAfter('=')?.trim('"') ?: "Linux"
        val uptime = shellRaw("uptime -p 2>/dev/null || uptime", 10_000).lineSequence().firstOrNull().orEmpty()
        val running = shellRaw("ps -eo comm= | sort -u | tr '\\n' ' '", 10_000)
        val df = shellRaw("df -h / /sdcard 2>/dev/null | tail -n +2", 10_000)
        return buildString {
            appendLine("AndroidVPS status")
            appendLine("Rootfs: $root")
            appendLine("OS: $os")
            appendLine("Uptime: $uptime")
            appendLine("Mode: $mode${if (mode == "hermes_ai" && bridgeEnabled) " · Hermes bridge" else ""}")
            appendLine()
            appendLine("Processes: ${running.take(400)}")
            appendLine()
            append(df)
        }.trim()
    }

    private fun localIp(): String {
        return runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .filter { !it.isLoopbackAddress && it is java.net.Inet4Address }
                .map { it.hostAddress.orEmpty() }
                .filter { it.isNotBlank() }
                .joinToString(", ")
        }.getOrDefault("unknown")
    }

    private fun servicesList(): String {
        val state = Root.exec(
            "for f in $root/etc/vps/services.d/*.conf; do [ -e \"\$f\" ] || continue; " +
                "id=\$(basename \"\$f\" .conf); " +
                "if pgrep -f \"\$id\" >/dev/null 2>&1; then echo \"\$id running\"; " +
                "else echo \"\$id stopped\"; fi; done",
            15_000,
        ).text.trim()
        return state.ifBlank { "(no service definitions yet)" }
    }

    private fun helpText(): String = buildString {
        appendLine("Commands:")
        appendLine("/status — host, rootfs, processes, disk")
        appendLine("/services — list supervised services")
        appendLine("/restart <name> — restart a service")
        appendLine("/ip — LAN addresses")
        if (allowSystem) {
            appendLine("/sh <command> — run inside the chroot")
            appendLine("/apt update|upgrade|install <pkg> — apt inside the chroot")
        }
        appendLine("/storage — last FileHome activity")
        if (mode == "hermes_ai" && bridgeEnabled) {
            appendLine()
            appendLine("Anything else is sent to Hermes ($model).")
        }
    }.trim()

    private fun storageActivity(): String {
        val lines = SharingManager(ctx, paths).activityLines(25)
        return if (lines.isEmpty()) "No FileHome activity yet." else lines.joinToString("\n")
    }

    /** Handles one text command and returns the reply (never null; empty means ignore). */
    suspend fun handleText(chatId: Long, text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("/")) {
            return if (mode == "hermes_ai" && bridgeEnabled) {
                withContext(Dispatchers.IO) { hermesReply(trimmed) }
            } else {
                "Basic mode: use /help to see available commands."
            }
        }
        val head = trimmed.substringBefore(' ')
        val arg = trimmed.substringAfter(' ', "").trim()
        return withContext(Dispatchers.IO) {
            when (head) {
                "/start", "/help" -> helpText()
                "/status" -> statusText()
                "/ip" -> localIp()
                "/services" -> servicesList()
                "/storage" -> storageActivity()
                "/restart" -> {
                    if (!allowSystem) return@withContext "System commands are disabled."
                    if (arg.isBlank()) return@withContext "Usage: /restart <service>"
                    val safe = arg.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
                    if (safe.isBlank()) return@withContext "Invalid service name"
                    inWorkdir(
                        "systemctl restart $safe 2>&1 || service $safe restart 2>&1 || " +
                            "(pkill -f $safe; sleep 1)",
                        30_000,
                    ).ifBlank { "Restarted $safe" }
                }
                "/sh" -> {
                    if (!allowSystem) return@withContext "System commands are disabled."
                    if (arg.isBlank()) return@withContext "Usage: /sh <command>"
                    inWorkdir(arg)
                }
                "/apt" -> {
                    if (!allowSystem) return@withContext "System commands are disabled."
                    val sub = arg.ifBlank { "update" }
                    shellRaw("DEBIAN_FRONTEND=noninteractive apt-get $sub", 300_000)
                }
                else -> "Unknown command. Try /help."
            }
        }
    }

    /** Handles media/document uploads by saving them into the phone's Download folder. */
    fun handleFile(chatId: Long, fileId: String, name: String): String {
        val saved = downloadFile(fileId, name)
        return if (saved != null) {
            "Saved to ${saved.absolutePath}"
        } else {
            "Could not download the file."
        }
    }

    // ---- long polling --------------------------------------------------------------------

    /**
     * Polls getUpdates until [stopped] returns true. Any update whose chat id is not the
     * configured admin id is dropped before it is even parsed into a command.
     */
    suspend fun pollLoop(stopped: () -> Boolean, onState: (Boolean, String?) -> Unit) {
        val admin = adminChatId.trim()
        if (token.isBlank()) {
            onState(false, "Bot token is missing")
            return
        }
        if (admin.isBlank()) {
            onState(false, "Admin chat ID is missing")
            return
        }
        var offset = 0L
        var error: String? = null
        while (!stopped()) {
            try {
                val body = JSONObject()
                    .put("offset", offset)
                    .put("timeout", 25)
                    .put("allowed_updates", JSONArray().put("message"))
                val res = withContext(Dispatchers.IO) { api("getUpdates", body) }
                if (!res.optBoolean("ok")) {
                    error = res.optString("description", "Telegram API error")
                    onState(true, error)
                    kotlinx.coroutines.delay(3_000)
                    continue
                }
                error = null
                onState(true, null)
                val updates = res.optJSONArray("result") ?: JSONArray()
                for (i in 0 until updates.length()) {
                    val upd = updates.optJSONObject(i) ?: continue
                    offset = maxOf(offset, upd.optLong("update_id") + 1)
                    val msg = upd.optJSONObject("message") ?: continue
                    val chat = msg.optJSONObject("chat") ?: continue
                    val chatId = chat.optLong("id")
                    if (chatId.toString() != admin) continue // silently drop strangers

                    val text = msg.optString("text", "")
                    when {
                        text.isNotBlank() -> {
                            sendChatAction(chatId)
                            val reply = runCatching { handleText(chatId, text) }
                                .getOrElse { "Error: ${it.message ?: it.javaClass.simpleName}" }
                            if (reply.isNotBlank()) sendLong(chatId, reply)
                        }
                        msg.has("photo") -> {
                            val photos = msg.optJSONArray("photo")
                            val largest = photos?.optJSONObject((photos.length() - 1).coerceAtLeast(0))
                            largest?.optString("file_id")?.let { id ->
                                sendChatAction(chatId, "upload_photo")
                                sendLong(chatId, handleFile(chatId, id, "photo_${msg.optLong("message_id")}.jpg"))
                            }
                        }
                        msg.has("document") || msg.has("audio") || msg.has("voice") -> {
                            val key = when {
                                msg.has("document") -> "document"
                                msg.has("audio") -> "audio"
                                else -> "voice"
                            }
                            val f = msg.optJSONObject(key)
                            val id = f?.optString("file_id").orEmpty()
                            if (id.isNotBlank()) {
                                val name = f?.optString("file_name").orEmpty()
                                    .ifBlank { "${key}_${msg.optLong("message_id")}" }
                                sendLong(chatId, handleFile(chatId, id, name))
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (stopped()) break
                error = e.message ?: e.javaClass.simpleName
                onState(true, error)
                kotlinx.coroutines.delay(3_000)
            }
        }
    }
}
