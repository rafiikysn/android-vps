package com.vps.android

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vps.android.core.ServerController
import com.vps.android.ui.v33.AppRootV33
import com.vps.android.ui.theme.AndroidVpsTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val controller = (application as AndroidVpsApp).controller
        setContent {
            val settingsRev by controller.settings.changes.collectAsStateWithLifecycle()
            val mode = remember(settingsRev) {
                when (controller.settings.themeMode) {
                    "light" -> com.vps.android.ui.theme.ThemeMode.LIGHT
                    "dark" -> com.vps.android.ui.theme.ThemeMode.DARK
                    else -> com.vps.android.ui.theme.ThemeMode.AUTO
                }
            }
            AndroidVpsTheme(mode) {
                AppRootV33(controller)
            }
        }
        handleIntent(intent, controller)
    }

    override fun onResume() {
        super.onResume()
        (application as AndroidVpsApp).controller.onAppResume()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent, (application as AndroidVpsApp).controller)
    }

    /** Test hooks used from adb; a normal launch carries no extras. */
    private fun handleIntent(intent: Intent?, controller: ServerController) {
        if (intent == null) return
        if (intent.getBooleanExtra("autoInstall", false)) controller.installRootfs()
        if (intent.getBooleanExtra("autoStack", false)) {
            controller.installStack(intent.getBooleanExtra("maria", false))
        }
        if (intent.getBooleanExtra("autoStart", false)) controller.startAll()
    }
}
