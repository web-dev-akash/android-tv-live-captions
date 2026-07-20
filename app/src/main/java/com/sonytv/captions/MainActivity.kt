package com.sonytv.captions

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.sonytv.captions.ui.theme.SonyTVCaptionsTheme
import com.sonytv.captions.ui.AppNavigation

/**
 * Main entry point for the Sony TV Captions app.
 *
 * Handles:
 *  - Runtime RECORD_AUDIO permission request
 *  - Hosts the Compose navigation graph
 */
class MainActivity : ComponentActivity() {

    // ---- Permission launcher ------------------------------------------------

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            // The CaptionsScreen observes permission state via ViewModel;
            // re-composing will pick up the new state automatically.
        }

    // -------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestMicPermissionIfNeeded()

        setContent {
            SonyTVCaptionsTheme {
                AppNavigation()
            }
        }
    }

    private fun requestMicPermissionIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
