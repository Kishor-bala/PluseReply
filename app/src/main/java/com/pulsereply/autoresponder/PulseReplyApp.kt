package com.pulsereply.autoresponder

import android.app.Application
import com.pulsereply.autoresponder.data.AppRepository

class PulseReplyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppRepository.init(this)
    }
}
