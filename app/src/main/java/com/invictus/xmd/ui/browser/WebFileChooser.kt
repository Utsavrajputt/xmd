package com.invictus.xmd.ui.browser

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import com.invictus.xmd.R
import java.io.File

/**
 * `<input type="file">` for the in-app browser: the system chooser, plus camera capture when the page
 * accepts photos or videos. Must be created as a field of [fragment] (it registers result launchers).
 */
class WebFileChooser(private val fragment: Fragment) {

    private class Request(
        val webView: WebView,
        val callback: ValueCallback<Array<Uri>>,
        val mimeTypes: List<String>,
        val multiple: Boolean,
        val photo: Boolean,
        val video: Boolean,
        val captureOnly: Boolean,
    ) {
        var photoFile: File? = null
        var videoFile: File? = null
    }

    private var pending: Request? = null

    private val cameraPermission =
        fragment.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pending?.let { launch(it, camera = granted) }
        }

    private val chooser =
        fragment.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val request = pending ?: return@registerForActivityResult
            pending = null
            request.callback.onReceiveValue(
                if (result.resultCode == Activity.RESULT_OK) resultUris(request, result.data) else null,
            )
        }

    fun show(webView: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
        val context = fragment.context ?: return false
        cancel()
        val accept = params.acceptTypes.orEmpty()
            .flatMap { it.split(',') }
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        val mapped = accept.map { type ->
            if (type.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(type.drop(1))
            else type.takeIf { '/' in it }
        }
        // An extension Android doesn't know would be hidden by a filter, so show everything then.
        val mimeTypes = if (mapped.isEmpty() || null in mapped) listOf("*/*") else mapped.filterNotNull().distinct()
        val photo = mimeTypes.any { it == "*/*" || it.startsWith("image/") }
        val video = mimeTypes.any { it == "*/*" || it.startsWith("video/") }
        val request = Request(
            webView = webView,
            callback = callback,
            mimeTypes = mimeTypes,
            multiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE,
            photo = photo,
            video = video,
            captureOnly = params.isCaptureEnabled && (photo || video),
        )
        pending = request

        // The manifest declares CAMERA, so the capture intents throw unless it is granted.
        val needsAsk = (photo || video) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        if (needsAsk) cameraPermission.launch(Manifest.permission.CAMERA) else launch(request, camera = photo || video)
        return true
    }

    /** Answers the waiting page with "nothing picked"; with [webView], only if the request is that view's. */
    fun cancel(webView: WebView? = null) {
        val request = pending ?: return
        if (webView != null && request.webView !== webView) return
        pending = null
        request.callback.onReceiveValue(null)
    }

    private fun launch(request: Request, camera: Boolean) {
        val context = fragment.context ?: return cancel()
        try {
            val captures = if (camera) captureIntents(context, request) else emptyList()
            val intent = if (request.captureOnly && captures.size == 1) {
                captures.first()
            } else {
                val pick = Intent(Intent.ACTION_GET_CONTENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(request.mimeTypes.singleOrNull() ?: "*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, request.multiple)
                if (request.mimeTypes.size > 1) pick.putExtra(Intent.EXTRA_MIME_TYPES, request.mimeTypes.toTypedArray())
                val first = if (request.captureOnly && captures.isNotEmpty()) captures.first() else pick
                val extras = if (first === pick) captures else captures.drop(1)
                Intent.createChooser(first, null).putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
            }
            chooser.launch(intent)
        } catch (e: ActivityNotFoundException) {
            fail(context)
        } catch (e: SecurityException) {
            fail(context)
        }
    }

    private fun fail(context: Context) {
        cancel()
        Toast.makeText(context, R.string.web_upload_no_app, Toast.LENGTH_LONG).show()
    }

    private fun captureIntents(context: Context, request: Request): List<Intent> {
        val dir = File(context.cacheDir, UPLOAD_DIR).apply { mkdirs() }
        // Older captures have long been uploaded; a fresh one may still be read by its page.
        val stale = System.currentTimeMillis() - STALE_AFTER_MS
        dir.listFiles()?.filter { it.lastModified() < stale }?.forEach { it.delete() }

        val stamp = System.currentTimeMillis()
        val intents = mutableListOf<Intent>()
        if (request.photo) {
            val file = File(dir, "IMG_$stamp.jpg").also { request.photoFile = it }
            intents += captureIntent(context, MediaStore.ACTION_IMAGE_CAPTURE, file)
        }
        if (request.video) {
            val file = File(dir, "VID_$stamp.mp4").also { request.videoFile = it }
            intents += captureIntent(context, MediaStore.ACTION_VIDEO_CAPTURE, file)
        }
        return intents
    }

    private fun captureIntent(context: Context, action: String, file: File): Intent {
        val uri = providerUri(context, file)
        return Intent(action)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri(null, uri) }
    }

    private fun providerUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)

    private fun resultUris(request: Request, data: Intent?): Array<Uri>? {
        val clip = data?.clipData
        val picked = if (clip != null && clip.itemCount > 0) {
            (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
        } else {
            listOfNotNull(data?.data)
        }
        // content:// only: a file:// result could point the page at this app's private files.
        val safe = picked.filter { it.scheme == "content" }
        if (safe.isNotEmpty()) return safe.toTypedArray()
        // Camera apps that honour EXTRA_OUTPUT return no data; the file is the result.
        val context = fragment.context ?: return null
        val captured = listOfNotNull(request.photoFile, request.videoFile).firstOrNull { it.length() > 0 }
        return captured?.let { arrayOf(providerUri(context, it)) }
    }

    private companion object {
        const val UPLOAD_DIR = "web_uploads"
        const val STALE_AFTER_MS = 24 * 60 * 60 * 1000L
    }
}
