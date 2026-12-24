package app.calwidget

import android.app.Application
import java.io.File

/** Keeps the last crash's stack trace on disk so the Sport screen can show it (no adb on the user's side). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { crashFile(this).writeText(e.stackTraceToString().take(4000)) }
            previous?.uncaughtException(t, e)
        }
    }

    companion object {
        fun crashFile(app: android.content.Context) = File(app.filesDir, "last_crash.txt")
    }
}
