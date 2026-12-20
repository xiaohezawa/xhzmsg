package bck.xahz.app.demo.xhzmsg

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import bck.xahz.app.demo.xhzmsg.sync.SyncWorker

class XhzApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.identity.ensureInitialized()
        container.messageStore.ensureDefaultChannels()
        AppCompatDelegate.setDefaultNightMode(ThemePrefs.readMode(this))
        // 后台每 15 分钟补一次同步（系统允许的最小周期）。
        runCatching { SyncWorker.schedule(this) }
    }
}
