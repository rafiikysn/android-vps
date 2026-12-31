package com.karuhundeveloper.androidvps.ui.v33

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.karuhundeveloper.androidvps.core.PhantomKiller
import com.karuhundeveloper.androidvps.core.DetectedPort
import com.karuhundeveloper.androidvps.core.FunnelRoute
import com.karuhundeveloper.androidvps.core.PrivateDashboardCard
import com.karuhundeveloper.androidvps.core.PrivateDashboardConfig
import com.karuhundeveloper.androidvps.core.TailscaleManager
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
            var lanDefault by remember { mutableStateOf(controller.settings.lanAccessDefault) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("LAN access for new services", fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold, color = c.text)
                    Spacer(Modifier.height(2.dp))
                    Text("Existing services keep their own toggle · default loopback",
                        fontSize = 11.5.sp, color = c.muted)
                }
                V33Switch(lanDefault) {
                    val next = !lanDefault
                    controller.setLanAccessDefault(next)
                    lanDefault = next
                }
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
    var busyAction by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<FunnelDialog?>(null) }
    var routes by remember { mutableStateOf(controller.funnelProxy.routes()) }
    var mainPort by remember { mutableStateOf(controller.funnelProxy.mainPort()) }
    var showAdd by remember { mutableStateOf(false) }
    var editingRoute by remember { mutableStateOf<FunnelRoute?>(null) }
    var showEditPort by remember { mutableStateOf(false) }
    var portDraft by remember { mutableStateOf("") }
    var dashCfg by remember { mutableStateOf<PrivateDashboardConfig?>(null) }
    var showSecretPath by remember { mutableStateOf(false) }
    var showCreds by remember { mutableStateOf(false) }
    var showCardEditor by remember { mutableStateOf(false) }
    var editingCard by remember { mutableStateOf<PrivateDashboardCard?>(null) }
    var cardBusy by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(tick, rootGranted, state.publishRev) {
        if (!rootGranted) {
            funnel = com.karuhundeveloper.androidvps.core.TailscaleManager.FunnelStatus()
            routes = controller.funnelProxy.routes()
            mainPort = controller.funnelProxy.mainPort()
            dashCfg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { controller.privateDashboardConfig() }.getOrNull()
            }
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
                FunnelPoll(
                    status = st,
                    funnel = fs,
                    routes = controller.funnelProxy.routes(),
                    mainPort = controller.funnelProxy.mainPort(),
                    dash = runCatching { controller.privateDashboardConfig() }.getOrNull(),
                )
            }
            if (res.status != null) status = res.status
            funnel = res.funnel
            routes = res.routes
            mainPort = res.mainPort
            if (res.dash != null) dashCfg = res.dash
            kotlinx.coroutines.delay(5_000)
        }
    }

    val fs = funnel
    val mainEntry = fs?.entries?.firstOrNull { it.publicPort == 443 }
    val privateEntry = fs?.entries?.firstOrNull { it.publicPort == 8443 }
    val host = mainEntry?.host ?: privateEntry?.host ?: status?.host
    val mainOn = mainEntry != null
    val privateOn = privateEntry != null
    val mainUrl = if (host != null) "https://$host/" else "https://<domain-tailscale>/"
    val privateBase = if (host != null) "https://$host:8443" else "https://<domain-tailscale>:8443"
    val mainTarget = mainEntry?.targetPort ?: mainPort
    val dash = dashCfg
    val tySvc = state.services.firstOrNull { it.id == "tinyauth" }
    val ngSvc = state.services.firstOrNull { it.id == "nginx" }
    val gateOn = dash?.enabled == true &&
        tySvc?.status == SvcStatus.RUNNING && ngSvc?.status == SvcStatus.RUNNING
    val dashSecret = dash?.secretPath ?: "/home"
    val dashUrl = if (host != null) "https://$host:8443$dashSecret/" else "https://<domain-tailscale>:8443$dashSecret/"

    Row(verticalAlignment = Alignment.CenterVertically) {
        V33SectionTitle("Tailscale Funnel")
        Spacer(Modifier.weight(1f))
        V33Chip("Refresh", selected = true) { tick++ }
    }
    Spacer(Modifier.height(8.dp))
    if (!rootGranted) {
        Text("Root access is needed to read Funnel status.", fontSize = 11.5.sp, color = c.bad)
        Spacer(Modifier.height(6.dp))
    }
    if (fs?.error != null) {
        Text(
            "Funnel status error: ${fs.error}",
            fontSize = 11.5.sp, lineHeight = 15.sp, color = c.bad,
        )
        Spacer(Modifier.height(6.dp))
    }

    // ---------- Card 1: Public Main (443) ----------
    V33Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Public Main · Port 443", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(mainUrl, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.accent2, maxLines = 1)
            }
            V33Pill(if (mainOn) "On" else "Off", if (mainOn) "ok" else "idle")
            Spacer(Modifier.width(6.dp))
            V33Chip("Copy", selected = true) {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(mainUrl))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "public 443 -> 127.0.0.1:$mainTarget · Main App",
            fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = c.muted,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            V33Chip("Edit port", selected = true) {
                if (busyAction == null) {
                    portDraft = mainTarget.toString()
                    showEditPort = true
                }
            }
            Spacer(Modifier.width(8.dp))
            if (mainOn && mainEntry != null) {
                val targetSvc = state.services.firstOrNull { it.port == mainEntry.targetPort }
                if (targetSvc != null && targetSvc.status != SvcStatus.RUNNING) {
                    Text(
                        "${targetSvc.label} is not running",
                        fontSize = 11.5.sp, color = c.bad,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        V33Button(
            text = when {
                busyAction == "main" -> if (mainOn) "Turning off…" else "Turning on…"
                mainOn -> "Turn off Funnel"
                else -> "Turn on Funnel"
            },
            primary = !mainOn,
            danger = mainOn,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busyAction == null) {
                val turnOn = !mainOn
                busyAction = "main"
                scope.launch {
                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        controller.setFunnelMain(turnOn)
                    }
                    busyAction = null
                    result = res.fold(
                        { FunnelDialog(true, if (turnOn) "Public Main is on" else "Public Main is off", it) },
                        { FunnelDialog(false, "Public Main failed", it.message ?: "Unknown error") },
                    )
                    tick++
                }
            }
        }
    }

    Spacer(Modifier.height(14.dp))

    // ---------- Card 2: Private Multi-App (8443) ----------
    V33Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Private Multi-App · Port 8443", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(privateBase, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.accent2, maxLines = 1)
            }
            V33Pill(if (privateOn) "On" else "Off", if (privateOn) "ok" else "idle")
            Spacer(Modifier.width(6.dp))
            V33Chip("+ Add", selected = true) {
                if (busyAction == null) {
                    editingRoute = null
                    showAdd = true
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "public 8443 -> Proxy (127.0.0.1:8888)",
            fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = c.muted,
        )
        Spacer(Modifier.height(10.dp))
        if (routes.isEmpty()) {
            Text(
                "No sub-routes yet. Tap + Add to expose a local service under this door.",
                fontSize = 11.5.sp, lineHeight = 15.sp, color = c.muted,
            )
        } else {
            routes.forEachIndexed { index, route ->
                if (index > 0) V33Divider()
                val routeUrl = privateBase.trimEnd('/') + route.path
                Column(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = busyAction == null) {
                            editingRoute = route
                            showAdd = true
                        }
                        .padding(vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "↳ ${route.path}",
                            fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = if (route.enabled) c.text else c.muted,
                            maxLines = 1, modifier = Modifier.weight(1f),
                        )
                        V33Switch(route.enabled) {
                            if (busyAction == null) {
                                val next = !route.enabled
                                busyAction = "route:${route.id}"
                                scope.launch {
                                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        controller.setFunnelRouteEnabled(route.id, next)
                                    }
                                    busyAction = null
                                    if (res.isFailure) {
                                        result = FunnelDialog(
                                            false, "Could not update route",
                                            res.exceptionOrNull()?.message ?: "Unknown error",
                                        )
                                    }
                                    tick++
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${route.label.ifBlank { "Service" }} -> :${route.port}",
                            fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                            maxLines = 1, modifier = Modifier.weight(1f),
                        )
                        V33Chip("Copy", selected = true) {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(routeUrl))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        V33Button(
            text = when {
                busyAction == "private" -> if (privateOn) "Turning off…" else "Turning on…"
                privateOn -> "Turn off Funnel"
                else -> "Turn on Funnel"
            },
            primary = !privateOn,
            danger = privateOn,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busyAction == null) {
                val turnOn = !privateOn
                busyAction = "private"
                scope.launch {
                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        controller.setFunnelPrivate(turnOn)
                    }
                    busyAction = null
                    result = res.fold(
                        { FunnelDialog(true, if (turnOn) "Private Multi-App is on" else "Private Multi-App is off", it) },
                        { FunnelDialog(false, "Private Multi-App failed", it.message ?: "Unknown error") },
                    )
                    tick++
                }
            }
        }
    }

    Spacer(Modifier.height(14.dp))

    // ---------- Card 3: Private Dashboard (One-Gate, 8088) ----------
    V33Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Private Dashboard (One-Gate)", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(dashUrl, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.accent2, maxLines = 1)
            }
            V33Pill(if (gateOn) "On" else "Off", if (gateOn) "ok" else "idle")
            Spacer(Modifier.width(6.dp))
            V33Chip("Copy", selected = true) {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(dashUrl))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "tinyauth 127.0.0.1:3000 · nginx 127.0.0.1:8088 · $dashSecret",
            fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = c.muted,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            V33Chip("Secret path", selected = true) {
                if (busyAction == null) showSecretPath = true
            }
            V33Chip("Credentials", selected = true) {
                if (busyAction == null) showCreds = true
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "APPS ON DASHBOARD",
                fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = c.muted,
                letterSpacing = 0.8.sp, modifier = Modifier.weight(1f),
            )
            V33Chip("+ Add App", selected = true) {
                if (busyAction == null && cardBusy == null) {
                    editingCard = null
                    showCardEditor = true
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        val cards = dash?.cards.orEmpty()
        if (dash == null) {
            Text("Loading dashboard settings…", fontSize = 11.5.sp, color = c.muted)
        } else if (cards.isEmpty()) {
            Text(
                "No app cards yet. Tap + Add App to publish a local service inside the gate.",
                fontSize = 11.5.sp, lineHeight = 16.sp, color = c.muted,
            )
        } else {
            cards.forEachIndexed { index, card ->
                if (index > 0) V33Divider()
                Column(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = busyAction == null && cardBusy == null) {
                            editingCard = card
                            showCardEditor = true
                        }
                        .padding(vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                card.name,
                                fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                color = if (card.enabled) c.text else c.muted, maxLines = 1,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "${card.subPath}/ -> 127.0.0.1:${card.port}",
                                fontSize = 11.5.sp, fontFamily = FontFamily.Monospace,
                                color = c.muted, maxLines = 1,
                            )
                        }
                        if (cardBusy == "card:${card.id}") {
                            Text("…", fontSize = 14.sp, color = c.muted)
                            Spacer(Modifier.width(8.dp))
                        }
                        V33Switch(card.enabled) {
                            if (busyAction == null && cardBusy == null) {
                                val next = !card.enabled
                                cardBusy = "card:${card.id}"
                                scope.launch {
                                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        controller.setPrivateDashboardCardEnabled(card.id, next)
                                    }
                                    cardBusy = null
                                    if (res.isFailure) {
                                        result = FunnelDialog(
                                            false, "Could not update card",
                                            res.exceptionOrNull()?.message ?: "Unknown error",
                                        )
                                    }
                                    tick++
                                }
                            }
                        }
                    }
                    if (card.description.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            card.description,
                            fontSize = 11.5.sp, lineHeight = 15.sp, color = c.muted, maxLines = 2,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        V33Button(
            text = when {
                busyAction == "gate" -> if (gateOn) "Turning off…" else "Turning on…"
                gateOn -> "Turn off gate"
                else -> "Turn on gate"
            },
            primary = !gateOn,
            danger = gateOn,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busyAction == null) {
                val turnOn = !gateOn
                busyAction = "gate"
                scope.launch {
                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        controller.setPrivateDashboardEnabled(turnOn)
                    }
                    busyAction = null
                    result = res.fold(
                        { FunnelDialog(true, if (turnOn) "Private Dashboard is on" else "Private Dashboard is off", it) },
                        { FunnelDialog(false, "Private Dashboard failed", it.message ?: "Unknown error") },
                    )
                    tick++
                }
            }
        }
    }

    if (showSecretPath) {
        PrivateDashboardSecretModal(
            initialPath = dashSecret,
            host = host,
            controller = controller,
            scope = scope,
            onDismiss = { showSecretPath = false },
            onResult = { result = it },
            onChanged = { tick++ },
        )
    }
    if (showCreds) {
        PrivateDashboardCredsModal(
            initialUser = dash?.username ?: "root",
            controller = controller,
            scope = scope,
            onDismiss = { showCreds = false },
            onResult = { result = it },
            onChanged = { tick++ },
        )
    }
    if (showCardEditor) {
        PrivateDashboardCardModal(
            initial = editingCard,
            secretPath = dashSecret,
            host = host,
            controller = controller,
            scope = scope,
            onDismiss = { showCardEditor = false },
            onResult = { result = it },
            onChanged = { tick++ },
        )
    }

    // Edit main target port sheet
    if (showEditPort) {
        FunnelModal(showEditPort, { if (busyAction == null) showEditPort = false }) {
            Text("Public Main target", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.height(4.dp))
            Text(
                "Local port on 127.0.0.1 behind port 443. If the 443 Funnel is on, it is re-pointed and verified.",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.muted,
            )
            Spacer(Modifier.height(12.dp))
            V33Field(
                portDraft,
                { v -> if (busyAction == null) portDraft = v.filter { it.isDigit() }.take(5) },
                "8080",
                mono = true,
                numeric = true,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    V33Button("Cancel", primary = false) {
                        if (busyAction == null) showEditPort = false
                    }
                }
                Box(Modifier.weight(1f)) {
                    V33Button(if (busyAction == "port") "Saving…" else "Save port", primary = true) {
                        if (busyAction == null) {
                            val p = portDraft.toIntOrNull()
                            if (p == null) {
                                result = FunnelDialog(false, "Invalid port", "Enter a port number between 1 and 65535.")
                            } else {
                                busyAction = "port"
                                scope.launch {
                                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        controller.setFunnelMainPort(p)
                                    }
                                    busyAction = null
                                    res.fold(
                                        {
                                            showEditPort = false
                                            result = FunnelDialog(true, "Main port saved", "Public 443 target is now 127.0.0.1:$p.")
                                        },
                                        {
                                            result = FunnelDialog(false, "Could not change main port", it.message ?: "Unknown error")
                                        },
                                    )
                                    tick++
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showAdd) {
        AddSubRouteSheet(
            visible = showAdd,
            initial = editingRoute,
            host = host,
            controller = controller,
            onDismiss = { if (busyAction == null) showAdd = false },
            onResult = { d -> result = d },
            onChanged = { tick++ },
        )
    }

    result?.let { r ->
        AlertDialog(
            onDismissRequest = { result = null },
            title = {
                Text(
                    r.title,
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

@Composable
private fun AddSubRouteSheet(
    visible: Boolean,
    initial: FunnelRoute?,
    host: String?,
    controller: ServerController,
    onDismiss: () -> Unit,
    onResult: (FunnelDialog) -> Unit,
    onChanged: () -> Unit,
) {
    val c = vpsColors()
    val scope = rememberCoroutineScope()
    var subPath by remember(visible, initial?.id) { mutableStateOf(initial?.path ?: "") }
    var label by remember(visible, initial?.id) { mutableStateOf(initial?.label ?: "") }
    var manualPort by remember(visible, initial?.id) { mutableStateOf(initial?.port?.toString() ?: "") }
    var selected by remember(visible, initial?.id) { mutableStateOf<DetectedPort?>(null) }
    var detected by remember(visible) { mutableStateOf<List<DetectedPort>>(emptyList()) }
    var scanning by remember(visible) { mutableStateOf(false) }
    var busy by remember(visible, initial?.id) { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            scanning = true
            detected = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { controller.detectListeningPorts() }.getOrDefault(emptyList())
            }
            scanning = false
        }
    }

    if (!visible) return
    val domain = host ?: "<domain-tailscale>"
    val pathPreview = subPath.trim().let {
        when {
            it.isEmpty() -> "/<sub_path>"
            it.startsWith("/") -> it
            else -> "/$it"
        }
    }
    val previewUrl = "https://$domain:8443$pathPreview"

    FunnelModal(visible, { if (!busy) onDismiss() }) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
        ) {
            Text(
                if (initial == null) "Add Sub-Route" else "Edit Sub-Route",
                fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text,
            )
            Text("Port 8443 · Reverse Proxy", fontSize = 12.sp, color = c.muted)
            Spacer(Modifier.height(14.dp))

            Text(
                "DETECTED RUNNING SERVICES",
                fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.muted,
            )
            Spacer(Modifier.height(6.dp))
            if (scanning) {
                Text("Scanning localhost ports…", fontSize = 12.sp, color = c.muted)
            } else if (detected.isEmpty()) {
                Text("No listening services found — enter a port manually below.", fontSize = 12.sp, color = c.muted)
            } else {
                for (item in detected) {
                    val isSelected = selected?.port == item.port
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSelected) c.accentSoft else c.surface2)
                            .border(1.dp, if (isSelected) c.accentLine else c.line, RoundedCornerShape(14.dp))
                            .clickable(enabled = !busy) {
                                selected = item
                                label = item.name
                                manualPort = ""
                                if (subPath.isBlank()) {
                                    subPath = "/" + item.name.lowercase()
                                        .replace(Regex("[^a-z0-9]+"), "-")
                                        .trim('-')
                                        .ifBlank { "app" }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(18.dp).clip(CircleShape)
                                .border(1.5.dp, if (isSelected) c.accent else c.muted, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Box(Modifier.size(10.dp).clip(CircleShape).background(c.accent))
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1)
                            Text(
                                "127.0.0.1:${item.port}",
                                fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                            )
                        }
                        V33Pill("Active", "ok")
                    }
                }
            }
            Spacer(Modifier.height(14.dp))

            Text(
                "ROUTE CONFIGURATION",
                fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.muted,
            )
            Spacer(Modifier.height(6.dp))
            V33Field(
                subPath,
                { v -> if (!busy) subPath = v },
                "/workspace",
                mono = true,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Preview: $previewUrl",
                fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                maxLines = 2,
            )
            Spacer(Modifier.height(8.dp))
            V33Field(
                label,
                { v -> if (!busy) label = v.take(60) },
                "Display Label (Optional)",
            )
            Spacer(Modifier.height(14.dp))
            V33Divider()
            Spacer(Modifier.height(12.dp))

            Text(
                "OR ENTER PORT MANUALLY",
                fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.muted,
            )
            Spacer(Modifier.height(6.dp))
            V33Field(
                manualPort,
                { v ->
                    if (!busy) {
                        val digits = v.filter { it.isDigit() }.take(5)
                        manualPort = digits
                        if (digits.isNotBlank()) selected = null
                    }
                },
                "Local Port (e.g. 8085)",
                mono = true,
                numeric = true,
            )

            if (initial != null) {
                Spacer(Modifier.height(12.dp))
                V33Button(
                    if (busy) "Working…" else "Delete route",
                    primary = false,
                    danger = true,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                controller.deleteFunnelRoute(initial.id)
                            }
                            busy = false
                            res.fold(
                                {
                                    onChanged()
                                    onDismiss()
                                    onResult(FunnelDialog(true, "Route deleted", "${initial.path} was removed from the proxy."))
                                },
                                { onResult(FunnelDialog(false, "Could not delete route", it.message ?: "Unknown error")) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    V33Button("Cancel", primary = false) {
                        if (!busy) onDismiss()
                    }
                }
                Box(Modifier.weight(1f)) {
                    V33Button(if (busy) "Saving…" else "Save Route", primary = true) {
                        if (!busy) {
                            val port = selected?.port ?: manualPort.toIntOrNull()
                            if (port == null) {
                                onResult(
                                    FunnelDialog(
                                        false, "Missing local port",
                                        "Pick a detected running service or enter a local port manually.",
                                    ),
                                )
                            } else {
                                busy = true
                                scope.launch {
                                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        controller.saveFunnelRoute(initial?.id, subPath, label, port)
                                    }
                                    busy = false
                                    res.fold(
                                        { route ->
                                            onChanged()
                                            onDismiss()
                                            onResult(
                                                FunnelDialog(
                                                    true,
                                                    if (initial == null) "Route added" else "Route updated",
                                                    "${route.path} -> 127.0.0.1:${route.port} · proxy on 127.0.0.1:8888 reloaded",
                                                ),
                                            )
                                        },
                                        { onResult(FunnelDialog(false, "Could not save route", it.message ?: "Unknown error")) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

private data class FunnelPoll(
    val status: TailscaleManager.Status?,
    val funnel: TailscaleManager.FunnelStatus?,
    val routes: List<FunnelRoute>,
    val mainPort: Int,
    val dash: PrivateDashboardConfig?,
)

private data class FunnelDialog(val ok: Boolean, val title: String, val message: String)

@Composable
private fun PrivateDashboardSecretModal(
    initialPath: String,
    host: String?,
    controller: ServerController,
    scope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
    onResult: (FunnelDialog) -> Unit,
    onChanged: () -> Unit,
) {
    val c = vpsColors()
    var path by remember(initialPath) { mutableStateOf(initialPath) }
    var busy by remember { mutableStateOf(false) }
    val domain = host ?: "<domain-tailscale>"
    val normalized = path.trim().let { raw ->
        val p = if (raw.startsWith("/")) raw else "/$raw"
        p.trimEnd('/').ifBlank { "/home" }
    }
    val preview = "https://$domain:8443$normalized/"
    FunnelModal(true, { if (!busy) onDismiss() }) {
        Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            Text("Gateway secret path", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.height(4.dp))
            Text(
                "Hidden path in front of the dashboard. FunnelProxy on 8443 and NGINX 8088 are updated together.",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.muted,
            )
            Spacer(Modifier.height(12.dp))
            V33Field(
                path,
                { v -> if (!busy) path = v.filter { it.isLetterOrDigit() || it in "/._~-" }.take(80) },
                "/home",
                mono = true,
            )
            Spacer(Modifier.height(6.dp))
            Text("Public URL: $preview", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.muted, maxLines = 2)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    V33Button("Cancel", primary = false) { if (!busy) onDismiss() }
                }
                Box(Modifier.weight(1f)) {
                    V33Button(if (busy) "Saving…" else "Save path", primary = true) {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    controller.setPrivateDashboardSecretPath(path)
                                }
                                busy = false
                                res.fold(
                                    {
                                        onChanged()
                                        onDismiss()
                                        onResult(FunnelDialog(true, "Secret path updated", it))
                                    },
                                    { onResult(FunnelDialog(false, "Could not update path", it.message ?: "Unknown error")) },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun PrivateDashboardCredsModal(
    initialUser: String,
    controller: ServerController,
    scope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
    onResult: (FunnelDialog) -> Unit,
    onChanged: () -> Unit,
) {
    val c = vpsColors()
    var user by remember(initialUser) { mutableStateOf(initialUser) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    FunnelModal(true, { if (!busy) onDismiss() }) {
        Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            Text("Tinyauth credentials", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.height(4.dp))
            Text(
                "Saved as a bcrypt hash in Tinyauth. The password itself is never stored in the dashboard config.",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.muted,
            )
            Spacer(Modifier.height(12.dp))
            V33Field(user, { v -> if (!busy) user = v.take(64) }, "Username", mono = true)
            Spacer(Modifier.height(8.dp))
            V33Field(
                password,
                { v -> if (!busy) password = v.take(128) },
                "New password",
                mono = true,
                password = true,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    V33Button("Cancel", primary = false) { if (!busy) onDismiss() }
                }
                Box(Modifier.weight(1f)) {
                    V33Button(if (busy) "Saving…" else "Save login", primary = true) {
                        if (!busy) {
                            if (password.length < 4) {
                                onResult(FunnelDialog(false, "Password too short", "Use at least 4 characters."))
                            } else {
                                busy = true
                                scope.launch {
                                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        controller.setPrivateDashboardCredentials(user, password)
                                    }
                                    busy = false
                                    res.fold(
                                        {
                                            onChanged()
                                            onDismiss()
                                            onResult(FunnelDialog(true, "Credentials updated", "Tinyauth hash regenerated and service restarted."))
                                        },
                                        { onResult(FunnelDialog(false, "Could not update credentials", it.message ?: "Unknown error")) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun PrivateDashboardCardModal(
    initial: PrivateDashboardCard?,
    secretPath: String,
    host: String?,
    controller: ServerController,
    scope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
    onResult: (FunnelDialog) -> Unit,
    onChanged: () -> Unit,
) {
    val c = vpsColors()
    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var description by remember(initial?.id) { mutableStateOf(initial?.description ?: "") }
    var subPath by remember(initial?.id) { mutableStateOf(initial?.subPath ?: "") }
    var manualPort by remember(initial?.id) { mutableStateOf(initial?.port?.toString() ?: "") }
    var selected by remember(initial?.id) { mutableStateOf<DetectedPort?>(null) }
    var stripPrefix by remember(initial?.id) { mutableStateOf(initial?.stripPrefix ?: true) }
    var detected by remember { mutableStateOf<List<DetectedPort>>(emptyList()) }
    var scanning by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(initial?.id) {
        scanning = true
        val all = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { controller.detectListeningPorts() }.getOrDefault(emptyList())
        }
        detected = all.filter { it.port !in setOf(3000, 8088, 8888) }
        if (initial != null) selected = detected.firstOrNull { it.port == initial.port }
        scanning = false
    }
    val domain = host ?: "<domain-tailscale>"
    val pathPreview = subPath.trim().let {
        when {
            it.isEmpty() -> "/<sub_path>"
            it.startsWith("/") -> it
            else -> "/$it"
        }
    }
    val previewUrl = "https://$domain:8443$secretPath$pathPreview/"
    FunnelModal(true, { if (!busy) onDismiss() }) {
        Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            Text(
                if (initial == null) "Add Dashboard App" else "Edit Dashboard App",
                fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text,
            )
            Text("Private Dashboard · protected by Tinyauth", fontSize = 12.sp, color = c.muted)
            Spacer(Modifier.height(12.dp))
            V33Field(name, { v -> if (!busy) name = v.take(60) }, "App name", mono = false)
            Spacer(Modifier.height(8.dp))
            V33Field(description, { v -> if (!busy) description = v.take(160) }, "Short description")
            Spacer(Modifier.height(8.dp))
            V33Field(
                subPath,
                { v -> if (!busy) subPath = v.filter { it.isLetterOrDigit() || it in "/._~-" }.take(80) },
                "/app",
                mono = true,
            )
            Spacer(Modifier.height(4.dp))
            Text("Preview: $previewUrl", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.muted, maxLines = 2)
            Spacer(Modifier.height(12.dp))
            Text("DETECTED LOCALHOST SERVICES", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.muted)
            Spacer(Modifier.height(6.dp))
            if (scanning) {
                Text("Scanning 127.0.0.1 ports…", fontSize = 12.sp, color = c.muted)
            } else if (detected.isEmpty()) {
                Text("No extra listening services found — enter a port manually below.", fontSize = 12.sp, color = c.muted)
            } else {
                for (item in detected) {
                    val isSelected = selected?.port == item.port
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSelected) c.accentSoft else c.surface2)
                            .border(1.dp, if (isSelected) c.accentLine else c.line, RoundedCornerShape(14.dp))
                            .clickable(enabled = !busy) {
                                selected = item
                                manualPort = ""
                                if (name.isBlank()) name = item.name
                                if (subPath.isBlank()) {
                                    subPath = "/" + item.name.lowercase()
                                        .replace(Regex("[^a-z0-9]+"), "-")
                                        .trim('-').ifBlank { "app" }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(18.dp).clip(CircleShape)
                                .border(1.5.dp, if (isSelected) c.accent else c.muted, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) Box(Modifier.size(10.dp).clip(CircleShape).background(c.accent))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1)
                            Text("127.0.0.1:${item.port}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.muted)
                        }
                        V33Pill("Active", "ok")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("APP PATH MODE", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.muted)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V33Chip("Strip sub-path", selected = stripPrefix) {
                    if (!busy) stripPrefix = true
                }
                V33Chip("Keep sub-path", selected = !stripPrefix) {
                    if (!busy) stripPrefix = false
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (stripPrefix) {
                    "Default for apps served at /. The app sub-path is removed before proxying."
                } else {
                    "Use when the app Base URL is this sub-path (e.g. FileBrowser /files/). The path is forwarded as-is."
                },
                fontSize = 11.sp, lineHeight = 15.sp, color = c.muted,
            )
            Spacer(Modifier.height(12.dp))
            V33Field(
                manualPort,
                { v ->
                    if (!busy) {
                        val digits = v.filter { it.isDigit() }.take(5)
                        manualPort = digits
                        if (digits.isNotBlank()) selected = null
                    }
                },
                "Local port on 127.0.0.1 (e.g. 8085)",
                mono = true,
                numeric = true,
            )
            if (initial != null) {
                Spacer(Modifier.height(12.dp))
                V33Button(if (busy) "Working…" else "Delete app", primary = false, danger = true, modifier = Modifier.fillMaxWidth()) {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                controller.deletePrivateDashboardCard(initial.id)
                            }
                            busy = false
                            res.fold(
                                {
                                    onChanged()
                                    onDismiss()
                                    onResult(FunnelDialog(true, "App deleted", "${initial.name} was removed from the dashboard."))
                                },
                                { onResult(FunnelDialog(false, "Could not delete app", it.message ?: "Unknown error")) },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    V33Button("Cancel", primary = false) { if (!busy) onDismiss() }
                }
                Box(Modifier.weight(1f)) {
                    V33Button(if (busy) "Saving…" else "Save App", primary = true) {
                        if (!busy) {
                            val port = selected?.port ?: manualPort.toIntOrNull()
                            if (port == null) {
                                onResult(
                                    FunnelDialog(
                                        false, "Missing local port",
                                        "Pick a detected service or enter a local port manually.",
                                    ),
                                )
                            } else {
                                busy = true
                                scope.launch {
                                    val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        controller.savePrivateDashboardCard(
                                            initial?.id, name, description, subPath, port, stripPrefix,
                                        )
                                    }
                                    busy = false
                                    res.fold(
                                        { card ->
                                            onChanged()
                                            onDismiss()
                                            onResult(
                                                FunnelDialog(
                                                    true,
                                                    if (initial == null) "App added" else "App updated",
                                                    "${card.name}: ${secretPath}${card.subPath}/ -> 127.0.0.1:${card.port}",
                                                ),
                                            )
                                        },
                                        { onResult(FunnelDialog(false, "Could not save app", it.message ?: "Unknown error")) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Bottom-sheet modal rendered in its own viewport window (not inside a scrolling page). */
@Composable
private fun FunnelModal(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    if (!visible) return
    val c = vpsColors()
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier.fillMaxSize().background(c.scrim)
                .clickable(interactionSource = scrimInteraction, indication = null) { onDismiss() },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(c.surface)
                    .border(1.dp, c.line, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .clickable(interactionSource = panelInteraction, indication = null) {}
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Box(
                    Modifier.size(38.dp, 4.dp).clip(CircleShape).background(c.surface3)
                        .align(Alignment.CenterHorizontally),
                )
                Spacer(Modifier.height(14.dp))
                content()
            }
        }
    }
}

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
