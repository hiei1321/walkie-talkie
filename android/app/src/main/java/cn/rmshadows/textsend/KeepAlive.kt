package cn.rmshadows.textsend

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** 扫码会话在连接和重连期间自动保活。其余连接沿用设置中的开关。 */
object KeepAlive {
    private const val PREF = "textsend_prefs"
    private const val KEY = "keep_alive"

    private lateinit var app: Application

    @Volatile
    var clientActive: Boolean = false
        private set

    @Volatile
    private var scannedActive = false

    fun updateClients(active: Boolean, scanned: Boolean) {
        clientActive = active
        scannedActive = scanned
        sync()
    }

    val shouldRun get() = scannedActive || (sessionActive && isEnabled())

    val sessionActive get() = clientActive || serverActive

    @Volatile
    var serverActive: Boolean = false
        set(value) {
            field = value
            sync()
        }

    fun init(application: Application) {
        app = application
    }

    fun isEnabled(): Boolean {
        if (!::app.isInitialized) {
            return false
        }
        return app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    fun setEnabled(on: Boolean) {
        if (!::app.isInitialized) {
            return
        }
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        sync()
    }

    fun sync() {
        if (!::app.isInitialized) {
            return
        }
        val i = Intent(app, KeepAliveService::class.java)
        try {
            if (shouldRun) {
                ContextCompat.startForegroundService(app, i)
            } else {
                app.stopService(i)
            }
        } catch (_: Exception) {
        }
    }
}
