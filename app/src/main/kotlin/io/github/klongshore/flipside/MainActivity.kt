package io.github.klongshore.flipside

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import io.github.klongshore.flipside.ui.FlipsideTheme
import io.github.klongshore.flipside.ui.FlipsideUi
import io.github.klongshore.flipside.ui.MainModel

class MainActivity : ComponentActivity() {
    private val model: MainModel by viewModels()
    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) model.handle(intent)
        setContent { FlipsideTheme { FlipsideUi(model, ::allowNotifications) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        model.handle(intent)
    }

    override fun onStart() { super.onStart(); flipside.status.refresh() }

    /** Asked for at the first print, when it's clear what the notifications are for. */
    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    companion object { const val SHOW_PROGRESS = MainModel.SHOW }
}
