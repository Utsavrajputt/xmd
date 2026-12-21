package com.invictus.xmd.share.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.share.FileServerService
import com.invictus.xmd.share.ShareSettings
import com.invictus.xmd.share.server.ServerState
import com.invictus.xmd.ui.theme.AppTheme
import com.invictus.xmd.ui.theme.AppWallpaperHost
import com.invictus.xmd.ui.theme.XmdTheme
import com.invictus.xmd.ui.theme.rememberThemeTransitionState

/** Wi-Fi Transfer: start/stop the server, QR, approvals, connected devices and settings. */
class TransferActivity : ComponentActivity() {

    private val viewModel: TransferViewModel by viewModels()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refreshSystemState() }

    override fun attachBaseContext(newBase: Context?) {
        com.invictus.xmd.utils.AppUiScale.attach(this, newBase)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        applyEdgeToEdge(Settings.isDarkMode())

        setContent {
            XmdTheme(transitionState = rememberThemeTransitionState()) {
                // Same wallpaper as the main screens; the bars and background turn translucent over it.
                AppWallpaperHost {
                    TransferRoute(
                        viewModel = viewModel,
                        onBack = { onBackPressedDispatcher.onBackPressed() },
                        onStart = ::startServer,
                        onRequestNotifications = ::requestNotifications,
                        onOpenStorageAccess = ::openStorageAccess,
                        onOpenBattery = ::openBatterySettings,
                    )
                }
            }
        }

        if (savedInstanceState == null &&
            ShareSettings(this).autoStart &&
            FileServerService.state.value is ServerState.UserStopped
        ) {
            startServer()
        }
    }

    override fun onStart() {
        super.onStart()
        FileServerService.screenVisible.value = true
        viewModel.refreshSystemState()
    }

    override fun onStop() {
        FileServerService.screenVisible.value = false
        super.onStop()
    }

    private fun startServer() {
        viewModel.start()
        requestNotifications()
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !viewModel.notificationsGranted) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(
                    Intent(
                        AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.fromParts("package", packageName, null),
                    ),
                )
            } catch (e: Exception) {
                try {
                    startActivity(Intent(AndroidSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (e2: Exception) {
                    Toast.makeText(this, R.string.storage_permission_denied, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.share_err_generic, Toast.LENGTH_LONG).show()
        }
    }

    private fun applyEdgeToEdge(isDarkMode: Boolean) {
        val barStyle = SystemBarStyle.auto(
            lightScrim = Color(0xFFF4F6F9).toArgb(),
            darkScrim = (if (Settings.isAmoledMode()) Color.Black else Color(0xFF0E1521)).toArgb(),
        ) { isDarkMode }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }
}
