package io.github.klongshore.flipside

import android.app.Application
import android.content.Context
import io.github.klongshore.flipside.data.Prefs
import io.github.klongshore.flipside.data.PrinterStatus
import io.github.klongshore.flipside.print.PrintRunner
import io.github.klongshore.flipside.scan.ScanRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** Holds the few things that outlive a screen: settings, the running print and the running scan. */
class FlipsideApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs by lazy { Prefs(this) }
    val status by lazy { PrinterStatus(prefs, scope) }
    val printing by lazy { PrintRunner(this, prefs, scope) }
    val scanning by lazy { ScanRunner(this, prefs, scope, File(filesDir, "pages")) }
    /** Copies have their own pages, so that making one never touches a scan that isn't saved yet. */
    val copying by lazy { ScanRunner(this, prefs, scope, File(cacheDir, "copy"), keep = false) }
}

val Context.flipside: FlipsideApp get() = applicationContext as FlipsideApp
