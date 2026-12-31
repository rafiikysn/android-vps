package com.karuhundeveloper.androidvps.ui.v33

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karuhundeveloper.androidvps.core.PhantomKiller
import com.karuhundeveloper.androidvps.core.Updater
import com.karuhundeveloper.androidvps.core.PaperManager
import com.karuhundeveloper.androidvps.core.ServerController
import com.karuhundeveloper.androidvps.core.ServerState
import com.karuhundeveloper.androidvps.core.SvcStatus
import com.karuhundeveloper.androidvps.ui.screens.TunnelScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.launch
import com.karuhundeveloper.androidvps.ui.theme.vpsColors

@Composable
fun SettingsScreenV33(controller: ServerController, onBack: () -> Unit, onOpen: (String) -> Unit = {}) {
    val c = vpsColors()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember(ctx) { Updater(ctx) }
    val state by controller.state.collectAsStateWithLifecycle()
    val settingsRev by controller.settings.changes.collectAsStateWithLifecycle()
    var themeSheet by remember { mutableStateOf(false) }
    var aboutSheet by remember { mutableStateOf(false) }
    var phantomSheet by remember { mutableStateOf(false) }
    var chargeSheet by remember { mutableStateOf(false) }
    var backupSheet by remember { mutableStateOf(false) }
    var manifestSheet by remember { mutableStateOf(false) }
    var restoreTarget by remember { mutableStateOf<File?>(null) }
    var backupList by remember { mutableStateOf(emptyList<File>()) }
    var backupBusy by remember { mutableStateOf(false) }
    var backupMsg by remember { mutableStateOf("") }
    var manifestText by remember { mutableStateOf("") }
    var checkText by remember { mutableStateOf("Checked just now") }
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(checking) {
        if (!checking) return@LaunchedEffect
        val releases = runCatching { updater.releases(limit = 3) }.getOrDefault(emptyList())
        val newer = releases.firstOrNull { updater.isNewer(it.tag) }
        checkText = newer?.let { "Update available ${it.version}" } ?: "Checked just now · latest"
        checking = false
    }
    var phantom by remember { mutableStateOf<PhantomKiller.Status?>(null) }
    var charge by remember { mutableStateOf<com.karuhundeveloper.androidvps.core.ChargeLimiter.Status?>(null) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            phantom = PhantomKiller.status()
            charge = controller.chargeLimiter.status()
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        V33BackBar("Home", onBack)
        Text("Settings", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(16.dp))

        V33SectionTitle("Appearance")
        Spacer(Modifier.height(8.dp))
        V33Card {
            V33Row("Theme", when (controller.settings.themeMode) {
                "light" -> "Light"; "dark" -> "Dark"; else -> "Auto"
            }, trailing = { V33Chip("Change") { themeSheet = true } })
        }

        Spacer(Modifier.height(30.dp))
        V33SectionTitle("Server")
        Spacer(Modifier.height(8.dp))
        V33Card {
            var boot by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                boot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    controller.vps.rebootAutostartEnabled()
                }
            }
            V33Row("Auto-start on boot", "Chroot starts after reboot",
                trailing = { V33Switch(boot) {
                    controller.setRebootAutostart(!boot)
                    boot = !boot
                } })
            V33Divider()
            V33Row("Battery optimization", "Keep the app alive in background",
                trailing = { V33Chip("Fix") {
                    val ok = runCatching {
                        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.isSuccess
                    if (!ok) runCatching {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                } })
            V33Divider()
            V33Row(
                "Root access",
                if (state.rootGranted) "Granted" + (if (state.rootManager.isNotBlank()) " · ${state.rootManager}" else "") else "Not granted",
                trailing = {
                    if (state.rootGranted) {
                        V33Pill("OK", "ok")
                    } else {
                        V33Chip("Grant", selected = true) { controller.requestRootAccess() }
                    }
                },
            )
            V33Divider()
        }

        Spacer(Modifier.height(30.dp))
        V33SectionTitle("Access")
        Spacer(Modifier.height(8.dp))
        V33Card(padding = 0.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("SSH", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                    Spacer(Modifier.height(2.dp))
                    Text((if (state.sshInstalled) "" else "not installed · ") + "port ${controller.settings.sshPort}", fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace, color = c.muted)
                }
                V33Switch(controller.settings.sshEnabled) {
                    controller.setSshEnabled(!controller.settings.sshEnabled)
                }
            }
            V33Divider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("MCP server", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                    color = c.text, modifier = Modifier.weight(1f))
                V33Switch(controller.settings.mcpEnabled) {
                    controller.setMcpEnabled(!controller.settings.mcpEnabled)
                }
            }
            V33Divider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Web server", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                    color = c.text, modifier = Modifier.weight(1f))
                V33Pill(controller.settings.webServer, "idle")
            }
            V33Divider()
            AccessRow("Runtimes & databases") { onOpen("runtimes") }
            V33Divider()
            AccessRow("Bot") { onOpen("bot") }
            V33Divider()
            AccessRow("Samba") { onOpen("samba") }
            V33Divider()
            AccessRow("FileHome") { onOpen("filehome") }
        }

        Spacer(Modifier.height(30.dp))
        V33SectionTitle("Android phantom killer", trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                V33Pill(if ((phantom?.monitorOn == true)) "Monitor ON" else "Disabled",
                    if ((phantom?.monitorOn == true)) "warn" else "ok")
                Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp))
                    .clickable { phantomSheet = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Info, contentDescription = null,
                        modifier = Modifier.size(15.dp), tint = c.muted)
                }
            }
        })
        Spacer(Modifier.height(8.dp))
        V33Card {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    V33Button(if ((phantom?.monitorOn == true)) "Disable now" else "Enable", primary = true) {
                        val target = !(phantom?.monitorOn == true)
                        scope.launch {
                            phantom = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                controller.setPhantomKiller(target)
                                PhantomKiller.status()
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f)) { V33Button("Manual steps", primary = false) { phantomSheet = true } }
            }
            Spacer(Modifier.height(12.dp))
            V33Divider()
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Command", fontSize = 12.sp, color = c.muted, modifier = Modifier.weight(1f))
                V33Chip("Copy") {
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText(
                        "command", "settings put global settings_enable_monitor_phantom_procs false"))
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "settings put global settings_enable_monitor_phantom_procs false",
                fontSize = 11.sp, lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace, color = c.text,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(c.surface2).border(1.dp, c.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }

        Spacer(Modifier.height(30.dp))
        V33SectionTitle("Power")
        Spacer(Modifier.height(8.dp))
        V33Card {
            V33Row("Charge limiter", "Stop charging at the limit",
                trailing = { V33Switch(controller.settings.chargeLimitEnabled) {
                    controller.setChargeLimit(!controller.settings.chargeLimitEnabled)
                } })
            V33Divider()
            V33Row("Stop charging at", "${controller.settings.chargeStopAt}% · battery ${charge?.level ?: 0}%",
                trailing = { V33Chip("Edit") { chargeSheet = true } })
            V33Divider()
            V33Row("Bypass charging", "USB power without charging the cell",
                trailing = { V33Switch(controller.settings.chargeBypass) {
                    controller.setChargeLimit(controller.settings.chargeLimitEnabled,
                        bypass = !controller.settings.chargeBypass)
                    scope.launch {
                        charge = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            controller.chargeLimiter.status()
                        }
                    }
                } })
        }

        Spacer(Modifier.height(30.dp))
        V33SectionTitle("Data")
        Spacer(Modifier.height(8.dp))
        V33Card(padding = 0.dp) {
            V33Row("Backup & restore", "Create or restore a full Debian backup",
                onClick = {
                    backupSheet = true
                    backupMsg = ""
                    scope.launch {
                        backupList = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            controller.backups.list()
                        }
                    }
                })
            V33Divider()
            V33Row("Project manifest", "Copy or review projects.json",
                onClick = {
                    manifestText = controller.projects.manifestJson()
                    manifestSheet = true
                })
        }

        Spacer(Modifier.height(30.dp))
        V33SectionTitle("About")
        Spacer(Modifier.height(8.dp))
        V33Card(padding = 0.dp) {
            V33Row("Updates", checkText, trailing = {
                V33Pill(if (checking) "Checking…" else "Check", "ok", onClick = { checkText = "Checking GitHub…"; checking = true })
            })
            V33Divider()
            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                V33Logo(42.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("AndroidVPS", fontSize = 16.5.sp, fontWeight = FontWeight.Bold, color = c.text)
                    Spacer(Modifier.height(2.dp))
                    Text("Version 2.0.0", fontSize = 12.sp, color = c.muted)
                }
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(12.dp))
                    .background(c.surface2).clickable { aboutSheet = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Info, contentDescription = null,
                        modifier = Modifier.size(16.dp), tint = c.accent)
                }
            }
        }
        Spacer(Modifier.height(40.dp))
    }

    V33Sheet(themeSheet, { themeSheet = false }) {
        Text("Theme", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(12.dp))
        for (mode in listOf("auto" to "Auto", "light" to "Light", "dark" to "Dark")) {
            V33Row(mode.second, trailing = {
                V33Chip(if (controller.settings.themeMode == mode.first) "Selected" else "Pick",
                    selected = controller.settings.themeMode == mode.first) {
                    controller.settings.themeMode = mode.first
                    themeSheet = false
                }
            })
        }
        Spacer(Modifier.height(20.dp))
    }

    V33Sheet(aboutSheet, { aboutSheet = false }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            V33Logo(46.dp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("AndroidVPS", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
                Text("Version 2.0.0", fontSize = 12.sp, color = c.muted)
            }
            Spacer(Modifier.weight(1f))
            V33Pill("GPL-3.0", "ok")
        }
        Spacer(Modifier.height(12.dp))
        V33Divider()
        V33Row("Developer", "rafiikysn", trailing = {
            V33Chip("GitHub", Icons.Outlined.OpenInNew, selected = true) { openUrl(ctx, "https://github.com/rafiikysn") }
        })
        V33Divider()
        V33Row("Source", "github.com/rafiikysn/android-vps", monoSubtitle = true,
            onClick = { openUrl(ctx, "https://github.com/rafiikysn/android-vps") })
        Spacer(Modifier.height(12.dp))
        Text("Modifications © 2026 rafiikysn", fontSize = 11.sp, color = c.muted)
        Spacer(Modifier.height(20.dp))
    }

    V33Sheet(phantomSheet, { phantomSheet = false }) {
        Text("Android phantom killer", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(8.dp))
        Text("Android 12+ kills an app's background child processes once they pile up (~32). Servers, Java, and Minecraft die with them when this is on.",
            fontSize = 12.5.sp, color = c.muted)
        Spacer(Modifier.height(8.dp))
        Text("Disable now writes the global setting through root. You can switch it back any time. Also turn off battery optimization for this app.",
            fontSize = 12.5.sp, color = c.muted)
        Spacer(Modifier.height(16.dp))
        V33Button("Close", primary = false) { phantomSheet = false }
        Spacer(Modifier.height(20.dp))
    }

    V33Sheet(chargeSheet, { chargeSheet = false }) {
        Text("Charge limit", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Text("Stop charging at ${controller.settings.chargeStopAt}% · resume at ${controller.settings.chargeResumeAt}%",
            fontSize = 12.sp, color = c.muted)
        Spacer(Modifier.height(12.dp))
        for (v in listOf(60, 70, 80, 90, 100)) {
            V33Row("Stop at $v%", trailing = {
                V33Chip(if (controller.settings.chargeStopAt == v) "Selected" else "Pick",
                    selected = controller.settings.chargeStopAt == v) {
                    controller.setChargeLimit(true, stopAt = v, resumeAt = (v - 5).coerceAtLeast(30))
                    scope.launch {
                        charge = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            controller.chargeLimiter.status()
                        }
                    }
                    chargeSheet = false
                }
            })
        }
        Spacer(Modifier.height(20.dp))
    }

    V33Sheet(backupSheet, { backupSheet = false }) {
        Text("Backup & restore", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(8.dp))
        V33Button(if (backupBusy) "Creating backup…" else "Create backup", primary = true) {
            if (!backupBusy) {
                backupBusy = true
                backupMsg = "Starting backup…"
                scope.launch {
                    val res = controller.backups.create { line -> backupMsg = line }
                    backupBusy = false
                    backupMsg = res.fold(
                        { "Saved ${it.file.name} (${it.bytes / 1024} KB, ${it.databases} DB)" },
                        { "Backup failed: ${it.message}" },
                    )
                    backupList = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        controller.backups.list()
                    }
                }
            }
        }
        if (backupMsg.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(backupMsg, fontSize = 11.5.sp, color = c.muted)
        }
        Spacer(Modifier.height(12.dp))
        V33Divider()
        if (backupList.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text("No backups yet.", fontSize = 12.5.sp, color = c.muted)
        } else {
            for (f in backupList.take(8)) {
                V33Row(f.name, "${f.length() / 1024} KB", monoSubtitle = true, trailing = {
                    V33Chip("Restore", tone = "danger") { restoreTarget = f }
                })
            }
        }
        Spacer(Modifier.height(20.dp))
    }

    V33Sheet(restoreTarget != null, { restoreTarget = null }) {
        val f = restoreTarget ?: return@V33Sheet
        Text("Restore backup", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(8.dp))
        Text("Restoring ${f.name} overwrites project folders and imports the manifest. This cannot be undone.",
            fontSize = 13.sp, color = c.muted)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                V33Button("Restore", primary = false, danger = true) {
                    val target = f
                    restoreTarget = null
                    backupSheet = true
                    backupBusy = true
                    backupMsg = "Restoring ${target.name}…"
                    scope.launch {
                        val res = controller.backups.restore(target) { line -> backupMsg = line }
                        backupBusy = false
                        backupMsg = res.fold({ "Restored ${target.name}" }, { "Restore failed: ${it.message}" })
                        backupList = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            controller.backups.list()
                        }
                    }
                }
            }
            Box(Modifier.weight(1f)) { V33Button("Cancel", primary = false) { restoreTarget = null } }
        }
        Spacer(Modifier.height(20.dp))
    }

    V33Sheet(manifestSheet, { manifestSheet = false }) {
        Text("Project manifest", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(14.dp))
            .background(c.termBg).padding(12.dp).verticalScroll(rememberScrollState())) {
            Text(manifestText.ifBlank { "[]" }, fontSize = 11.sp,
                fontFamily = FontFamily.Monospace, color = c.termFg)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                V33Button("Copy JSON", primary = true) {
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("projects.json", manifestText))
                }
            }
            Box(Modifier.weight(1f)) { V33Button("Close", primary = false) { manifestSheet = false } }
        }
        Spacer(Modifier.height(20.dp))
    }
}

