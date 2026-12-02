package com.invictus.xmd.ui.grabber

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.ui.theme.AppTheme
import com.invictus.xmd.ui.theme.XmdTheme
import com.invictus.xmd.ui.theme.rememberThemeTransitionState

/** Full-screen "Grab from this site" crawler: scan a page (+ depth), pick files, queue them. */
class GrabberActivity : ComponentActivity() {

    private val main = Handler(Looper.getMainLooper())

    override fun attachBaseContext(newBase: Context?) {
        com.invictus.xmd.utils.AppUiScale.attach(this, newBase)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        val startUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (startUrl.isBlank()) {
            finish()
            return
        }
        val barStyle = SystemBarStyle.auto(
            lightScrim = Color(0xFFF4F6F9).toArgb(),
            darkScrim = (if (Settings.isAmoledMode()) Color.Black else Color(0xFF0E1521)).toArgb(),
        ) { Settings.isDarkMode() }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false

        setContent {
            XmdTheme(transitionState = rememberThemeTransitionState()) {
                GrabberScreen(
                    startUrl = startUrl,
                    postToMain = { r -> main.post(r) },
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onQueued = {
                        startActivity(
                            Intent(this, com.invictus.xmd.ui.MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                .putExtra(com.invictus.xmd.ui.MainActivity.EXTRA_OPEN_DOWNLOADS, true),
                        )
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_URL = "grabber_url"
        fun intent(context: Context, url: String) =
            Intent(context, GrabberActivity::class.java).putExtra(EXTRA_URL, url)
    }
}
