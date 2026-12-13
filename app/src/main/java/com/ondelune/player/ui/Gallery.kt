package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.skin.SkinInfo
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun SkinPreview(info: SkinInfo, installedTick: Int, modifier: Modifier) {
    val context = LocalContext.current
    val img by produceState<ImageBitmap?>(null, info.id, installedTick) {
        value = withContext(Dispatchers.IO) { SkinStore.preview(context, info.id) }
    }
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(info.swatch))) {
        val i = img
        if (i != null) {
            Image(i, contentDescription = info.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Canvas(Modifier.fillMaxSize()) {
                val c = androidx.compose.ui.geometry.Offset(size.width * 0.46f, size.height * 0.5f)
                val r = size.minDimension * 0.3f
                drawCircle(Color.Black.copy(alpha = 0.8f), r, c)
                drawCircle(info.swatch.getOrElse(1) { Color.White }.copy(alpha = 0.7f), r * 0.33f, c)
                drawCircle(Color.White.copy(alpha = 0.15f), r, c, style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
            }
        }
    }
}

/** The skin gallery: bundled previews, per-skin downloads with gold progress rings, and "Download all". */
@Composable
fun GalleryContent(state: AppState, onboarding: Boolean, onDone: () -> Unit) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    val view = LocalView.current
    val downloads by SkinStore.downloads.collectAsState()
    val installed by SkinStore.installed.collectAsState()
    val prefsVersion by com.ondelune.player.Prefs.version.collectAsState()
    val current = remember(prefsVersion) { Prefs.skinId }
    val metered = remember { SkinStore.isMetered(context) }
    // Onboarding shows every room, Midnight included, so the choice can always be changed back.
    val skins = SkinStore.catalog
    // A room tapped before it was downloaded is put into use as soon as its download finishes.
    var pendingUse by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(installed, pendingUse) {
        val p = pendingUse
        if (p != null && p in installed) {
            Prefs.skinId = p
            pendingUse = null
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(170.dp),
        contentPadding = PaddingValues(20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.widthIn(max = 900.dp).fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text(if (onboarding) "Choose your room" else "Skins", color = skin.text, fontFamily = skin.display, fontSize = 32.sp)
                Text(
                    "Each skin changes the room, the deck, the arm, the light and the sound of the mechanics.",
                    color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                )
                if (metered) {
                    Spacer(Modifier.height(6.dp))
                    Text("You are on a metered connection. Skins are a few megabytes each.", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GoldButton("Download all") {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        SkinStore.downloadAll(context)
                    }
                    if (onboarding) {
                        val chosen = SkinStore.catalog.firstOrNull { it.id == current }?.name ?: "Midnight"
                        GoldButton("Continue with $chosen", filled = true) { onDone() }
                    } else {
                        GoldButton("Close", filled = true) { onDone() }
                    }
                }
            }
        }
        items(skins, key = { it.id }) { info ->
            val d = downloads[info.id]
            val has = info.id in installed
            Column(
                Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .tap {
                        // Tapping the whole card chooses the room; one not yet downloaded is fetched first.
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        if (has || info.id == SkinStore.BUILT_IN) {
                            Prefs.skinId = info.id
                        } else {
                            pendingUse = info.id
                            if (d?.running != true) SkinStore.download(context, info.id)
                        }
                    }
                    .background(Color.White.copy(alpha = 0.03f))
                    .border(if (current == info.id) 2.dp else 1.dp, if (current == info.id) skin.accent else skin.accent.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                    .padding(12.dp),
            ) {
                Box {
                    SkinPreview(info, installed.size, Modifier.fillMaxWidth().aspectRatio(1f))
                    if (d != null && d.running) {
                        Canvas(Modifier.size(54.dp).align(Alignment.Center)) {
                            drawCircle(Color.Black.copy(alpha = 0.55f), size.minDimension / 2)
                            drawProgressRing(d.progress, skin.accentBright, skin.accent.copy(alpha = 0.2f), 3.dp.toPx())
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(info.name, color = skin.text, fontFamily = skin.display, fontSize = 18.sp)
                // v1.0.6: the tagline always takes two lines, so every card in a row is the same height.
                Text(
                    info.tagline, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp,
                    lineHeight = 17.sp, minLines = 2, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                // v1.0.6: Use and Refresh on the first line, Delete on its own below (three chips no longer fit and
                // the last one was cut off); every card keeps the same two lines.
                Row(Modifier.height(34.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    when {
                        d != null && d.running -> Text("Downloading ${(d.progress * 100).toInt()}%", color = skin.accent, fontSize = 12.sp, fontFamily = skin.body)
                        has -> {
                            if (current != info.id) {
                                Chip("Use", false) {
                                    view.haptic(HapticFeedbackConstants.CONFIRM)
                                    Prefs.skinId = info.id
                                }
                            } else {
                                Chip("In use", true) { }
                            }
                            if (info.id != SkinStore.BUILT_IN) {
                                Chip("Refresh", false) { SkinStore.download(context, info.id) }
                            }
                        }
                        else -> Chip(if (d?.error != null) "Try again" else "Download", false) {
                            if (onboarding) pendingUse = info.id
                            SkinStore.download(context, info.id)
                        }
                    }
                }
                Box(Modifier.height(28.dp).padding(top = 6.dp), contentAlignment = Alignment.CenterStart) {
                    if (has && info.id != SkinStore.BUILT_IN && d?.running != true) {
                        Text(
                            "Delete",
                            color = skin.textDim.copy(alpha = 0.75f),
                            fontFamily = skin.body,
                            fontSize = 12.sp,
                            letterSpacing = 1.1.sp,
                            modifier = Modifier.tap {
                                if (current == info.id) Prefs.skinId = SkinStore.BUILT_IN
                                SkinStore.delete(context, info.id)
                            }.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
                if (pendingUse == info.id && d?.running == true) {
                    Text("Will be used when ready", color = skin.textDim, fontSize = 11.sp, fontFamily = skin.body)
                }
                val err = d?.error
                if (err != null && d?.running != true) {
                    Text(err, color = Color(0xFFE57373), fontSize = 11.sp, fontFamily = skin.body)
                }
            }
        }
    }
}

@Composable
fun GalleryOverlay(state: AppState) {
    val ui = state.ui
    AnimatedVisibility(ui.galleryOpen, enter = fadeIn(tween(300)), exit = fadeOut(tween(300))) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFA0A0D16), Color(0xFF040507))))
                .tap { }
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            GalleryContent(state, onboarding = false) { ui.galleryOpen = false }
        }
    }
}
