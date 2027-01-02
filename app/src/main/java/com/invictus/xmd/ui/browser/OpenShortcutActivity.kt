package com.invictus.xmd.ui.browser

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.invictus.xmd.ui.MainActivity

/**
 * Target of a "Create shortcut" Home screen icon. Launchers start shortcuts with CLEAR_TASK,
 * so pointing one straight at MainActivity would throw away the running browser; this
 * invisible step (own task) forwards the link to it instead.
 */
class OpenShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.data?.let { url ->
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(url)
                    .putExtra(MainActivity.EXTRA_OPEN_IN_BROWSER, true)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    ),
            )
        }
        finish()
    }
}
