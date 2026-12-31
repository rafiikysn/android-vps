package com.karuhundeveloper.androidvps.ui.v33

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.karuhundeveloper.androidvps.core.ProcessUi
import com.karuhundeveloper.androidvps.core.ServerController
import com.karuhundeveloper.androidvps.core.ServerState
import com.karuhundeveloper.androidvps.core.ServiceUi
import com.karuhundeveloper.androidvps.core.SvcStatus
import com.karuhundeveloper.androidvps.ui.theme.vpsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SCREEN_TILES = linkedMapOf(
    "tailscale" to ("Tailscale" to Icons.Outlined.Public),
    "tunnel" to ("Tunnel" to Icons.Outlined.Cloud),
    "paper" to ("PaperMC" to Icons.Outlined.Add),
    "terminal" to ("Terminal" to Icons.Outlined.Terminal),
    "settings" to ("Settings" to Icons.Outlined.Settings),
    "samba" to ("Samba" to Icons.Outlined.Share),
    "filehome" to ("FileHome" to Icons.Outlined.Folder),
    "bot" to ("Bot" to Icons.Outlined.SmartToy),
)

private fun serviceTileIcon(id: String): ImageVector = when (id) {
    "tailscale" -> Icons.Outlined.Public
    "tunnel", "ngrok", "tunnelc" -> Icons.Outlined.Cloud
    "terminal", "node" -> Icons.Outlined.Terminal
    "samba" -> Icons.Outlined.Share
    "filehome" -> Icons.Outlined.Folder
    "bot" -> Icons.Outlined.SmartToy
    else -> Icons.Outlined.Settings
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreenV33(
    state: ServerState,
    controller: ServerController,
    onNavigate: (String) -> Unit,
    onSettings: () -> Unit,
) {
    val c = vpsColors()
    val metrics by controller.metrics.state.collectAsStateWithLifecycle()
    var editTiles by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    val tiles = remember(controller.settings.homeShortcuts, state.services) {
        controller.settings.homeShortcuts.split(',')
            .map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf("tailscale", "tunnel") }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            V33Logo(26.dp)
            Spacer(Modifier.width(8.dp))
            Text("AndroidVPS", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.surface)
                    .clickable {
                        controller.settings.themeMode = if (c.isLight) "dark" else "light"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (c.isLight) "☀" else "☾", fontSize = 17.sp, color = c.muted)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.surface)
                    .clickable { onSettings() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Settings, contentDescription = "Settings",
                    tint = c.muted, modifier = Modifier.size(19.dp))
            }
        }

        Spacer(Modifier.height(18.dp))
        V33Card {
            val hasRoot = state.rootGranted
            val hasRootfs = state.rootfsReady
            Row(verticalAlignment = Alignment.CenterVertically) {
                V33Dot(
                    when {
                        !hasRoot -> "warn"
                        !hasRootfs -> "warn"
                        state.running -> "ok"
                        else -> "accent"
                    },
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        !hasRoot -> "Root access needed"
                        !hasRootfs -> "Chroot not detected"
                        else -> "Chroot detected"
                    },
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text,
                )
                Spacer(Modifier.weight(1f))
                if (hasRoot && hasRootfs && state.running) {
                    V33Pill("${state.services.count { it.status == SvcStatus.RUNNING }} running · ${state.processes.size} proc", "ok")
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    !hasRoot -> "Grant superuser access for AndroidVPS in your root manager, then come back."
                    !hasRootfs -> "Install Debian, or adopt the Linux chroot already on this device."
                    else -> "${state.osName.ifBlank { "Linux" }} · ${state.rootfsPath}" +
                        (state.localIp?.let { " · $it" } ?: "")
                },
                fontSize = 12.sp,
                fontFamily = if (hasRoot && hasRootfs) FontFamily.Monospace else FontFamily.Default,
                color = c.muted,
            )
            if (hasRoot && hasRootfs && state.rootManager.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text("Root · ${state.rootManager}", fontSize = 11.sp, color = c.muted)
            }
            if (!hasRootfs && state.installing) {
                Spacer(Modifier.height(12.dp))
                val ph = state.phase
                when (ph) {
                    is com.karuhundeveloper.androidvps.core.Rootfs.Phase.Downloading -> {
                        val fraction = if (ph.total > 0) {
                            (ph.bytes.toFloat() / ph.total.toFloat()).coerceIn(0f, 1f)
                        } else null
                        Text(
                            if (ph.total > 0) {
                                "Downloading Debian 12 arm64 · ${mbytes(ph.bytes)} of ${mbytes(ph.total)}"
                            } else {
                                "Downloading Debian 12 arm64 · ${mbytes(ph.bytes)}"
                            },
                            fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                        )
                        Spacer(Modifier.height(8.dp))
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth(),
                                color = c.accent,
                                trackColor = c.line,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = c.accent,
                                trackColor = c.line,
                            )
                        }
                    }
                    is com.karuhundeveloper.androidvps.core.Rootfs.Phase.Extracting -> {
                        Text(
                            "Unpacking Debian · ${ph.entries} files",
                            fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = c.accent,
                            trackColor = c.line,
                        )
                    }
                    else -> Text(
                        "Starting download…",
                        fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                    )
                }
            }
            if (!hasRootfs && !state.installing) {
                val failure = (state.phase as? com.karuhundeveloper.androidvps.core.Rootfs.Phase.Failed)?.message
                    ?: state.error
                if (!failure.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text("Install failed: $failure", fontSize = 12.sp, lineHeight = 16.sp, color = c.bad)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    !hasRoot -> {
                        Box(Modifier.weight(1f)) {
                            V33Button("Grant root access", primary = true) {
                                controller.requestRootAccess()
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            V33Button("Details", primary = false) { onSettings() }
                        }
                    }
                    !hasRootfs -> {
                        val failed = state.phase is com.karuhundeveloper.androidvps.core.Rootfs.Phase.Failed
                        Box(Modifier.weight(1f)) {
                            V33Button(
                                when {
                                    state.installing -> "Installing…"
                                    failed -> "Retry install"
                                    else -> "Install Debian"
                                },
                                primary = true,
                            ) {
                                if (!state.installing) controller.installRootfs()
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            V33Button("Rescan", primary = false) {
                                if (!state.installing) controller.rescanRootfs()
                            }
                        }
                    }
                    else -> {
                        Box(Modifier.weight(1f)) {
                            V33Button(if (state.running) "Stop server" else "Start server",
                                primary = !state.running, danger = state.running) {
                                if (state.running) controller.stopAll() else controller.startAll()
                            }
                        }
                    }
                }
            }
            if (state.candidates.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text("${state.candidates.size} existing Linux tree(s) found", fontSize = 11.sp, color = c.accent)
            }
        }

        if (state.rootfsReady && !state.stackInstalled) {
            Spacer(Modifier.height(16.dp))
            var withMaria by remember { mutableStateOf(false) }
            val stackJob = state.installs["stack"]
            val stackBusy = stackJob?.running == true
            V33Card {
                Text("Server stack", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "nginx on :8088, PHP, Node demo on :3000. MariaDB is optional and stays on 127.0.0.1.",
                    fontSize = 12.sp, color = c.muted,
                )
                Spacer(Modifier.height(10.dp))
                V33Row("Include MariaDB", trailing = { V33Switch(withMaria) { withMaria = !withMaria } })
                Spacer(Modifier.height(10.dp))
                if (stackBusy) {
                    Text("Installing packages — live log below…", fontSize = 12.5.sp, color = c.muted)
                } else {
                    V33Button("Install stack", primary = true, modifier = Modifier.fillMaxWidth()) {
                        controller.installStack(withMaria)
                    }
                }
                if (stackJob?.error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(stackJob.error, fontSize = 12.sp, color = c.bad)
                }
                if (!stackJob?.log.isNullOrEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stackJob.log.takeLast(4).joinToString("\n"),
                        fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        if (editTiles) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tap × to remove", fontSize = 12.sp, color = c.muted)
                Spacer(Modifier.weight(1f))
                V33Chip("Done", selected = true) { editTiles = false }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (id in tiles) {
                val (label, icon) = SCREEN_TILES[id] ?: (id to serviceTileIcon(id))
                Box(
                    modifier = Modifier.weight(1f).height(88.dp)
                        .clip(RoundedCornerShape(20.dp)).background(c.surface)
                        .combinedClickable(
                            onClick = { if (!editTiles) openTile(id, onNavigate, controller) },
                            onLongClick = { editTiles = true },
                        ),
                ) {
                    Column(Modifier.fillMaxSize().padding(12.dp)) {
                        Box(
                            Modifier.size(34.dp).clip(RoundedCornerShape(11.dp))
                                .background(c.surface2),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, contentDescription = null,
                                modifier = Modifier.size(18.dp), tint = c.accent)
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            color = c.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    if (editTiles) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(8.dp).size(22.dp)
                                .clip(RoundedCornerShape(8.dp)).background(c.surface2)
                                .clickable {
                                    val next = tiles.filter { it != id }
                                    controller.settings.homeShortcuts = next.joinToString(",")
                                    if (next.isEmpty()) editTiles = false
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("×", fontSize = 13.sp, color = c.muted)
                        }
                    }
                }
            }
            Box(
                modifier = Modifier.weight(1f).height(88.dp)
                    .clip(RoundedCornerShape(20.dp)).background(c.surface)
                    .clickable { showAdd = true },
            ) {
                Column(Modifier.fillMaxSize().padding(12.dp)) {
                    Box(
                        Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(c.surface2),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null,
                            modifier = Modifier.size(18.dp), tint = c.accent)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Add", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = c.text)
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        val loc = java.util.Locale.US
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            KpiTile("CPU", String.format(loc, "%.0f%%", metrics.cpuPercent), Modifier.weight(1f))
            KpiTile("RAM", String.format(loc, "%.1f GB / %.1f GB",
                metrics.memUsed / 1024f / 1024f / 1024f,
                metrics.memTotal / 1024f / 1024f / 1024f), Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            KpiTile("DISK", String.format(loc, "%.1f GB / %.1f GB",
                metrics.diskUsed / 1024f / 1024f / 1024f,
                metrics.diskTotal / 1024f / 1024f / 1024f), Modifier.weight(1f))
            KpiTile("NETWORK", String.format(loc, "%.0f KB/s ↓", metrics.rxRate / 1024f), Modifier.weight(1f))
        }

        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Services", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text)
            Spacer(Modifier.weight(1f))
            V33Pill("${state.services.count { it.status == SvcStatus.RUNNING }} running", "accent",
                onClick = { onNavigate("services") })
        }
        Spacer(Modifier.height(10.dp))
        V33Card(padding = 0.dp) {
            if (state.services.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (!state.rootGranted) "Grant root to detect services"
                        else if (!state.rootfsReady) "No Linux installed yet"
                        else "No services running",
                        fontSize = 12.5.sp, color = c.muted,
                    )
                }
            } else {
                state.services.take(7).forEach { svc ->
                    Row(
                        modifier = Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 16.dp)
                            .clickable { onNavigate("services") },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        V33Dot(toneFor(svc))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(svc.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                color = c.text, maxLines = 1)
                            if (svc.detail.isNotBlank()) {
                                Text(svc.detail, fontSize = 10.5.sp, color = c.muted, maxLines = 1)
                            }
                        }
                        Text("›", fontSize = 20.sp, color = c.muted)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    V33Sheet(showAdd, { showAdd = false }) {
        Text("Add shortcut", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Text("Auto-synced with Services.", fontSize = 12.sp, color = c.muted)
        Spacer(Modifier.height(12.dp))
        val all = tiles.toSet()
        for ((id, pair) in SCREEN_TILES) {
            V33Row(pair.first, trailing = {
                V33Chip(if (id in all) "Pinned" else "Add", selected = id in all) {
                    toggleTile(controller, tiles, id)
                }
            })
        }
        for (svc in state.services) {
            V33Row(svc.label, trailing = {
                V33Chip(if (svc.id in all) "Pinned" else "Add", selected = svc.id in all) {
                    toggleTile(controller, tiles, svc.id)
                }
            })
        }
        Spacer(Modifier.height(20.dp))
    }
}

private fun toggleTile(controller: ServerController, tiles: List<String>, id: String) {
    controller.settings.homeShortcuts =
        (if (id in tiles) tiles.filter { it != id } else tiles + id).joinToString(",")
}

private fun openTile(id: String, onNavigate: (String) -> Unit, controller: ServerController) {
    if (id in SCREEN_TILES) onNavigate(id)
    else {
        onNavigate("services")
        controller.syncNow()
    }
}

@Composable
private fun KpiTile(label: String, value: String, modifier: Modifier) {
    val c = vpsColors()
    V33Card(modifier, padding = 14.dp) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = c.muted)
        Spacer(Modifier.height(6.dp))
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = c.text, maxLines = 1)
    }
}

fun toneFor(svc: ServiceUi): String = when {
    svc.origin == "detected" -> "warn"
    svc.status == SvcStatus.RUNNING -> "ok"
    svc.status == SvcStatus.STARTING -> "accent"
    svc.status == SvcStatus.ERROR -> "bad"
    else -> "idle"
}

fun statusPillText(svc: ServiceUi): String = when {
    svc.origin == "detected" -> "Detected"
    svc.status == SvcStatus.RUNNING -> "Running"
    svc.status == SvcStatus.STARTING -> "Starting"
    svc.status == SvcStatus.ERROR -> "Error"
    else -> "Stopped"
}

@Composable
fun ServicesScreenV33(state: ServerState, controller: ServerController, onOpenTerminal: () -> Unit = {}) {
    val c = vpsColors()
    var selected by remember { mutableStateOf<ServiceUi?>(null) }
    var showPublish by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf<String?>(null) }
    var showProcess by remember { mutableStateOf<ProcessUi?>(null) }
    var showLogs by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }
    var publishBusy by remember { mutableStateOf<String?>(null) }
    var publishResult by remember { mutableStateOf<PublishResult?>(null) }
    val current = selected?.let { sel -> state.services.firstOrNull { it.id == sel.id } }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboardTop = LocalClipboardManager.current

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Services", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.weight(1f))
            V33Pill("${state.services.count { it.status == SvcStatus.RUNNING }} running", "accent")
        }
        Spacer(Modifier.height(16.dp))
        V33Card(padding = 0.dp) {
            state.services.forEachIndexed { index, svc ->
                if (index > 0) V33Divider()
                Row(
                    modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp)
                        .clickable { selected = svc },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    V33Dot(toneFor(svc))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(svc.label, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                            color = c.text, maxLines = 1)
                        if (svc.detail.isNotBlank()) {
                            Text(svc.detail, fontSize = 11.sp, color = c.muted, maxLines = 1)
                        }
                    }
                    if (svc.lanAccess && svc.port != null &&
                        (svc.status == SvcStatus.RUNNING || !svc.lanToggleable)
                    ) {
                        V33Pill("LAN", "warn")
                        Spacer(Modifier.width(4.dp))
                    }
                    V33Pill(statusPillText(svc), toneFor(svc))
                    Spacer(Modifier.width(6.dp))
                    Text("›", fontSize = 20.sp, color = c.muted)
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Processes in chroot", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.weight(1f))
            V33Pill("${state.processes.size} live", if (state.processes.isEmpty()) "idle" else "ok")
        }
        Spacer(Modifier.height(8.dp))
        V33Card(padding = 0.dp) {
            if (state.processes.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (!state.rootGranted) "Grant root to inspect processes"
                        else if (!state.rootfsReady) "No Linux installed yet"
                        else "No processes running in the chroot",
                        fontSize = 12.5.sp, color = c.muted,
                    )
                }
            } else {
                state.processes.forEachIndexed { index, proc ->
                    if (index > 0) V33Divider()
                    Row(
                        modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp)
                            .clickable { showProcess = proc },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        V33Dot(if (proc.serviceId != null) "ok" else "warn")
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(proc.name.ifBlank { "process" }, fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("pid ${proc.pid}" + (proc.serviceId?.let { " · $it" } ?: " · unmanaged"),
                                fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = c.muted,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        proc.port?.let { V33Pill(":$it", "accent") }
                        Spacer(Modifier.width(4.dp))
                        Text("›", fontSize = 20.sp, color = c.muted)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("Live from /proc inside ${state.rootfsPath}. Tap a process to inspect or kill it.",
            fontSize = 11.5.sp, color = c.muted)
        Spacer(Modifier.height(24.dp))
    }

    V33Sheet(current != null, { selected = null; showLogs = false }) {
        val s = current ?: return@V33Sheet
        val clipboard = LocalClipboardManager.current
        LaunchedEffect(s.id) {
            logText = controller.readLog(s.id, 40)
            showLogs = false
        }
        Text(s.label, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.width(8.dp))
        V33Pill(statusPillText(s), toneFor(s))
        Spacer(Modifier.height(6.dp))
        val meta = buildList {
            s.port?.let { add(":$it") }
            s.pid?.let { add("pid $it") }
        }.joinToString(" · ")
        if (meta.isNotEmpty()) Text(meta, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.muted)
        if (s.detail.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(s.detail, fontSize = 12.sp, color = c.muted)
        }

        if (s.status == SvcStatus.RUNNING) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.port?.let { port ->
                    V33Chip("Open :$port", Icons.Outlined.OpenInNew) {
                        val url = s.endpoint ?: "http://127.0.0.1:$port"
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    }
                }
                if (s.port != null) {
                    V33Chip("Publish", Icons.Outlined.Cloud, selected = true) { showPublish = true }
                }
                if (s.origin != "detected") {
                    V33Chip("Shell", Icons.Outlined.Terminal) { selected = null; onOpenTerminal() }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(c.surface2).padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            V33SegAction("Logs", accent = showLogs) {
                scope.launch {
                    logText = controller.readLog(s.id, 40)
                    showLogs = !showLogs
                }
            }
            if (s.origin == "detected") {
                V33SegAction("Adopt", accent = true) { controller.adoptService(s.id); selected = null }
                V33SegAction("Kill", danger = true) { controller.killService(s.id); selected = null }
            } else if (s.status == SvcStatus.RUNNING) {
                V33SegAction("Restart") { controller.restartService(s.id); selected = null }
                V33SegAction("Stop", danger = true) { controller.stopService(s.id); selected = null }
            } else {
                V33SegAction("Start", accent = true) { controller.startService(s.id); selected = null }
            }
        }

        if (s.origin != "detected") {
            Spacer(Modifier.height(8.dp))
            V33Divider()
            V33Row("Start automatically on boot",
                trailing = { V33Switch(s.autoStart) { controller.setAutoStart(s.id, !s.autoStart) } })
            V33Divider()
            V33Row("Restart if it crashes",
                trailing = { V33Switch(s.watchdog) { controller.setServiceWatchdog(s.id, !s.watchdog) } })
            V33Divider()
            V33Row("Health check",
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        V33InfoDot { showInfo = "health" }
                        Spacer(Modifier.width(8.dp))
                        V33Switch(s.health) { controller.setServiceHealth(s.id, !s.health) }
                    }
                })
            if (s.lanToggleable && s.port != null) {
                V33Divider()
                val lanUrl = state.localIp?.let { "http://$it:${s.port}" }
                V33Row(
                    "LAN access",
                    if (s.lanAccess) {
                        (lanUrl ?: "Port ${s.port} on this device's LAN IP") +
                            if (s.id == "nginx") " · serves the gate directly"
                            else " · bypasses the gate login"
                    } else {
                        "Localhost only · 127.0.0.1:${s.port}"
                    },
                    monoSubtitle = true,
                    trailing = {
                        V33Switch(s.lanAccess) {
                            controller.setServiceLanAccess(s.id, !s.lanAccess)
                        }
                    },
                )
                if (s.lanAccess && lanUrl != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        V33Chip("Copy LAN URL", Icons.Outlined.ContentCopy) {
                            clipboardTop.setText(AnnotatedString(lanUrl))
                        }
                    }
                }
            } else if (s.port != null) {
                V33Divider()
                V33Row(
                    "Network access",
                    if (s.lanAccess) "LAN · port ${s.port} · fixed"
                    else "Loopback only · 127.0.0.1:${s.port} · fixed",
                    monoSubtitle = true,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        V33Divider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Last log", fontSize = 12.sp, color = c.muted)
            Spacer(Modifier.weight(1f))
            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy log", tint = c.muted,
                modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
                    .clickable {
                        clipboard.setText(AnnotatedString(logText.ifBlank { "No output yet." }))
                    }.padding(6.dp))
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(c.termBg).padding(12.dp),
        ) {
            Text(
                if (logText.isBlank()) "No output yet." else
                    logText.lines().takeLast(if (showLogs) 40 else 3).joinToString("\n"),
                fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.termFg,
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    V33Sheet(showProcess != null, { showProcess = null }) {
        val proc = showProcess ?: return@V33Sheet
        Text(proc.name.ifBlank { "Process" }, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(4.dp))
        Text("pid ${proc.pid}" + (proc.port?.let { " · port $it" } ?: "") +
            (proc.serviceId?.let { " · $it" } ?: " · unmanaged"),
            fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c.muted)
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(c.termBg).padding(12.dp)) {
            Text(proc.cmd, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = c.termFg)
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                V33Button("Kill process", primary = false, danger = true) {
                    controller.killPid(proc.pid)
                    showProcess = null
                }
            }
            Box(Modifier.weight(1f)) {
                V33Button("Close", primary = false) { showProcess = null }
            }
        }
        Spacer(Modifier.height(20.dp))
    }

    V33Sheet(showPublish && current != null, { if (publishBusy == null) showPublish = false }) {
        current?.let { s ->
            Text("Publish ${s.label}", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
            Text("Choose a provider. The result is verified and shown in a dialog.",
                fontSize = 12.sp, color = c.muted)
            Spacer(Modifier.height(12.dp))
            val port = s.port ?: 8088
            val cfReady = controller.token().isNotBlank()
            val ngrokReady = controller.ngrokToken().isNotBlank()
            val ngrokSvc = state.services.firstOrNull { it.id == "ngrok" }
            val busy = publishBusy
            val publish: (String, String) -> Unit = { provider, label ->
                if (busy == null && publishBusy == null) {
                    publishBusy = provider
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            controller.publishService(s.id, provider, port)
                        }
                        publishBusy = null
                        showPublish = false
                        res.fold(
                            { msg ->
                                val url = Regex("https://\\S+").find(msg)?.value
                                publishResult = PublishResult(true, "Published via $label", msg, url)
                            },
                            { err ->
                                publishResult = PublishResult(
                                    false,
                                    "Could not publish via $label",
                                    err.message ?: "Unknown error",
                                )
                            },
                        )
                        controller.syncNow()
                    }
                }
            }
            V33Row(
                "Cloudflare Tunnel",
                when {
                    busy == "cloudflare" -> "Publishing…"
                    cfReady -> "token saved"
                    else -> "token not set"
                },
                monoSubtitle = false,
                trailing = {
                    if (busy == "cloudflare") V33Pill("Working", "warn")
                    else V33Pill(if (cfReady) "Ready" else "Setup", if (cfReady) "ok" else "idle")
                },
                onClick = if (busy == null) ({ publish("cloudflare", "Cloudflare Tunnel") }) else null,
            )
            V33Divider()
            V33Row(
                "Tailscale Funnel",
                when {
                    busy == "tailscale" -> "Publishing…"
                    else -> "public HTTPS :443 → 127.0.0.1:$port"
                },
                trailing = {
                    if (busy == "tailscale") V33Pill("Working", "warn")
                    else V33Pill("Ready", "ok")
                },
                onClick = if (busy == null) ({ publish("tailscale", "Tailscale Funnel") }) else null,
            )
            V33Divider()
            V33Row(
                "ngrok",
                when {
                    busy == "ngrok" -> "Publishing…"
                    ngrokSvc == null -> "CLI not installed"
                    !ngrokReady -> "authtoken needed"
                    else -> "ready"
                },
                trailing = {
                    when {
                        busy == "ngrok" -> V33Pill("Working", "warn")
                        ngrokSvc == null || !ngrokReady -> V33Pill("Setup", "idle")
                        else -> V33Pill("Ready", "ok")
                    }
                },
                onClick = if (busy == null) ({ publish("ngrok", "ngrok") }) else null,
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    publishResult?.let { r ->
        AlertDialog(
            onDismissRequest = { publishResult = null },
            title = {
                Text(
                    r.title,
                    color = if (r.ok) c.text else c.bad,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(r.message, fontSize = 13.sp, lineHeight = 18.sp, color = c.muted)
            },
            confirmButton = {
                if (r.url != null) {
                    TextButton(onClick = {
                        clipboardTop.setText(AnnotatedString(r.url))
                        publishResult = null
                    }) { Text("Copy URL", color = c.accent) }
                } else {
                    TextButton(onClick = { publishResult = null }) { Text("OK", color = c.accent) }
                }
            },
            dismissButton = if (r.url != null) {
                {
                    TextButton(onClick = { publishResult = null }) { Text("Close", color = c.muted) }
                }
            } else null,
            containerColor = c.surface,
            titleContentColor = c.text,
            textContentColor = c.muted,
        )
    }

    V33Sheet(showInfo != null, { showInfo = null }) {
        Text("Health check", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.text)
        Spacer(Modifier.height(8.dp))
        Text("Probes the service automatically: HTTP 200–399 on its port, TCP connect if the port is not HTTP, or process alive when it has no port. Marked unhealthy after 3 misses.",
            fontSize = 13.sp, color = c.muted)
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun RowScope.V33SegAction(label: String, accent: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    val c = vpsColors()
    Box(
        modifier = Modifier.weight(1f).height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (danger) c.badSoft else Color.Unspecified)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            color = when { danger -> c.bad; accent -> c.accent2; else -> c.text })
    }
}

@Composable
fun V33Pill(text: String, tone: String, onClick: () -> Unit) {
    Box(Modifier.clickable { onClick() }) { V33Pill(text, tone) }
}

private fun mbytes(bytes: Long): String = when {
    bytes <= 0L -> "0 MB"
    bytes >= 1_000_000_000L ->
        String.format(java.util.Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L ->
        String.format(java.util.Locale.US, "%.1f MB", bytes / 1_000_000.0)
    else -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1_000.0)
}

private data class PublishResult(
    val ok: Boolean,
    val title: String,
    val message: String,
    val url: String? = null,
)
