package io.github.klongshore.flipside.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

@Composable
fun FlipsideUi(model: MainModel, allowNotifications: () -> Unit) {
    val nav = rememberNavController()
    val route by model.route.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val importing by model.importing.collectAsStateWithLifecycle()

    fun go(to: String) = nav.navigate(to) { launchSingleTop = true }
    fun back() { if (!nav.popBackStack()) go(Route.HOME) }

    LaunchedEffect(route) {
        route?.let {
            if (it == Route.PROGRESS) allowNotifications()
            go(it)
            model.routeTaken()
        }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        NavHost(nav, Route.HOME) {
            composable(Route.HOME) { HomeScreen(model, ::go) }
            composable(Route.FIND) { FindScreen(::back) }
            composable(Route.PRINT) { PrintScreen(model, ::back) }
            composable(Route.PROGRESS) { ProgressScreen(::back) }
            composable(Route.WEB) { WebScreen(model, ::back) }
            composable(Route.SCAN) { ScanScreen(::back, ::go) }
            composable(Route.PAGES) { PagesScreen(model, ::back, ::go) }
            composable(Route.CAMERA) { CameraScreen(::back) { nav.popBackStack(); go(Route.PAGES) } }
            composable(Route.COPY) { CopyScreen(model, ::back, ::go) }
            composable(Route.STATUS) { StatusScreen(::back, ::go) }
            composable(Route.TEST) { TestScreen(::back, ::go) }
            composable(Route.HELP) { HelpScreen(::back) }
            composable(Route.SETTINGS) { SettingsScreen(::back, ::go) }
        }
        if (importing) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Card { Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(); Text("Opening") } }
        }
    }
    message?.let { text ->
        AlertDialog({ model.say(null) }, confirmButton = { TextButton({ model.say(null) }) { Text("OK") } }, text = { Text(text) })
    }
}
