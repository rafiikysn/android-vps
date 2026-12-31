package com.karuhundeveloper.androidvps.ui.v33

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.karuhundeveloper.androidvps.core.BotEngine
import com.karuhundeveloper.androidvps.core.ServerController
import com.karuhundeveloper.androidvps.core.ShareEntry
import com.karuhundeveloper.androidvps.core.SharingManager
import com.karuhundeveloper.androidvps.core.SvcStatus
import com.karuhundeveloper.androidvps.service.TelegramBotService
import com.karuhundeveloper.androidvps.ui.theme.vpsColors
import kotlinx.coroutines.launch

@Composable
fun V33Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    mono: Boolean = false,
    password: Boolean = false,
    numeric: Boolean = false,
) {
    val c = vpsColors()
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(placeholder, fontSize = 13.sp, color = c.muted) },
        textStyle = androidx.compose.ui.text.TextStyle(
            fontSize = if (mono) 12.5.sp else 13.5.sp,
            color = c.text,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.SansSerif,
        ),
        shape = RoundedCornerShape(14.dp),
        visualTransformation = if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number)
        else KeyboardOptions.Default,
        trailingIcon = if (password) {
            {
                Icon(
                    if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = if (visible) "Hide" else "Show",
                    tint = c.muted,
                    modifier = Modifier.clickable { visible = !visible }.size(20.dp),
                )
            }
        } else null,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = c.accent,
            unfocusedBorderColor = c.line,
            focusedContainerColor = c.surface2,
            unfocusedContainerColor = c.surface2,
            cursorColor = c.accent,
        ),
    )
}

@Composable
private fun FieldLabel(text: String) {
    val c = vpsColors()
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.text)
    Spacer(Modifier.height(7.dp))
}

