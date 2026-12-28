package com.flyme.gesturearch

import android.app.Application
import android.content.Context
import java.io.PrintWriter
import java.io.StringWriter

class App : Application() {
    companion object {
        lateinit var appContext: Context
            private set
    }

    override fun onCreate() {
        super.onCreate()
        appContext = this
        installCrashLogger()
        SettingsStore.init(this)
        EventHub.printEnabled = SettingsStore.isLogPrintEnabled()
        ShizukuBridge.init()
        EventHub.log("应用", "INFO", "Flyme 手势拱形增强已启动（纯日志判定 + 悬浮窗绘制）")
    }

    /** 记录未捕获异常，下次启动时在日志页显示，便于定位闪退原因 */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                getSharedPreferences("crash_log", MODE_PRIVATE).edit()
                    .putString("last_crash", "线程=${thread.name}\n${sw.toString().take(3000)}")
                    .commit()
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
