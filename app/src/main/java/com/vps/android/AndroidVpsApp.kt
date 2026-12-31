package com.vps.android

import android.app.Application
import com.vps.android.core.ServerController

class AndroidVpsApp : Application() {
    lateinit var controller: ServerController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = ServerController(this)
    }
}