@Composable
private fun Helper(text: String) {
    Text(text, fontSize = 11.5.sp, color = vpsColors().muted, modifier = Modifier.padding(top = 6.dp, start = 4.dp))
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = vpsColors().muted,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

// ---- Bot & Hermes -------------------------------------------------------------------------

@Composable
fun BotScreenV33(controller: ServerController, onBack: () -> Unit) {
    val c = vpsColors()
    val botRunning by TelegramBotService.running.collectAsStateWithLifecycle()
    val state by controller.state.collectAsStateWithLifecycle()
    val botSvc = state.services.firstOrNull { it.id == "bot" }
    val externalBot = botSvc?.detail?.contains("Hermes gateway") == true
    val anyBotRunning = botRunning || botSvc?.status == SvcStatus.RUNNING
    val s = controller.settings

    var enabled by remember { mutableStateOf(s.getInt("bot_enabled", 1) == 1) }
    var mode by remember { mutableStateOf(s.getString(BotEngine.MODE_KEY, "hermes_ai")) }
    var token by remember { mutableStateOf(controller.botToken()) }
    var admin by remember { mutableStateOf(controller.botAdminChatId()) }
    var bridge by remember { mutableStateOf(s.getInt("bot_hermes_bridge", 1) == 1) }
    var model by remember { mutableStateOf(s.getString(BotEngine.MODEL_KEY, "DeepSeek V4 Flash")) }
    var apiKey by remember { mutableStateOf(controller.botApiKey()) }
    var workdir by remember { mutableStateOf(s.getString(BotEngine.WORKDIR_KEY, "/root/hermes-workspace")) }
    var notify by remember { mutableStateOf(s.getInt("bot_notify_lifecycle", 1) == 1) }
    var alertStorage by remember { mutableStateOf(s.getInt("bot_alert_storage", 1) == 1) }
    var allowSystem by remember { mutableStateOf(s.getInt("bot_allow_system_commands", 1) == 1) }
    var modelPicker by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            V33BackBar("Settings", onBack)
            Spacer(Modifier.weight(1f))
            V33Pill(
                when {
                    externalBot && !botRunning -> "Running via Hermes gateway"
                    anyBotRunning -> "Service Running"
                    else -> "Service Stopped"
                },
                if (anyBotRunning) "ok" else "idle",
            )
        }
        Text("Bot", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(16.dp))

        SectionLabel("MASTER CONTROL")
        Spacer(Modifier.height(8.dp))
        V33Card {
            V33Row("Enable bot", "Foreground service · long polling",
                trailing = { V33Switch(enabled) { enabled = !enabled } })
            Spacer(Modifier.height(12.dp))
            V33Segmented(listOf("Basic", "Hermes AI"), if (mode == "basic") 0 else 1) {
                mode = if (it == 0) "basic" else "hermes_ai"
            }
            Helper("Basic runs slash commands only. Hermes AI forwards free text to the agent.")
            if (externalBot && !botRunning) {
                Helper("A Telegram bot is already connected inside the Hermes gateway. Status is synced from there; the in-app poller will not start twice.")
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("TELEGRAM CREDENTIALS")
        Spacer(Modifier.height(8.dp))
        V33Card {
            FieldLabel("Bot token")
            V33Field(token, { token = it }, "123456:ABC…", mono = true, password = true)
            Spacer(Modifier.height(14.dp))
            FieldLabel("Admin chat ID")
            V33Field(admin, { admin = it.onlyDigits() }, "e.g. 123456789", mono = true, numeric = true)
            Helper("Only this chat ID can send commands. Everything else is dropped.")
        }

        if (mode == "hermes_ai") {
            Spacer(Modifier.height(24.dp))
            SectionLabel("HERMES INTEGRATION")
            Spacer(Modifier.height(8.dp))
            V33Card {
                V33Row("Hermes bridge", "Free text goes to the Hermes CLI",
                    trailing = { V33Switch(bridge) { bridge = !bridge } })
                Spacer(Modifier.height(14.dp))
                FieldLabel("AI model")
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(c.surface2).border(1.dp, c.line, RoundedCornerShape(14.dp))
                        .clickable { modelPicker = !modelPicker }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(model, fontSize = 13.5.sp, color = c.text, modifier = Modifier.weight(1f))
                    Text("▾", fontSize = 14.sp, color = c.muted)
                }
                if (modelPicker) {
                    Spacer(Modifier.height(6.dp))
                    V33Card(padding = 6.dp) {
                        for (m in listOf("DeepSeek V4 Flash", "DeepSeek V4 Pro", "Local Hermes config")) {
                            V33Row(m, trailing = {
                                if (m == model) V33Pill("Selected", "accent") else V33Chip("Pick") {
                                    model = m
                                    modelPicker = false
                                }
                            }, onClick = { model = m; modelPicker = false })
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                FieldLabel("AI API key")
                V33Field(apiKey, { apiKey = it }, "sk-…", mono = true, password = true)
                Spacer(Modifier.height(14.dp))
                FieldLabel("Chroot workdir")
                V33Field(workdir, { workdir = it }, "/root/hermes-workspace", mono = true)
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("NOTIFICATIONS & CONTROLS")
        Spacer(Modifier.height(8.dp))
        V33Card {
            V33Row("Notify server lifecycle", "Send start/stop messages",
                trailing = { V33Switch(notify) { notify = !notify } })
            V33Divider()
            V33Row("Alert storage access", "Forward FileHome activity lines",
                trailing = { V33Switch(alertStorage) { alertStorage = !alertStorage } })
            V33Divider()
            V33Row("Allow system commands", "/sh, /apt, /restart",
                trailing = { V33Switch(allowSystem) { allowSystem = !allowSystem } })
        }

        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) {
                V33Button("Test Bot & Hermes", primary = false) { controller.testBot() }
            }
            Box(Modifier.weight(1f)) {
                V33Button("Save & Restart Service", primary = true) {
                    controller.saveBot(
                        enabled = enabled,
                        mode = mode,
                        token = token,
                        adminChatId = admin,
                        bridge = bridge,
                        model = model,
                        apiKey = apiKey,
                        workdir = workdir,
                        notifyLifecycle = notify,
                        alertStorage = alertStorage,
                        allowSystemCommands = allowSystem,
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

private fun String.onlyDigits(): String = filter { it.isDigit() }

// ---- Samba ---------------------------------------------------------------------------------

@Composable
fun SambaScreenV33(controller: ServerController, onBack: () -> Unit) {
    val c = vpsColors()
    val s = controller.settings
    val state by controller.state.collectAsStateWithLifecycle()
    val svc = state.services.firstOrNull { it.id == "samba" }
    val installed = svc != null
    val running = svc?.status == SvcStatus.RUNNING
    val job = state.installs["samba"]
    val busy = job?.running == true
    var selected by remember {
        mutableStateOf(
            s.getString("samba_shares", "root,sdcard")
                .split(',').filter { it.isNotBlank() }.toSet(),
        )
    }
    var user by remember { mutableStateOf(s.getString("samba_user", "avps")) }
    var password by remember { mutableStateOf(controller.sambaPassword()) }
    var message by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            V33BackBar("Settings", onBack)
            Spacer(Modifier.weight(1f))
            V33Pill(
                when { running -> "Running"; installed -> "Stopped"; else -> "Not installed" },
                when { running -> "ok"; installed -> "warn"; else -> "idle" },
            )
        }
        Text("Samba", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(16.dp))

        SectionLabel("SHARED PATHS")
        Spacer(Modifier.height(8.dp))
        V33Card {
            val presets = SharingManager.presets()
            presets.forEachIndexed { index, entry ->
                val on = entry.key in selected
                V33Row(
                    title = entry.name,
                    subtitle = entry.line(),
                    monoSubtitle = true,
                    trailing = {
                        V33Switch(on) {
                            selected = if (on) selected - entry.key else selected + entry.key
                        }
                    },
                )
                if (index != presets.lastIndex) V33Divider()
            }
            Helper("sdcard and Android / are bind-mounted into the chroot. smbd runs as root.")
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("CREDENTIALS")
        Spacer(Modifier.height(8.dp))
        V33Card {
            FieldLabel("User")
            V33Field(user, { user = it }, "avps", mono = true)
            Spacer(Modifier.height(14.dp))
            FieldLabel("Password")
            V33Field(password, { password = it }, "share password", mono = true, password = true)
        }

        Spacer(Modifier.height(24.dp))
        if (installed) {
            V33Button(if (busy) "Saving…" else "Save & Restart Samba", primary = true, modifier = Modifier.fillMaxWidth()) {
                if (!busy) {
                    if (password.isBlank()) {
                        message = "Password is required."
                    } else {
                        message = ""
                        controller.saveSamba(user, password, selected.toList())
                    }
                }
            }
        } else {
            V33Button(if (busy) "Installing…" else "Install Samba", primary = true, modifier = Modifier.fillMaxWidth()) {
                if (!busy) {
                    if (password.isBlank()) {
                        message = "Password is required."
                    } else {
                        message = ""
                        controller.installSamba(user, password, selected.toList())
                    }
                }
            }
            Helper("Runs apt-get install samba inside the chroot, then writes the shares and starts smbd.")
        }
        if (message.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(message, fontSize = 12.sp, color = c.bad)
        }
        if (job != null) {
            Spacer(Modifier.height(12.dp))
            V33InstallCard(job)
        }
        Spacer(Modifier.height(32.dp))
    }
}

private fun ShareEntry.line(): String =
    if (host == null || host == path) "$path (in chroot)"
    else if (readOnly) "$path · from $host (read-only)"
    else "$path · from $host"

private fun ShareEntry.subtitle(): String = when (key) {
    "root" -> "/root (chroot home)"
    "sdcard" -> "/sdcard · from /storage/emulated/0"
    "android" -> "/mnt/android · from / (read-only)"
    else -> "$path · from $host"
}

// ---- FileHome (FileBrowser Quantum) ---------------------------------------------------------

@Composable
fun FileHomeScreenV33(controller: ServerController, onBack: () -> Unit) {
    val c = vpsColors()
    val ctx = LocalContext.current
    val s = controller.settings
    val state by controller.state.collectAsStateWithLifecycle()
    val fhSvc = state.services.firstOrNull { it.id == "filehome" }
    val installed = fhSvc != null
    val running = fhSvc?.status == com.karuhundeveloper.androidvps.core.SvcStatus.RUNNING
    val job = state.installs["filehome"]
    val busy = job?.running == true
    var message by remember { mutableStateOf("") }
    var root by remember { mutableStateOf(s.getString("filehome_root", "/root")) }
    var activity by remember { mutableStateOf(s.getInt("filehome_activity", 1) == 1) }
    var user by remember { mutableStateOf(s.getString("filehome_user", "avps")) }
    var password by remember { mutableStateOf(controller.fileHomePassword()) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            V33BackBar("Settings", onBack)
            Spacer(Modifier.weight(1f))
            V33Pill(
                when { running -> "Running"; installed -> "Stopped"; else -> "Not installed" },
                when { running -> "ok"; installed -> "warn"; else -> "idle" },
            )
        }
        Text("FileHome", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(16.dp))

        SectionLabel("ROOT DIRECTORY")
        Spacer(Modifier.height(8.dp))
        V33Card {
            val roots = SharingManager.presets()
            roots.forEachIndexed { index, entry ->
                val on = root == entry.path
                V33Row(
                    title = entry.name,
                    subtitle = entry.subtitle(),
                    monoSubtitle = true,
                    trailing = {
                        if (on) V33Pill("Selected", "accent")
                        else V33Chip("Use") { root = entry.path }
                    },
                    onClick = { root = entry.path },
                )
                if (index != roots.lastIndex) V33Divider()
            }
            Helper("Same path as the Samba share — a file written from one shows up in the other.")
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("ACCESS")
        Spacer(Modifier.height(8.dp))
        V33Card {
            V33Row("Activity Viewer", "Log reads/writes and notify Telegram",
                trailing = { V33Switch(activity) { activity = !activity } })
            V33Divider()
            V33Row("Open in browser", "http://127.0.0.1:${SharingManager.FILEHOME_PORT}",
                monoSubtitle = true,
                onClick = {
                    runCatching {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:${SharingManager.FILEHOME_PORT}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
                trailing = { Text("↗", fontSize = 15.sp, color = c.muted) },
            )
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("LOGIN")
        Spacer(Modifier.height(8.dp))
        V33Card {
            FieldLabel("Username")
            V33Field(user, { user = it }, "avps", mono = true)
            Spacer(Modifier.height(14.dp))
            FieldLabel("Password")
            V33Field(password, { password = it }, "file browser password", mono = true, password = true)
        }

        Spacer(Modifier.height(24.dp))
        if (installed) {
            V33Button(if (busy) "Saving…" else "Save & Restart FileHome", primary = true, modifier = Modifier.fillMaxWidth()) {
                if (!busy) {
                    if (password.isBlank()) {
                        message = "Password is required."
                    } else {
                        message = ""
                        controller.saveFileHome(root, user.trim().ifBlank { "avps" }, password, activity)
                    }
                }
            }
        } else {
            V33Button(if (busy) "Installing…" else "Install FileHome", primary = true, modifier = Modifier.fillMaxWidth()) {
                if (!busy) {
                    val login = user.trim().ifBlank { "avps" }
                    if (password.isBlank()) {
                        message = "Username and password are required."
                    } else {
                        message = ""
                        controller.installFileHome(root, login, password, activity)
                    }
                }
            }
            Helper("Downloads the FileBrowser Quantum arm64 binary (about 28 MB) and writes config.yaml.")
        }
        if (message.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(message, fontSize = 12.sp, color = c.bad)
        }
        if (job != null) {
            Spacer(Modifier.height(12.dp))
            V33InstallCard(job)
        }
        Spacer(Modifier.height(32.dp))
    }
}
