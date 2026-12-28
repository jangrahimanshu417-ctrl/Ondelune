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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.absoluteValue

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

/** v2.0: the Signature rooms (gold foil, the J-arm, the evening); the rest are Classic. 2.6.0: a room list entry
 * marked "signature" joins them, so a new Signature room needs no app update. */
val SIGNATURE_ROOMS = setOf("taj", "riviera")

/**
 * v2.0: a room's picture for its picker card: its own full view when downloaded, else the tall card bundled with
 * the app (skins_preview/<id>_card.webp), else the square preview. Loaded off the main thread.
 */
@Composable
private fun rememberRoomCard(info: SkinInfo, installed: Boolean): ImageBitmap? {
    val context = LocalContext.current
    // 2.16.0: packVersion too, so the card shows the new picture right after a room update (Refresh).
    val pv by SkinStore.packVersion.collectAsState()
    val img by produceState<ImageBitmap?>(null, info.id, installed, pv) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                (if (installed || info.id == SkinStore.BUILT_IN) SkinStore.thumb(context, info.id, "portrait_full.webp", 720, 1440) else null)
                    ?: context.assets.open("skins_preview/${info.id}_card.webp").use { it.readBytes() }.let { b ->
                        android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap()
                    }
            }.getOrNull() ?: runCatching { SkinStore.preview(context, info.id) }.getOrNull()
        }
    }
    return img
}

/**
 * 2.14.0: a room tapped before it was downloaded is put into use as soon as its download finishes, even when the
 * picker was closed meanwhile; a process-lifetime collector watches SkinStore. A failed download drops it.
 */
internal object PendingRoom {
    var id by mutableStateOf<String?>(null)
        private set
    // The download state seen when the room was chosen, so an earlier failure is not taken for this download's.
    private var baseline: com.ondelune.player.skin.DownloadState? = null
    private var job: Job? = null
    // The room in use when the choice was made: if the listener picks another room meanwhile (Look, etc.), the
    // finished download no longer takes over.
    private var skinAtSet: String? = null

    fun set(value: String?) {
        baseline = value?.let { SkinStore.downloads.value[it] }
        skinAtSet = Prefs.skinId
        id = value
        if (value != null && job == null) {
            job = MainScope().launch {
                combine(SkinStore.installed, SkinStore.downloads) { i, d -> i to d }.collect { (inst, downs) ->
                    val p = id ?: return@collect
                    val d = downs[p]
                    if (p in inst && d?.running != true) {
                        id = null
                        if (Prefs.skinId == skinAtSet) Prefs.skinId = p
                    } else if (d != null && d !== baseline && !d.running && d.error != null) {
                        id = null
                    }
                }
            }
        }
    }
}

/**
 * v2.0 room picker ("choose your room"): one large card per room, swiped sideways, with the room's own picture,
 * its name in wide-spaced capitals over a soft dark gradient and a Signature or Classic tag; the neighbours peek
 * in at the sides, smaller and dimmer. Tapping a card (or "Use this room") chooses it; a room not yet downloaded
 * is fetched first and put into use when ready.
 */
