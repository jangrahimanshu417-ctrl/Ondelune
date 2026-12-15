package com.ondelune.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * v2.0 label rings: each room frames the album art on its record with its own ring (gold foil for the Signature
 * rooms, brass for the Classic ones): Taj a jaali of stars, Riviera a wave scroll, Marine Drive a string of
 * pearls, Mayfair Fog acanthus, The Bund deco fans, Salon Deco chevrons. Perfectly round pictures (a pattern
 * wrapped in code, see the art notes), transparent inside, so the art shows through. Decoded once, on first use,
 * from the app's assets; a room without a ring (or a picture that cannot be read) keeps the plain label.
 */
object LabelRings {
    // 2.0.1: the user preferred the classic label, so no room draws a ring (the art stays for a later return).
    private val ROOMS = emptySet<String>()

    @Volatile private var app: Context? = null
    private val cache = HashMap<String, ImageBitmap?>()

    fun init(context: Context) {
        app = context.applicationContext
    }

    /** The ring for a room id, or null. */
    @Synchronized
    fun forRoom(id: String): ImageBitmap? {
        if (id !in ROOMS) return null
        if (cache.containsKey(id)) return cache[id]
        val ctx = app
        val b = if (ctx == null) null else runCatching {
            ctx.assets.open("rings/$id.webp").use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            }?.asImageBitmap()
        }.getOrNull()
        if (ctx != null) cache[id] = b // before init, try again later
        return b
    }
}
