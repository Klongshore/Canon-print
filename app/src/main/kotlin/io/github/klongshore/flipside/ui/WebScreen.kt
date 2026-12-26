package io.github.klongshore.flipside.ui

import android.annotation.SuppressLint
import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.service.FlipsidePrintService

/** Shows a web page and hands it to Android's print screen, which can lay it out for any paper. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(model: MainModel, back: () -> Unit) {
    val context = LocalContext.current
    var address by rememberSaveable { mutableStateOf(model.webAddress) }
    var loading by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    val web = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, icon: android.graphics.Bitmap?) { loading = true; address = url }
                override fun onPageFinished(view: WebView, url: String) { loading = false; loaded = true }
                override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) = request.url.scheme !in listOf("http", "https")
            }
        }
    }
    DisposableEffect(Unit) { onDispose { web.destroy() } }

    fun open() {
        val typed = address.trim()
        if (typed.isEmpty()) return
        web.loadUrl(if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(typed)) typed else "https://$typed")
    }
    LaunchedEffect(Unit) { if (address.isNotBlank()) open() }
    BackHandler(loaded && web.canGoBack()) { web.goBack() }

    Page("Print a web page", back, scroll = false, bottom = {
        BottomAction {
            Text("Android's print screen opens next. Pick MX920 with Flipside, then check Two-sided.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Button({ printPage(context, web) }, enabled = loaded && !loading) { Text("Print") }
        }
    }) {
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Web address") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions { open() })
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        AndroidView({ web }, Modifier.weight(1f).fillMaxWidth().padding(bottom = 8.dp).clipToBounds())
    }
}

private fun printPage(context: Context, web: WebView) {
    val usual = context.flipside.prefs.now.print
    val name = web.title?.ifBlank { null } ?: "Web page"
    context.getSystemService(PrintManager::class.java).print(name, web.createPrintDocumentAdapter(name), PrintAttributes.Builder()
        .setMediaSize(FlipsidePrintService.mediaSize(usual.paper))
        .setColorMode(if (usual.color) PrintAttributes.COLOR_MODE_COLOR else PrintAttributes.COLOR_MODE_MONOCHROME)
        .setDuplexMode(FlipsidePrintService.duplexMode(usual.duplex)).build())
}
