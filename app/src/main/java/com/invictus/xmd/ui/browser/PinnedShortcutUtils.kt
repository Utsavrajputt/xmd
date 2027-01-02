package com.invictus.xmd.ui.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.security.MessageDigest

/**
 * Shared logic for the "Install Shortcut" pinned icons (see
 * BrowserFragment.installShortcut()): ids, launch intents, pinned state.
 */
object PinnedShortcutUtils {

    /** [APP]: own chrome-less window. [LINK]: a tab in the XMD browser. */
    enum class Mode { APP, LINK }

    /** APP keeps the old id, so icons added before this feature count as installed. */
    fun shortcutIdFor(url: String, mode: Mode): String =
        if (mode == Mode.APP) shortcutIdFor(url) else "link_" + shortcutIdFor(url)

    fun launchIntent(context: Context, url: String, title: String, mode: Mode): android.content.Intent {
        val target = if (mode == Mode.APP) com.invictus.xmd.ui.WebAppActivity::class.java
        else OpenShortcutActivity::class.java
        return android.content.Intent(context, target).apply {
            action = android.content.Intent.ACTION_VIEW
            // The data keeps each site in its own window (documentLaunchMode="intoExisting").
            data = android.net.Uri.parse(url)
            putExtra(com.invictus.xmd.ui.WebAppActivity.EXTRA_URL, url)
            putExtra(com.invictus.xmd.ui.WebAppActivity.EXTRA_TITLE, title)
            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    /** Same short, stable id scheme as before: a launcher-safe SHA-256
     *  prefix of the URL, since some OEM ShortcutManager implementations
     *  silently drop pin requests whose id is an entire (possibly very
     *  long, query-string-laden) URL. */
    fun shortcutIdFor(url: String): String =
        "webapp_" + MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(32)

    /** True if this URL has an enabled icon of that kind on the Home screen. */
    fun isPinned(context: Context, url: String, mode: Mode): Boolean {
        val id = shortcutIdFor(url, mode)
        return ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
            .any { it.id == id && it.isEnabled }
    }

    /**
     * Builds a crisp, non-stretched launcher icon from a (possibly small)
     * source bitmap: centers it with padding on a solid background at a
     * fixed target size, instead of handing a tiny favicon straight to
     * [IconCompat.createWithAdaptiveBitmap], which upscales/crops it into
     * the adaptive-icon mask and is what produced blurry/pixelated Home
     * screen icons before.
     */
    fun buildIcon(context: Context, favicon: Bitmap?, fallbackRes: Int): IconCompat {
        if (favicon == null) return IconCompat.createWithResource(context, fallbackRes)

        val canvasSize = ICON_CANVAS_PX
        val output = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)

        // Solid background so the padded favicon doesn't end up with a
        // transparent ring once the launcher applies its adaptive mask.
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawRoundRect(
            RectF(0f, 0f, canvasSize.toFloat(), canvasSize.toFloat()),
            canvasSize * 0.18f, canvasSize * 0.18f, bgPaint,
        )

        // Never upscale past the source's own resolution -- only ever
        // shrink to fit inside the padded content area, so a small
        // favicon stays sharp instead of being blown up and blurred.
        val contentBox = canvasSize - 2 * ICON_PADDING_PX
        val scale = minOf(
            contentBox.toFloat() / favicon.width,
            contentBox.toFloat() / favicon.height,
            1f,
        )
        val drawW = (favicon.width * scale)
        val drawH = (favicon.height * scale)
        val left = (canvasSize - drawW) / 2f
        val top = (canvasSize - drawH) / 2f

        val destRect = RectF(left, top, left + drawW, top + drawH)
        canvas.drawBitmap(favicon, null, destRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

        return IconCompat.createWithAdaptiveBitmap(output)
    }

    private const val ICON_CANVAS_PX = 192
    private const val ICON_PADDING_PX = 28

    fun pin(
        context: Context,
        shortcut: ShortcutInfoCompat,
        callbackIntentSender: android.content.IntentSender,
    ): Boolean = ShortcutManagerCompat.requestPinShortcut(context, shortcut, callbackIntentSender)
}
