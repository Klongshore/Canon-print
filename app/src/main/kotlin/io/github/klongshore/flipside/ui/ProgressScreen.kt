package io.github.klongshore.flipside.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.klongshore.flipside.core.status.PrinterMessages
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.Pass
import io.github.klongshore.flipside.print.PrintState

@Composable
fun ProgressScreen(back: () -> Unit) {
    val runner = LocalContext.current.flipside.printing
    val state by runner.state.collectAsStateWithLifecycle()
    fun leave() { runner.dismiss(); back() }

    Page("Printing", ::leave) {
        when (val s = state) {
            PrintState.Idle -> Note("Nothing is printing.")
            is PrintState.Working -> {
                val p = s.progress
                Text(s.title, style = MaterialTheme.typography.titleLarge)
                Text(when {
                    p.sheetsTotal == 0 -> "Getting ready"
                    s.pass == Pass.FRONTS -> "Fronts: sheet ${(p.sheetsSent + 1).coerceAtMost(p.sheetsTotal)} of ${p.sheetsTotal}"
                    s.pass == Pass.BACKS -> "Backs: sheet ${(p.sheetsSent + 1).coerceAtMost(p.sheetsTotal)} of ${p.sheetsTotal}"
                    else -> "Sheet ${(p.sheetsSent + 1).coerceAtMost(p.sheetsTotal)} of ${p.sheetsTotal}"
                }, style = MaterialTheme.typography.titleMedium)
                if (p.sheetsTotal == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator({ p.sheetsSent.toFloat() / p.sheetsTotal }, Modifier.fillMaxWidth())
                Note(if (p.waiting) "Waiting for the printer to finish this part" else "Sending to the printer")
                p.problems.forEach { Panel(attention = true) { Text(PrinterMessages.describe(it)) } }
                if (s.printerTurns) Note("The printer pauses between the two sides so the ink can dry. Leave the sheet where it is.")
                OutlinedButton({ runner.cancel() }) { Text("Cancel print") }
            }
            is PrintState.TurnStack -> {
                Text("The fronts are done", style = MaterialTheme.typography.titleLarge)
                StackPicture()
                Text("1. Wait a moment for the ink to dry.")
                Text("2. Take the ${if (s.sheets == 1) "sheet" else "${s.sheets} sheets"} from the output tray. Don't turn or shuffle anything.")
                Text("3. Take other paper out of the lower cassette and slide the stack in the same way it came out, printed side up.")
                Text("4. Push the cassette in and print the backs.")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button({ runner.goOn() }) { Text("Print the backs") }
                    TextButton({ runner.cancel() }) { Text("Stop here") }
                }
                Note("If the backs come out upside down or in the wrong order, Settings has a switch for each under Guided flip.")
            }
            is PrintState.Stopped -> {
                Text("Printing stopped", style = MaterialTheme.typography.titleLarge)
                Panel(attention = true) { Text(s.message) }
                if (s.total > 0) {
                    Text(if (s.done == 0) "No sheet was finished." else "${s.done} of ${s.total} sheets were finished. Going on starts with sheet ${s.done + 1}, so take out that sheet if it's half printed.")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button({ runner.goOn() }) { Text(if (s.done == 0) "Try again" else "Go on") }
                        TextButton({ runner.cancel() }) { Text("Give up") }
                    }
                } else Button({ runner.cancel(); back() }) { Text("Close") }
            }
            is PrintState.Finished -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Text("Done: ${if (s.sheets == 1) "1 sheet" else "${s.sheets} sheets"}", style = MaterialTheme.typography.titleLarge)
                }
                Note(s.title)
                Button(::leave) { Text("Close") }
            }
        }
    }
}

/** The printed stack going back into the cassette without being turned. */
@Composable
private fun StackPicture() {
    val line = MaterialTheme.colorScheme.primary
    val paper = MaterialTheme.colorScheme.surfaceContainerLowest
    val accent = MaterialTheme.colorScheme.secondary
    Canvas(Modifier.fillMaxWidth().height(170.dp).semantics { contentDescription = "The printed stack goes from the output tray straight into the lower cassette, printed side up" }) {
        val u = size.height / 170f
        val x = size.width / 2 - 130 * u
        val stroke = Stroke(2.5f * u)
        drawRoundRect(line, Offset(x, 20 * u), Size(120 * u, 100 * u), CornerRadius(8 * u), style = stroke)
        drawLine(line, Offset(x + 10 * u, 70 * u), Offset(x + 110 * u, 70 * u), 2.5f * u)
        drawRoundRect(line, Offset(x + 8 * u, 126 * u), Size(104 * u, 18 * u), CornerRadius(3 * u), style = stroke)
        for (i in 0..2) {
            val o = Offset(x + (160 + i * 4) * u, (40 - i * 4) * u)
            drawRect(paper, o, Size(80 * u, 56 * u)); drawRect(line, o, Size(80 * u, 56 * u), style = Stroke(1.5f * u))
        }
        for (i in 0..2) drawLine(line, Offset(x + 180 * u, (46 + i * 10) * u), Offset(x + 236 * u, (46 + i * 10) * u), 2 * u)
        val arrow = Path().apply { moveTo(x + 205 * u, 104 * u); quadraticTo(x + 200 * u, 138 * u, x + 124 * u, 136 * u) }
        drawPath(arrow, accent, style = Stroke(3 * u))
        drawPath(Path().apply { moveTo(x + 118 * u, 136 * u); lineTo(x + 130 * u, 129 * u); lineTo(x + 130 * u, 143 * u); close() }, accent)
    }
}
