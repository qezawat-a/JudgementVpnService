package com.judgementray.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.judgementray.app.ui.JudgementRayRoot
import com.judgementray.app.ui.theme.JudgementRayTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            JudgementRayTheme {
                JudgementRayRoot()
            }
        }
    }
}
