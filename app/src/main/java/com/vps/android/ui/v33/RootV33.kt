package com.vps.android.ui.v33

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vps.android.core.ServerController
import com.vps.android.ui.screens.ProjectsScreen
import com.vps.android.ui.screens.ServicesScreen
import com.vps.android.ui.screens.ProjectTerminalScreen
import com.vps.android.ui.screens.TerminalScreen
import com.vps.android.ui.theme.vpsColors

private data class NavTab(val label: String, val icon: ImageVector)

private val navTabs = listOf(
    NavTab("Home", Icons.Outlined.Home),
    NavTab("Services", Icons.Outlined.Dns),
    NavTab("Projects", Icons.Outlined.Folder),
    NavTab("Terminal", Icons.Outlined.Terminal),
)

/** Root of the redesigned UI: 4 tabs + pushed sub-screens with a back bar. */
@Composable
fun AppRootV33(controller: ServerController) {
    val c = vpsColors()
    val state by controller.state.collectAsStateWithLifecycle()
    val projects by controller.projects.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var pushed by rememberSaveable { mutableStateOf<String?>(null) }
    var projectTerminalId by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val terminalProject = projectTerminalId?.let { id -> projects.firstOrNull { it.id == id } }

    // Ask for notifications only after root is settled. On first launch the root manager's
    // prompt and Android's permission dialog would otherwise fight over the foreground and
    // the root prompt can be dropped (seen with APatch).
    LaunchedEffect(state.rootGranted) {
        if (state.rootGranted && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun navigate(target: String) {
        when (target) {
            "home" -> { pushed = null; tab = 0 }
            "services" -> { pushed = null; tab = 1 }
            "projects" -> { pushed = null; tab = 2 }
            "terminal" -> { pushed = null; tab = 3 }
            in setOf("settings", "tunnel", "tailscale", "paper", "bot", "samba", "filehome", "runtimes") -> pushed = target
            else -> pushed = null
        }
    }

    // System back walks the same path as the on-screen back bar: sub-screens pop to their
    // parent, sheets/dialogs (each has its own BackHandler) dismiss first, tabs return to
    // Home, and only Home exits the app.
    BackHandler(enabled = terminalProject == null && (pushed != null || tab != 0)) {
        when {
            pushed != null -> pushed = when (pushed) {
                "bot", "samba", "filehome", "runtimes" -> "settings"
                else -> null
            }
            tab != 0 -> tab = 0
        }
    }

    Scaffold(
        containerColor = c.bg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (!imeVisible && terminalProject == null && pushed == null) {
                Column {
                    HorizontalDivider(color = c.line)
                    NavigationBar(
                        modifier = Modifier.navigationBarsPadding(),
                        containerColor = c.bg,
                        tonalElevation = 0.dp,
                    ) {
                        navTabs.forEachIndexed { i, item ->
                            NavigationBarItem(
                                selected = tab == i,
                                onClick = { tab = i },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = c.accentInk,
                                    selectedTextColor = c.accent,
                                    indicatorColor = c.accent,
                                    unselectedIconColor = c.muted,
                                    unselectedTextColor = c.muted,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).statusBarsPadding()) {
            when {
                terminalProject != null -> ProjectTerminalScreen(
                    controller = controller,
                    project = terminalProject,
                    onClose = { projectTerminalId = null },
                )
                pushed == "settings" -> SettingsScreenV33(controller, { pushed = null }) { pushed = it }
                pushed == "bot" -> BotScreenV33(controller) { pushed = "settings" }
                pushed == "samba" -> SambaScreenV33(controller) { pushed = "settings" }
                pushed == "filehome" -> FileHomeScreenV33(controller) { pushed = "settings" }
                pushed == "runtimes" -> Column(Modifier.fillMaxSize()) {
                    V33BackBar("Settings") { pushed = "settings" }
                    Box(Modifier.weight(1f)) { ServicesScreen(state, controller) }
                }
                pushed == "paper" -> PaperScreenV33(controller, state) { pushed = null }
                pushed == "tailscale" -> TailscaleScreenV33(controller) { pushed = null }
                pushed == "tunnel" -> TunnelScreenV33(state, controller) { pushed = null }
                else -> when (tab) {
                    0 -> HomeScreenV33(state, controller, ::navigate) { pushed = "settings" }
                    1 -> ServicesScreenV33(state, controller, onOpenTerminal = { tab = 3 })
                    2 -> ProjectsScreen(state, controller, onTerminal = { projectTerminalId = it.id })
                    else -> TerminalScreen(controller)
                }
            }
        }
    }

    val candidates = state.candidates
    if (candidates.isNotEmpty()) {
        var selected by remember(candidates) { mutableStateOf(candidates.first()) }
        AlertDialog(
            onDismissRequest = { controller.dismissAdoption() },
            title = { Text("Existing Linux found") },
            text = { Text("AndroidVPS found a root filesystem. It will be used where it is — no download, no copy.") },
            confirmButton = { TextButton(onClick = { controller.adopt(selected) }) { Text("Use this", color = c.accent) } },
            dismissButton = {
                TextButton(onClick = { controller.dismissAdoption(); controller.installRootfs() }) {
                    Text("Download new", color = c.muted)
                }
            },
            containerColor = c.surface,
            titleContentColor = c.text,
            textContentColor = c.muted,
        )
    }
}
