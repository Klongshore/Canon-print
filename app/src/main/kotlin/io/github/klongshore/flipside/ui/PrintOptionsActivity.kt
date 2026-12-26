package io.github.klongshore.flipside.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.print.PrintJobInfo
import android.printservice.PrintService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.service.FlipsidePrintService

/** The paper and quality choices that Android's own print screen has no place for. */
class PrintOptionsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val job = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(PrintService.EXTRA_PRINT_JOB_INFO, PrintJobInfo::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(PrintService.EXTRA_PRINT_JOB_INFO)
        if (job == null) { finish(); return }
        val start = FlipsidePrintService.settingsFor(job.attributes, job.copies, flipside.prefs.now, job.hasAdvancedOption(FlipsidePrintService.OPTION_TYPE)) { job.getAdvancedStringOption(it) }

        setContent {
            FlipsideTheme {
                var s by remember { mutableStateOf(start) }
                Page("Paper and quality", ::finish, bottom = {
                    BottomAction { TextButton(::finish) { Text("Cancel") }; Button({ save(job, s) }) { Text("Use these") } }
                }) {
                    Note("For ${s.paper.label}. Choose the paper size, copies and double-sided on Android's print screen.")
                    Choice("Paper type", PaperType.entries.filter { s.paper in it.sizes }, s.type, { it.label }, note = "Load it in the ${if (s.cassette == Cassette.UPPER) "upper" else "lower"} cassette, print side down") { v -> s = s.copy(type = v, borderless = s.borderless && v.borderless) }
                    if (s.type.isPhoto && start.duplex != Duplex.OFF) Note("Double-sided is for plain paper only, so photo paper prints on one side.")
                    Choice("Quality", Quality.entries.filter { it != Quality.DRAFT || s.type == PaperType.PLAIN }, s.quality, { it.label }) { v -> s = s.copy(quality = v) }
                    if (s.type.borderless && s.paper.borderless) Toggle("Borderless", s.borderless, note = "Fills the page and trims what sticks out") { on -> s = s.copy(borderless = on) }
                    Choice("Per side", listOf(1, 2, 4), s.pagesPerSide, { if (it == 1) "1 page" else "$it pages" }) { v -> s = s.copy(pagesPerSide = v) }
                    if (s.canDuplex) Toggle("Guided flip", s.guidedFlip, note = "For double-sided: prints the fronts, then you load the stack again") { on -> s = s.copy(guidedFlip = on) }
                }
            }
        }
    }

    private fun save(job: PrintJobInfo, s: PrintSettings) {
        val changed = PrintJobInfo.Builder(job).run {
            putAdvancedOption(FlipsidePrintService.OPTION_TYPE, s.type.name)
            putAdvancedOption(FlipsidePrintService.OPTION_QUALITY, s.quality.name)
            putAdvancedOption(FlipsidePrintService.OPTION_BORDERLESS, s.borderless.toString())
            putAdvancedOption(FlipsidePrintService.OPTION_PER_SIDE, s.pagesPerSide.toString())
            putAdvancedOption(FlipsidePrintService.OPTION_FLIP, s.guidedFlip.toString())
            build()
        }
        setResult(RESULT_OK, Intent().putExtra(PrintService.EXTRA_PRINT_JOB_INFO, changed))
        finish()
    }
}
