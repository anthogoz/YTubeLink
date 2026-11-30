package fr.lnkhey.ytubelink

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Core.init(this)
    }
}
