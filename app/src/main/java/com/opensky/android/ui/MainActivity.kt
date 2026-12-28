package com.opensky.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.opensky.android.OpenskyApplication
import com.opensky.android.service.FloatingBarService
import com.opensky.android.service.OpenskyAccessibilityService
import com.opensky.android.ui.screens.HomeAndSettingsScreen
import com.opensky.android.ui.screens.PermissionStatus
import com.opensky.android.ui.theme.OpenskyTheme

class MainActivity : ComponentActivity() {
    private val permissionState = mutableStateOf(
        PermissionStatus(
            micGranted = false,
            overlayGranted = false,
            accessibilityEnabled = false,
        )
    )

    private val micLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshPermissions() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissions()
        val prefs = (application as OpenskyApplication).prefs

        setContent {
            OpenskyTheme {
                HomeAndSettingsScreen(
                    prefs = prefs,
                    permissions = permissionState.value,
                    onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onRequestOverlay = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName"),
                        )
                        startActivity(intent)
                    },
                    onOpenAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onStartBar = {
                        if (!Settings.canDrawOverlays(this)) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName"),
                            )
                            startActivity(intent)
                        } else {
                            FloatingBarService.start(this)
                        }
                    },
                    onStopBar = { FloatingBarService.stop(this) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        val mic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val overlay = Settings.canDrawOverlays(this)
        val a11y = OpenskyAccessibilityService.isConnected
        permissionState.value = PermissionStatus(
            micGranted = mic,
            overlayGranted = overlay,
            accessibilityEnabled = a11y,
        )
    }
}
