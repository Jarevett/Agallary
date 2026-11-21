package com.agallary

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agallary.ui.GalleryRoot
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.theme.AgallaryTheme

class MainActivity : ComponentActivity() {

    private val vm: GalleryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        vm.openIncoming(intent)
        setContent {
            val prefs by vm.prefs.collectAsStateWithLifecycle()
            AgallaryTheme(themeMode = prefs.themeMode) {
                GalleryRoot(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.openIncoming(intent)
    }
}
