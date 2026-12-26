package io.github.klongshore.flipside.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** A screen with a title, a way back and content in one readable column. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String, onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: @Composable () -> Unit = {},
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = actions,
            )
        },
        bottomBar = bottom,
    ) { inner ->
        Box(Modifier.padding(inner).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val column = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp)
            Column(if (scroll) column.verticalScroll(rememberScrollState()).padding(bottom = 24.dp) else column, verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

/** The main button of a screen, always in reach. */
@Composable
fun BottomAction(content: @Composable RowScope.() -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

@Composable
fun SectionTitle(text: String) = Text(text, Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@Composable
fun Panel(modifier: Modifier = Modifier, attention: Boolean = false, content: @Composable ColumnScope.() -> Unit) = Card(
    modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = if (attention) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer),
) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) }

@Composable
fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A setting that opens a menu of choices. */
@Composable
fun <T> Choice(label: String, options: List<T>, selected: T, name: (T) -> String, enabled: Boolean = true, note: String? = null, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, onClickLabel = "Change", role = Role.DropdownList) { open = true }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                if (note != null) Note(note)
            }
            Spacer(Modifier.width(12.dp))
            Text(name(selected), color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, fontWeight = FontWeight.Medium, modifier = Modifier.widthIn(max = 220.dp))
        }
        Box(Modifier.align(Alignment.BottomEnd)) {
            DropdownMenu(open, { open = false }) {
                for (o in options) DropdownMenuItem(
                    text = { Text(name(o), fontWeight = if (o == selected) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; onSelect(o) },
                )
            }
        }
    }
}

@Composable
fun Toggle(label: String, on: Boolean, enabled: Boolean = true, note: String? = null, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
        if (note != null) Note(note)
    }
    Spacer(Modifier.width(12.dp))
    Switch(on, null, enabled = enabled)
}

@Composable
fun Stepper(label: String, value: Int, range: IntRange, step: Int = 1, name: (Int) -> String = { "$it" }, onChange: (Int) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    IconButton({ onChange((value - step).coerceIn(range)) }, enabled = value > range.first) { Icon(Icons.Default.Remove, "Less: $label") }
    Text(name(value), Modifier.widthIn(min = 40.dp).semantics { contentDescription = "$label ${name(value)}" }, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    IconButton({ onChange((value + step).coerceIn(range)) }, enabled = value < range.last) { Icon(Icons.Default.Add, "More: $label") }
}

/** Two to four choices side by side. */
@Composable
fun <T> Segments(options: List<T>, selected: T, name: (T) -> String, enabled: (T) -> Boolean = { true }, onSelect: (T) -> Unit) =
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, o ->
            SegmentedButton(o == selected, { onSelect(o) }, SegmentedButtonDefaults.itemShape(i, options.size), enabled = enabled(o),
                icon = { if (options.size < 3) SegmentedButtonDefaults.Icon(o == selected) }) { Text(name(o), maxLines = 2) }
        }
    }

@Composable
fun LinkRow(icon: ImageVector, title: String, text: String? = null, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (text != null) Note(text)
    }
}
