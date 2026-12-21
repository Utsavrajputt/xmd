package com.invictus.xmd.share.server

import android.content.Context
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** The bundled web UI (the assets/share folder). Only whitelisted names are ever served. */
class ShareAssets(private val context: Context) {
    private val cache = ConcurrentHashMap<String, ByteArray>()

    fun get(name: String): ByteArray? {
        if (name !in ALLOWED) return null
        cache[name]?.let { return it }
        return try {
            context.assets.open("share/$name").use { it.readBytes() }.also { cache[name] = it }
        } catch (e: IOException) {
            null
        }
    }

    companion object {
        val ALLOWED = setOf("index.html", "app.js", "style.css", "icons.svg")
    }
}