private fun openUrl(ctx: android.content.Context, url: String) {
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
fun PaperScreenV33(controller: ServerController, state: ServerState, onBack: () -> Unit) {
    val c = vpsColors()
    val scope = rememberCoroutineScope()
    val settingsRev by controller.settings.changes.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf(0) }
    var versions by remember { mutableStateOf(emptyList<String>()) }
    var showVersions by remember { mutableStateOf(false) }
    var props by remember { mutableStateOf(emptyMap<String, String>()) }
    var propsTick by remember { mutableStateOf(0) }
    val installed = state.services.firstOrNull { it.id == "paper" }
    val running = installed?.status == com.karuhundeveloper.androidvps.core.SvcStatus.RUNNING
    val paperJob = state.installs["paper"]
    val paperBusy = paperJob?.running == true
    LaunchedEffect(Unit) { versions = runCatching { controller.paper.versions() }.getOrDefault(emptyList()) }
    LaunchedEffect(installed?.id, propsTick) {
        props = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { controller.paper.readProperties() }.getOrDefault(emptyMap())
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        V33BackBar("Services", onBack)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("PaperMC", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.weight(1f))
            V33Pill(when { installed == null -> "Not installed"; running -> "Running"; else -> "Stopped" },
                when { installed == null -> "idle"; running -> "ok"; else -> "warn" })
        }
        Spacer(Modifier.height(16.dp))
        V33Card {
            V33Row("Version", controller.settings.paperVersion.ifBlank { "not installed" },
                trailing = { V33Chip("Change version", selected = true) { showVersions = true } })
            V33Divider()
            V33Row("Java (auto)", "Temurin JRE ${PaperManager.javaMajor(controller.settings.paperVersion.ifBlank { "1.21.4" })}",
                trailing = { V33Pill("Auto", "ok") })
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    installed == null -> Box(Modifier.weight(1f)) {
                        V33Button(
                            when {
                                paperBusy -> "Installing…"
                                controller.settings.paperVersion.isBlank() -> "Pick a version"
                                else -> "Install"
                            },
                            primary = true,
                        ) {
                            if (!paperBusy) {
                                if (controller.settings.paperVersion.isBlank()) showVersions = true
                                else controller.installPaper(controller.settings.paperVersion)
                            }
                        }
                    }
                    running -> {
                        Box(Modifier.weight(1f)) { V33Button("Restart", primary = false) { controller.restartService("paper") } }
                        Box(Modifier.weight(1f)) { V33Button("Stop", danger = true) { controller.stopService("paper") } }
                    }
                    else -> Box(Modifier.weight(1f)) {
                        V33Button("Start", primary = true) { controller.startService("paper") }
                    }
                }
            }
        }
        if (paperJob != null) {
            Spacer(Modifier.height(14.dp))
            V33InstallCard(paperJob)
        }
        Spacer(Modifier.height(14.dp))
        V33Segmented(listOf("General", "Entities", "System", "Plugins"), tab) { tab = it }
        Spacer(Modifier.height(14.dp))
        val updateProp: (String, String) -> Unit = { key, value ->
            scope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    controller.paper.setProperty(key, value)
                }
                propsTick++
            }
        }
        when (tab) {
            0 -> V33Card {
                V33Row("MOTD", props["motd"] ?: "A Minecraft Server")
                V33Divider()
                val gm = props["gamemode"] ?: "survival"
                V33Row("Gamemode", gm, trailing = { V33Chip(gm, selected = true) {
                    val next = listOf("survival", "creative", "adventure", "spectator")
                        .let { list -> list[(list.indexOf(gm).coerceAtLeast(0) + 1) % list.size] }
                    updateProp("gamemode", next)
                } })
                V33Divider()
                val diff = props["difficulty"] ?: "normal"
                V33Row("Difficulty", diff, trailing = { V33Chip(diff, selected = true) {
                    val next = listOf("peaceful", "easy", "normal", "hard")
                        .let { list -> list[(list.indexOf(diff).coerceAtLeast(0) + 1) % list.size] }
                    updateProp("difficulty", next)
                } })
                V33Divider()
                V33Row("Max players", props["max-players"] ?: "20")
                V33Divider()
                V33Row("Online mode", props["online-mode"] ?: "true",
                    trailing = { V33Switch(props["online-mode"] == "true") {
                        updateProp("online-mode", if (props["online-mode"] == "true") "false" else "true")
                    } })
                V33Divider()
                V33Row("PvP", props["pvp"] ?: "true",
                    trailing = { V33Switch(props["pvp"] == "true") {
                        updateProp("pvp", if (props["pvp"] == "true") "false" else "true")
                    } })
                V33Divider()
                V33Row("Port", props["server-port"] ?: "25565")
            }
            2 -> V33Card {
                val ram = controller.settings.getInt("paper_ram_mb", 2048)
                V33Row("RAM (MB)", ram.toString(), trailing = { V33Chip("Cycle", selected = true) {
                    val next = listOf(1024, 2048, 3072, 4096).let { l ->
                        l[(l.indexOf(ram).coerceAtLeast(0) + 1) % l.size]
                    }
                    controller.settings.putInt("paper_ram_mb", next)
                } })
                V33Divider()
                val gc = controller.settings.getString("paper_gc", "aikar")
                V33Row("GC profile", gc, trailing = { V33Chip(gc, selected = true) {
                    controller.settings.putString("paper_gc", if (gc == "aikar") "vanilla" else "aikar")
                } })
            }
            1 -> V33Card {
                Text("Spawn limits, AI range, despawn and collision tuning live in paper-world-defaults.yml inside the PaperMC directory.",
                    fontSize = 12.5.sp, color = c.muted)
            }
            else -> V33Card {
                Text("Place plugin .jar files in /opt/papermc/plugins, then restart PaperMC.",
                    fontSize = 12.5.sp, color = c.muted)
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    V33Sheet(showVersions, { showVersions = false }) {
        Text("Paper version", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(10.dp))
        for (v in versions.take(12)) {
            V33Row(v, trailing = {
                V33Chip(if (controller.settings.paperVersion == v) "Selected" else "Pick",
                    selected = controller.settings.paperVersion == v) {
                    controller.settings.paperVersion = v
                    showVersions = false
                }
            })
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun FunnelSectionV33(controller: ServerController, rootGranted: Boolean) {
    val c = vpsColors()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val state by controller.state.collectAsStateWithLifecycle()
    var funnel by remember { mutableStateOf<com.karuhundeveloper.androidvps.core.TailscaleManager.FunnelStatus?>(null) }
    var status by remember { mutableStateOf<com.karuhundeveloper.androidvps.core.TailscaleManager.Status?>(null) }
    var tick by remember { mutableStateOf(0) }
    var disabling by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<FunnelDialog?>(null) }
    LaunchedEffect(tick, rootGranted, state.publishRev) {
        if (!rootGranted) {
            funnel = com.karuhundeveloper.androidvps.core.TailscaleManager.FunnelStatus()
            return@LaunchedEffect
        }
        while (true) {
            val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val st = runCatching { controller.tailscale.status() }.getOrNull()
                val fs = runCatching { controller.tailscale.funnelStatusChecked() }
                    .getOrElse {
                        com.karuhundeveloper.androidvps.core.TailscaleManager.FunnelStatus(
                            error = it.message ?: it.javaClass.simpleName,
                        )
                    }
                st to fs
            }
            if (res.first != null) status = res.first
            funnel = res.second
            kotlinx.coroutines.delay(5_000)
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        V33SectionTitle("Tailscale Funnel")
        Spacer(Modifier.weight(1f))
        V33Chip("Refresh", selected = true) { tick++ }
    }
    Spacer(Modifier.height(8.dp))
    V33Card {
        val fs = funnel
        when {
            fs == null -> V33Row("Funnel", "Checking…")
            fs.error != null -> {
                V33Row(
                    "Funnel",
                    "Could not read Funnel status",
                    trailing = { V33Pill("Error", "bad") },
                )
                Spacer(Modifier.height(8.dp))
                Text(fs.error, fontSize = 12.sp, lineHeight = 16.sp, color = c.bad)
            }
            fs.entries.isEmpty() -> {
                V33Row(
                    "Funnel",
                    if (status?.connected == true) "No public URL published"
                    else "Tailscale is not connected" + (status?.error?.let { ": $it" } ?: ""),
                    trailing = { V33Pill("Off", "idle") },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Open a service → Publish → Tailscale Funnel to get a public HTTPS URL.",
                    fontSize = 11.5.sp, color = c.muted,
                )
            }
            else -> fs.entries.forEachIndexed { i, e ->
                val target = state.services.firstOrNull { it.port == e.targetPort }
                val targetRunning = target == null || target.status == SvcStatus.RUNNING
                V33Row(
                    title = e.url,
                    subtitle = "public ${e.publicPort} → 127.0.0.1:${e.targetPort}" +
                        (target?.let { " · ${it.label}" } ?: " · unknown service"),
                    monoSubtitle = true,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            V33Pill(
                                when {
                                    target != null && !targetRunning -> "Target stopped"
                                    else -> "On"
                                },
                                if (targetRunning) "ok" else "bad",
                            )
                            Spacer(Modifier.width(8.dp))
                            V33Chip("Copy", selected = true) {
                                clipboard.setText(androidx.compose.ui.text.AnnotatedString(e.url))
                            }
                        }
                    },
                )
                if (target != null && !targetRunning) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${target.label} is not running — the public URL will fail until you start it.",
                        fontSize = 11.5.sp, lineHeight = 15.sp, color = c.bad,
                    )
                }
                if (i == fs.entries.lastIndex) {
                    Spacer(Modifier.height(10.dp))
                    V33Button(
                        if (disabling) "Turning off…" else "Turn off Funnel",
                        primary = false,
                        danger = true,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (!disabling) {
                            disabling = true
                            scope.launch {
                                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    controller.disableTailscaleFunnel()
                                }
                                disabling = false
                                result = res.fold(
                                    { FunnelDialog(true, "Tailscale Funnel turned off. This node no longer serves public HTTPS.") },
                                    { FunnelDialog(false, it.message ?: "Unknown error") },
                                )
                                tick++
                            }
                        }
                    }
                } else {
                    V33Divider()
                }
            }
        }
    }

    result?.let { r ->
        AlertDialog(
            onDismissRequest = { result = null },
            title = {
                Text(
                    if (r.ok) "Funnel off" else "Could not turn off Funnel",
                    color = if (r.ok) c.text else c.bad,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = { Text(r.message, fontSize = 13.sp, lineHeight = 18.sp, color = c.muted) },
            confirmButton = {
                TextButton(onClick = { result = null }) { Text("OK", color = c.accent) }
            },
            containerColor = c.surface,
            titleContentColor = c.text,
            textContentColor = c.muted,
        )
    }
}

private data class FunnelDialog(val ok: Boolean, val message: String)

@Composable
fun TailscaleScreenV33(controller: ServerController, onBack: () -> Unit) {
    val c = vpsColors()
    val scope = rememberCoroutineScope()
    var auth by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Checking…") }
    var actionMsg by remember { mutableStateOf("") }
    var connected by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    val state by controller.state.collectAsStateWithLifecycle()
    val svc = state.services.firstOrNull { it.id == "tailscaled" }
    val installed = svc != null
    val daemonRunning = svc?.status == com.karuhundeveloper.androidvps.core.SvcStatus.RUNNING
    val tsJob = state.installs["tailscale"]
    val tsBusy = tsJob?.running == true
    LaunchedEffect(tick, installed, daemonRunning, state.rootGranted) {
        if (!state.rootGranted) {
            connected = false
            statusText = "Root access needed"
            return@LaunchedEffect
        }
        while (true) {
            val s = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { controller.tailscale.status() }.getOrNull()
            }
            if (s != null) {
                connected = s.connected
                statusText = when {
                    !installed -> "CLI not installed"
                    s.connected -> "Connected · ${s.ip ?: "-"}${s.host?.let { " · $it" } ?: ""}"
                    !daemonRunning -> "Daemon stopped"
                    else -> s.error ?: s.state ?: "Not connected"
                }
            } else {
                statusText = "status failed"
            }
            kotlinx.coroutines.delay(4_000)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        V33BackBar("Home", onBack)
        Text("Tailscale", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(16.dp))
        V33Card {
            V33Row("Status", statusText, trailing = {
                V33Pill(if (connected) "Connected" else "Offline", if (connected) "ok" else "idle")
            })
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    V33Button("Refresh", primary = false) { tick++ }
                }
                Box(Modifier.weight(1f)) {
                    V33Button(
                        when {
                            tsBusy -> "Installing…"
                            !installed -> "Install CLI"
                            daemonRunning -> "Stop daemon"
                            else -> "Start daemon"
                        },
                        primary = true,
                    ) {
                        if (!tsBusy) {
                            when {
                                !installed -> controller.installTailscale()
                                daemonRunning -> controller.stopService("tailscaled")
                                else -> controller.startService("tailscaled")
                            }
                            tick++
                        }
                    }
                }
            }
        }
        if (tsJob != null) {
            Spacer(Modifier.height(14.dp))
            V33InstallCard(tsJob)
        }
        Spacer(Modifier.height(24.dp))
        FunnelSectionV33(controller, state.rootGranted)
        if (installed) {
            Spacer(Modifier.height(24.dp))
            V33SectionTitle("Auth key")
            Spacer(Modifier.height(8.dp))
            V33Card {
                V33Field(auth, { auth = it }, "tskey-auth-… (optional if already logged in)", mono = true)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        V33Button("Connect", primary = true) {
                            if (!daemonRunning) controller.startService("tailscaled")
                            scope.launch {
                                actionMsg = "Connecting…"
                                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    runCatching { controller.tailscale.up(auth) }.getOrDefault(false)
                                }
                                actionMsg = if (ok) "Connected" else "Connect failed — check auth key / daemon"
                                tick++
                            }
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        V33Button("Disconnect", primary = false, danger = connected) {
                            scope.launch {
                                actionMsg = "Disconnecting…"
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    runCatching { controller.tailscale.down() }
                                }
                                actionMsg = "Disconnected"
                                tick++
                            }
                        }
                    }
                }
                if (actionMsg.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(actionMsg, fontSize = 12.sp, color = c.muted)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun TunnelScreenV33(state: ServerState, controller: ServerController, onBack: () -> Unit) {
    val c = vpsColors()
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var token by remember { mutableStateOf(controller.ngrokToken()) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        V33BackBar("Home", onBack)
        Text("Tunnel", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(14.dp))
        V33Segmented(listOf("Cloudflare", "ngrok", "Tailscale"), tab) { tab = it }
        Spacer(Modifier.height(14.dp))
        if (tab == 0) {
            Box(Modifier.weight(1f).fillMaxWidth()) { TunnelScreen(state, controller) }
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (tab == 2) {
                    FunnelSectionV33(controller, state.rootGranted)
                } else {
                    val tunnels = remember(state.services) { controller.ngrok.readTunnels() }
                    val ngrokSvc = state.services.firstOrNull { it.id == "ngrok" }
                    val ngrokRunning = ngrokSvc?.status == com.karuhundeveloper.androidvps.core.SvcStatus.RUNNING
                    val ngrokJob = state.installs["ngrok"]
                    val ngrokBusy = ngrokJob?.running == true
                    var message by remember { mutableStateOf("") }
                    V33Card {
                        V33Row("Authtoken", if (controller.ngrokToken().isBlank()) "not set" else "saved")
                        Spacer(Modifier.height(8.dp))
                        V33Field(token, { token = it }, "2abc…xyz", mono = true, password = true)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                V33Button("Save token", primary = true) {
                                    scope.launch {
                                        val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            controller.saveNgrokToken(token.trim())
                                        }
                                        message = res.fold({ "Authtoken saved." }, { "Save failed: ${it.message}" })
                                        controller.syncNow()
                                    }
                                }
                            }
                            if (ngrokSvc != null) {
                                Box(Modifier.weight(1f)) {
                                    V33Button(if (ngrokRunning) "Stop ngrok" else "Start ngrok", primary = false,
                                        danger = ngrokRunning) {
                                        if (ngrokRunning) controller.stopService("ngrok")
                                        else controller.startService("ngrok")
                                    }
                                }
                            } else {
                                Box(Modifier.weight(1f)) {
                                    V33Button(if (ngrokBusy) "Installing…" else "Install CLI", primary = false) {
                                        if (!ngrokBusy) controller.installNgrok()
                                    }
                                }
                            }
                        }
                        if (message.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(message, fontSize = 12.sp, color = c.muted)
                        }
                    }
                    if (ngrokJob != null) {
                        Spacer(Modifier.height(12.dp))
                        V33InstallCard(ngrokJob)
                    }
                    Spacer(Modifier.height(14.dp))
                    V33SectionTitle("Tunnels")
                    Spacer(Modifier.height(8.dp))
                    V33Card {
                        if (tunnels.isEmpty()) {
                            Text("No tunnels configured.", fontSize = 12.5.sp, color = c.muted)
                        } else {
                            for ((name, port) in tunnels) V33Row(name, ":$port")
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun AccessRow(title: String, onClick: () -> Unit) {
    val c = vpsColors()
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = c.text,
            modifier = Modifier.weight(1f))
        Text("›", fontSize = 18.sp, color = c.muted)
    }
}
