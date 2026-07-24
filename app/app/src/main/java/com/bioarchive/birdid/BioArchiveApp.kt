package com.bioarchive.birdid

import android.app.Application
import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date

/**
 * Installed via AndroidManifest's android:name attribute. Runs before any
 * Activity / ContentProvider in the app process, so the crash handler is in
 * place even if MainActivity itself fails to load.
 */
class BioArchiveApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Tracer: proves Application init ran. If this file is missing after a
        // crash, the JVM never started and no Java handler could have caught
        // the crash — the failure is below Java (linker, dex verifier, etc.).
        runCatching {
            File(base.filesDir, "last_start.txt").writeText("started: ${Date()}\n")
        }
        installCrashHandler(base.filesDir)
    }

    companion object {
        private fun installCrashHandler(filesDir: File) {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val sw = StringWriter()
                    PrintWriter(sw).use { throwable.printStackTrace(it) }
                    File(filesDir, "last_crash.txt").writeText(
                        "thread: ${thread.name}\n" +
                        "time:   ${Date()}\n\n" +
                        sw.toString()
                    )
                } catch (_: Throwable) { /* nothing we can do */ }
                prev?.uncaughtException(thread, throwable)
            }
        }
    }
}