@Composable
fun GalleryContent(state: AppState, onboarding: Boolean, onDone: () -> Unit) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    val view = LocalView.current
    val downloads by SkinStore.downloads.collectAsState()
    val installed by SkinStore.installed.collectAsState()
    val prefsVersion by com.ondelune.player.Prefs.version.collectAsState()
    // 2.16.0: a chosen room that is not on this phone (e.g. restored from a backup) plays as Midnight; the card says so
    // and that room offers its Download button instead of a disabled "In use".
    val current = remember(prefsVersion, installed) { Prefs.skinId.takeIf { it in installed || it == SkinStore.BUILT_IN } ?: SkinStore.BUILT_IN }
    val metered = remember { SkinStore.isMetered(context) }
    // 2.16.0: observed, so rooms that arrive with the online index appear while the picker is open.
    val catVer by SkinStore.catalogVersion.collectAsState()
    val skins = remember(catVer) { SkinStore.catalog }
    val pendingUse = PendingRoom.id
    val scope = rememberCoroutineScope()
    // 2.16.0: only the first page; the pager is keyed by id, so the shown card stays put when rooms are added.
    val startPage = remember { skins.indexOfFirst { it.id == current }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = startPage) { skins.size }
    fun choose(info: SkinInfo) {
        view.haptic(HapticFeedbackConstants.CONFIRM)
        val d = downloads[info.id]
        if (info.id in installed || info.id == SkinStore.BUILT_IN) {
            PendingRoom.set(null)
            Prefs.skinId = info.id
        } else {
            PendingRoom.set(info.id)
            if (d?.running != true) SkinStore.download(context, info.id)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        // v2.2.0 final: on the 369 dp cover screen "Download and use" + "Continue with …" overflowed and clipped; stack it.
        // (read in the BoxWithConstraints scope itself: maxWidth is not reachable from inside the Column — DSL marker)
        val stackContinue = maxWidth < 560.dp
        // The card keeps a tall room proportion and leaves room for the title and the buttons.
        // ...and never pushes the buttons off a short screen (about 250 dp go to the title, dots and buttons).
        val cardH = minOf(maxHeight * (if (wide) 0.66f else 0.62f), maxHeight - 250.dp).coerceAtLeast(150.dp)
        val cardW = minOf(cardH * 0.5f, maxWidth * (if (wide) 0.34f else 0.78f))
        val side = (maxWidth - cardW) / 2
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(if (wide) 10.dp else 22.dp))
            Text(
                "Choose your room", color = skin.text.copy(alpha = 0.92f), fontFamily = skin.display, fontSize = 26.sp,
                letterSpacing = 0.6.sp,
            )
            if (metered) {
                // v2.2.0 final: on a narrow screen this wrapped edge to edge, left-aligned; centred with a margin like the title.
                Text("You are on a metered connection. Rooms are a few megabytes each.", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
            }
            Spacer(Modifier.height(if (wide) 8.dp else 18.dp))
            HorizontalPager(
                state = pager,
                contentPadding = PaddingValues(horizontal = side),
                pageSpacing = 14.dp,
                modifier = Modifier.fillMaxWidth().height(cardH),
                key = { skins[it].id },
            ) { page ->
                val info = skins[page]
                val off = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                RoomCard(
                    info = info,
                    has = info.id in installed || info.id == SkinStore.BUILT_IN,
                    inUse = current == info.id,
                    progress = downloads[info.id]?.takeIf { it.running }?.progress,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val s = 1f - 0.08f * off
                            scaleX = s
                            scaleY = s
                            alpha = 1f - 0.45f * off
                        }
                        .tap { if (page == pager.currentPage) choose(info) else scope.launch { pager.animateScrollToPage(page) } },
                )
            }
            Spacer(Modifier.height(14.dp))
            // The page dots.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                skins.forEachIndexed { i, _ ->
                    val on = i == pager.currentPage
                    Box(
                        Modifier.size(if (on) 7.dp else 5.dp).clip(RoundedCornerShape(50))
                            .background(if (on) skin.accentBright else skin.textDim.copy(alpha = 0.35f)),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            val info = skins.getOrNull(pager.currentPage)
            if (info != null) {
                val d = downloads[info.id]
                val has = info.id in installed || info.id == SkinStore.BUILT_IN
                val chosen = skins.firstOrNull { it.id == current }?.name ?: "Midnight"
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    when {
                        d != null && d.running -> Text(
                            if (pendingUse == info.id) "Downloading ${(d.progress * 100).toInt()}%, used when ready" else "Downloading ${(d.progress * 100).toInt()}%",
                            color = skin.accent, fontSize = 13.sp, fontFamily = skin.body,
                        )
                        current == info.id -> GoldButton("In use", enabled = false) { }
                        has -> GoldButton("Use this room", filled = true) { choose(info) }
                        else -> GoldButton(if (d?.error != null) "Try again" else "Download and use", filled = true) { choose(info) }
                    }
                    if (onboarding) {
                        if (!stackContinue) GoldButton("Continue with $chosen") { onDone() }
                    } else {
                        GoldButton("Close") { onDone() }
                    }
                }
                if (onboarding && stackContinue) {
                    Spacer(Modifier.height(10.dp))
                    GoldButton("Continue with $chosen") { onDone() }
                }
                val err = d?.error
                if (err != null && d?.running != true) {
                    Spacer(Modifier.height(6.dp))
                    Text(err, color = Color(0xFFE57373), fontSize = 11.sp, fontFamily = skin.body)
                }
                // Refresh and Delete stay available, quietly, for a downloaded room.
                if (has && info.id != SkinStore.BUILT_IN && d?.running != true) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Box(
                            Modifier.heightIn(min = 40.dp).tap { SkinStore.download(context, info.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "Refresh", color = skin.textDim.copy(alpha = 0.75f), fontFamily = skin.body, fontSize = 12.sp,
                                letterSpacing = 1.1.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                        Box(
                            Modifier.heightIn(min = 40.dp).tap {
                                val del = {
                                    if (Prefs.skinId == info.id) Prefs.skinId = SkinStore.BUILT_IN
                                    // 2.16.0: cancels a running refresh and deletes the files off the main thread.
                                    SkinStore.deleteInBackground(context, info.id)
                                }
                                // During first-time setup the choice sheet sits under the setup screen: delete directly there.
                                if (onboarding) {
                                    del()
                                } else {
                                    state.ui.choice = ChoiceRequest("Delete ${info.name}?", listOf("Delete", "Keep it"), 1) { pick ->
                                        if (pick == 0) del()
                                    }
                                }
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "Delete", color = skin.textDim.copy(alpha = 0.75f), fontFamily = skin.body, fontSize = 12.sp,
                                letterSpacing = 1.1.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One room's card: the picture, a soft dark gradient at the foot, the name, a gold rule and the tier tag. */
@Composable
private fun RoomCard(info: SkinInfo, has: Boolean, inUse: Boolean, progress: Float?, modifier: Modifier) {
    val skin = LocalSkin.current
    val img = rememberRoomCard(info, has)
    val shape = RoundedCornerShape(24.dp)
    val gold = Color(0xFFD6B46E)
    Box(
        modifier
            .clip(shape)
            .background(Brush.linearGradient(info.swatch))
            .border(if (inUse) 1.5.dp else 0.75.dp, if (inUse) gold else gold.copy(alpha = 0.22f), shape),
    ) {
        val i = img
        if (i != null) {
            Image(
                i, contentDescription = info.name, contentScale = ContentScale.Crop,
                alignment = BiasAlignment(0f, -0.25f), modifier = Modifier.fillMaxSize(),
            )
        } else {
            SkinPreview(info, 0, Modifier.fillMaxSize())
        }
        // The foot of the card darkens softly so the name reads on any room.
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0.52f to Color.Transparent,
                    0.74f to Color(0x8C0A0908),
                    1f to Color(0xF20A0908),
                ),
            ),
        )
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp, start = 12.dp, end = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                info.name.uppercase(), color = Color(0xFFF2E6C9), fontFamily = skin.display, fontSize = 24.sp,
                letterSpacing = 6.sp, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = androidx.compose.ui.text.TextStyle(
                    shadow = androidx.compose.ui.graphics.Shadow(Color(0xCC000000), androidx.compose.ui.geometry.Offset(0f, 2f), 8f),
                ),
            )
            Spacer(Modifier.height(8.dp))
            Box(Modifier.width(96.dp).height(1.dp).background(gold.copy(alpha = 0.85f)))
            Spacer(Modifier.height(10.dp))
            if (info.id in SIGNATURE_ROOMS || info.signature) {
                Text(
                    "SIGNATURE", color = gold, fontFamily = skin.display, fontSize = 10.sp, letterSpacing = 3.sp,
                    modifier = Modifier.border(1.dp, gold.copy(alpha = 0.9f), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 3.dp),
                )
            } else {
                Text("CLASSIC", color = Color(0xFFC9BDA2), fontFamily = skin.display, fontSize = 10.sp, letterSpacing = 3.sp)
            }
        }
        if (progress != null) {
            Canvas(Modifier.size(58.dp).align(Alignment.Center)) {
                drawCircle(Color.Black.copy(alpha = 0.55f), size.minDimension / 2)
                drawProgressRing(progress, skin.accentBright, skin.accent.copy(alpha = 0.2f), 3.dp.toPx())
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
