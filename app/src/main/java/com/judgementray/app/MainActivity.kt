package com.judgementray.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.judgementray.app.data.local.AppPreferences
import com.judgementray.app.data.local.ThemeMode
import com.judgementray.app.ui.JudgementRayRoot
import com.judgementray.app.ui.theme.JudgementRayTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var preferences: AppPreferences

    /** Intents from the launcher shortcut / tile ("toggle VPN") handled by the root. */
    val pendingAction = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            val mode by preferences.themeMode.collectAsState(initial = ThemeMode.SYSTEM)
            val dark = when (mode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            JudgementRayTheme(darkTheme = dark) {
                JudgementRayRoot(pendingAction)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action == ACTION_TOGGLE || action == ACTION_CONNECT) pendingAction.value = action
        // Shared text (share sheet) -> import.
        if (action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { pendingAction.value = "import:$it" }
        }
        if (action == Intent.ACTION_VIEW) {
            intent.dataString?.let { pendingAction.value = "import:$it" }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.judgementray.app.TOGGLE"
        const val ACTION_CONNECT = "com.judgementray.app.CONNECT"
    }
}
