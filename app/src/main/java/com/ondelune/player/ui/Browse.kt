package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.ondelune.player.Prefs
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Album
import com.ondelune.player.library.Library
import com.ondelune.player.library.rememberAlbumArt
import com.ondelune.player.skin.SkinSpec
import com.ondelune.player.skin.SkinStore
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v0.8 "The record is the only door to your music". Touching the record box (or swiping up) opens this
 * full-screen browse screen in one of three styles: Music cards (a 3D carousel like the Concierge settings,
 * in deep lacquer), the Record crate (BrowseCrate.kt) or The wall (PlaylistWall.kt). Opening an album from
 * any style is the sleeve pull: the sleeve slides forward and grows, the record peeks out of it (turning while
 * that album plays) and the cream liner notes list its tracks.
 */

enum class BrowseStyle { CARDS, CRATE, WALL }

/** The style in use: the listener's choice, or for "Room's choice" the pack's own, else the map per room. */
internal fun browseStyleFor(spec: SkinSpec, pref: String): BrowseStyle {
    val key = if (pref == "room" || pref !in Prefs.BROWSE_STYLES) {
        spec.browse.style ?: when (spec.id) {
            "kissa", "study", "gramophone" -> "crate"
            "salon", "shanghai", "noir" -> "wall"
            else -> "cards"
        }
    } else {
        pref
    }
    return when (key) {
        "crate" -> BrowseStyle.CRATE
        "wall" -> BrowseStyle.WALL
        else -> BrowseStyle.CARDS
    }
}

private const val MUSIC_CARD_RATIO = 1.55f

private fun mixF(a: Float, b: Float, t: Float): Float = a + (b - a) * t

// ---------------------------------------------------------------- The screen

/** The browse screen, shown while [UiState.crateOpen] (it replaced the v0.7 crate sheet; the names stay). */
@Composable
fun BrowseScreen(state: AppState) {
    val ui = state.ui
    val reduce = rememberReduceMotion()
    val appear = remember { Animatable(0f) }
    LaunchedEffect(ui.crateOpen) {
        if (ui.crateOpen) {
            if (reduce) appear.snapTo(1f) else appear.animateTo(1f, spring(dampingRatio = 0.9f, stiffness = 300f))
        } else {
            if (reduce) appear.snapTo(0f) else appear.animateTo(0f, tween(340, easing = FastOutSlowInEasing))
            // The next visit starts at the overview, with no album pulled out.
            ui.crateStack = emptyList()
            ui.browsePage = false
        }
    }
    val visible by remember { derivedStateOf { ui.crateOpen || appear.value > 0.001f } }
    if (!visible) return

    val skin = LocalSkin.current
    val prefsVersion by Prefs.version.collectAsState()
    val style = remember(prefsVersion, skin.spec) { browseStyleFor(skin.spec, Prefs.browseStyle) }
    SideEffect { FrameMeter.browse = style.name.lowercase() } // v0.9.5 T1
    val look = rememberSettingsLook()
    // The lamp's night also settles on the browse screen: a warm, dark veil (Suite, then Candlelit).
    val nightTarget = if (ui.lampStep > 0) 0.24f else 0f // v1.0.7: Suite only
    val night by animateFloatAsState(nightTarget, tween(if (reduce) 0 else 900), label = "browseNight")
    val nightInk = remember { Color(0xFF140B05) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val hPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val origin = ui.crateOrigin
        // It grows out of the record box (or rises from below after a swipe up), with a soft dissolve.
        val pivot = if (origin == null) {
            TransformOrigin(0.5f, 0.9f)
        } else {
            TransformOrigin((origin.x / wPx).coerceIn(0f, 1f), (origin.y / hPx).coerceIn(0f, 1f))
        }
        val startScale = if (origin == null) 0.9f else 0.12f
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val e = appear.value
                    alpha = (e * 1.6f).coerceIn(0f, 1f)
                    val sc = startScale + (1f - startScale) * e.coerceIn(0f, 1.05f)
                    scaleX = sc
                    scaleY = sc
                    transformOrigin = pivot
                }
                .pointerInput(Unit) { detectTapGestures { } }
                .drawWithContent {
                    drawContent()
                    if (night > 0.005f) drawRect(nightInk, alpha = night)
                },
        ) {
            when (style) {
                BrowseStyle.CARDS -> MusicCards(state, look)
                BrowseStyle.CRATE -> RecordCrate(state, look)
                BrowseStyle.WALL -> BrowseWall(state, look)
            }
            SleevePullLayer(state, look)
        }
    }
}

/** The browse screen's top bar: back (or close), the title in small caps, the engraved magnifier and the queue. */
@Composable
internal fun BrowseTopBar(state: AppState, look: SettingsLook, title: String, modifier: Modifier = Modifier) {
    val ui = state.ui
    val view = LocalView.current
    Box(modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 6.dp, top = 4.dp)) {
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { if (!ui.back()) ui.crateOpen = false }
        }
        SmallCaps(title, look.gold, Modifier.align(Alignment.Center), size = 10.sp, spacing = 3.4.sp)
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            MondayCrescent(state) // v2.2.0: this week's selection is waiting
            Box(
                Modifier
                    .size(40.dp)
                    .tap {
                        view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                        ui.searchOpen = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                EngravedRowIcon(RowIcon.RESCAN, Modifier.size(21.dp))
            }
            GlyphIcon(Glyph.QUEUE, look.goldBright, 18.dp) { ui.queueOpen = true }
        }
    }
}

// ---------------------------------------------------------------- A · Music cards

/** Deep lacquer in the room's dark tone with a single gold hairline: never the settings' card stock. */
internal fun Modifier.lacquerStock(look: SettingsLook): Modifier = this.drawWithCache {
    val w = size.width
    val h = size.height
    val mid = lerp(look.stock, Color.Black, 0.38f)
    val deep = lerp(look.stock, Color.Black, 0.62f)
    val bg = Brush.verticalGradient(listOf(mid, deep, lerp(deep, Color.Black, 0.35f)))
    val gloss = Brush.linearGradient(
        listOf(Color.Transparent, Color.White.copy(alpha = 0.075f), Color.Transparent),
        Offset(w * 0.1f, 0f),
        Offset(w * 0.8f, h * 0.6f),
    )
    val inset = 6.dp.toPx()
    val rule = Stroke(0.8.dp.toPx())
    val ruleColor = look.gold.copy(alpha = 0.82f)
    val corner = CornerRadius(3.dp.toPx())
    val edge = look.gold.copy(alpha = 0.18f)
    val edgeStroke = Stroke(1f)
    onDrawBehind {
        drawRect(bg)
        drawRect(gloss)
        drawRect(edge, style = edgeStroke)
        drawRoundRect(ruleColor, Offset(inset, inset), Size(w - 2 * inset, h - 2 * inset), corner, style = rule)
    }
}

@Composable
private fun MusicCards(state: AppState, look: SettingsLook) {
    val ui = state.ui
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        var cardW: Dp = if (wide) maxWidth * 0.27f else maxWidth * 0.62f
        var cardH: Dp = cardW * MUSIC_CARD_RATIO
        val limit: Dp = maxHeight * 0.6f
        if (cardH > limit) {
            cardH = limit
            cardW = cardH / MUSIC_CARD_RATIO
        }
        val spacing: Dp = if (wide) cardW * 1.06f else cardW * 0.8f
        val shift: Dp = -(maxHeight * 0.02f)
        val margin: Dp = if (wide) 18.dp else 10.dp
        val pageW: Dp = minOf(maxWidth - margin * 2, 980.dp)

        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val cardWpx = with(density) { cardW.toPx() }
        val cardHpx = with(density) { cardH.toPx() }
        val shiftPx = with(density) { shift.toPx() }
        val cardRect = Rect(
            (wPx - cardWpx) / 2f,
            (hPx - cardHpx) / 2f + shiftPx,
            (wPx + cardWpx) / 2f,
            (hPx + cardHpx) / 2f + shiftPx,
        )
        val pageWpx = with(density) { pageW.toPx() }
        val gapPx = with(density) { 8.dp.toPx() }
        val pageRect = Rect(
            (wPx - pageWpx) / 2f,
            WindowInsets.statusBars.getTop(density) + gapPx,
            (wPx + pageWpx) / 2f,
            hPx - WindowInsets.navigationBars.getBottom(density) - gapPx,
        )

        // The dimmed, blurred room shows through (the room itself is blurred by settingsBackdrop).
        androidx.compose.foundation.layout.Spacer(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val veil = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.5f), Color.Black.copy(alpha = 0.72f)))
                    val vignette = Brush.radialGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.5f)),
                        Offset(size.width / 2f, size.height * 0.46f),
                        max(size.width, size.height) * 0.75f,
                    )
                    onDrawBehind {
                        drawRect(veil)
                        drawRect(vignette)
                    }
                },
        )
        val grow = remember { Animatable(0f) }
        MusicCarousel(
            state = state,
            look = look,
            cardW = cardW,
            cardH = cardH,
            spacing = spacing,
            shift = shift,
            fade = { (1f - grow.value / 0.4f).coerceIn(0f, 1f) },
        )
        MusicPageLayer(state, look, grow, cardRect, pageRect, pageW, columns = if (wide) 4 else 2)
        // 2.16.0: also without Music and audio access (the library then stays null, so the hint never showed).
        val noAccess = !rememberMusicAccess(state)
        if (ui.crateOpen && (state.library?.isEmpty == true || (state.library == null && noAccess))) {
            Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 70.dp)) {
                BrowseEmpty(false, look, Modifier.height(120.dp))
            }
        }
    }
}

/** 2.16.0: Music and audio access, as Root/Onboarding read it; re-checked when the crate opens or the library changes. */
@Composable
private fun rememberMusicAccess(state: AppState): Boolean {
    val context = LocalContext.current
    return remember(state.ui.crateOpen, state.library, state.libraryVersion) {
        androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_MEDIA_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}

@Composable
private fun MusicCarousel(
    state: AppState,
    look: SettingsLook,
    cardW: Dp,
    cardH: Dp,
    spacing: Dp,
    shift: Dp,
    fade: () -> Float,
) {
    val ui = state.ui
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val reduce = rememberReduceMotion()
    val density = LocalDensity.current
    val sections = BROWSE_SECTIONS
    val n = sections.size
    val startIndex = sections.indexOf(ui.crateTab).let { if (it < 0) 2 else it }
    val pos = remember { Animatable(startIndex.toFloat()) }
    val tilt = remember { Animatable(0f) }
    val dragPos = remember { floatArrayOf(0f) }
    val spacingPx = with(density) { spacing.toPx() }.coerceAtLeast(1f)
    val cardShape = remember { RoundedCornerShape(8.dp) }
    val lib = state.library
    val storeVersion by Store.version.collectAsState()
    val counts = remember(lib, storeVersion) { sections.map { sectionCountLabel(it, lib) } }

    // A page swiped to its neighbour (or a deep link) recentres the carousel there.
    LaunchedEffect(ui.crateTab) {
        val k = sections.indexOf(ui.crateTab)
        if (k >= 0 && !pos.isRunning && pos.value.roundToInt() != k) pos.snapTo(k.toFloat())
    }
    // A haptic tick for every card that passes the centre.
    LaunchedEffect(Unit) {
        var last = pos.value.roundToInt()
        snapshotFlow { pos.value.roundToInt() }.collect { k ->
            if (k != last) {
                last = k
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                ui.crateTab = sections[k.coerceIn(0, n - 1)]
            }
        }
    }

    fun settle(target: Int, velocity: Float) {
        val t = target.coerceIn(0, n - 1).toFloat()
        scope.launch {
            if (reduce) pos.snapTo(t) else pos.animateTo(t, spring(dampingRatio = 0.8f, stiffness = 260f), initialVelocity = velocity)
        }
        scope.launch {
            if (reduce) tilt.snapTo(0f) else tilt.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 300f))
        }
    }

    fun tapCard(i: Int) {
        if (i == pos.value.roundToInt()) {
            view.haptic(HapticFeedbackConstants.CONFIRM)
            ui.crateTab = sections[i]
            ui.crateStack = emptyList()
            ui.browsePage = true
        } else {
            settle(i, 0f)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade() }
            .pointerInput(spacingPx) {
                val tracker = VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = {
                        tracker.resetTracking()
                        dragPos[0] = pos.value
                        scope.launch { pos.stop() }
                    },
                    onDragEnd = {
                        val v = -tracker.calculateVelocity().x / spacingPx
                        settle((dragPos[0] + v * 0.18f).roundToInt(), v)
                    },
                    onDragCancel = { settle(dragPos[0].roundToInt(), 0f) },
                    onHorizontalDrag = { change, dx ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        dragPos[0] = (dragPos[0] - dx / spacingPx).coerceIn(-0.45f, n - 1 + 0.45f)
                        val p = dragPos[0]
                        val lean = if (reduce) 0f else (-dx * 0.25f).coerceIn(-2f, 2f)
                        scope.launch {
                            pos.snapTo(p)
                            tilt.snapTo(tilt.value * 0.7f + lean * 0.3f)
                        }
                    },
                )
            },
    ) {
        BrowseTopBar(state, look, "Ondelune · Records", Modifier.align(Alignment.TopCenter))
        for (i in 0 until n) {
            val tab = sections[i]
            val z by remember(i) { derivedStateOf { -(abs(i - pos.value) * 2f).roundToInt().toFloat() } }
            Box(
                Modifier
                    .align(Alignment.Center)
                    .offset(y = shift)
                    .size(cardW, cardH)
                    .zIndex(z)
                    .graphicsLayer {
                        val d = i - pos.value
                        val ad = abs(d)
                        translationX = d * spacingPx
                        translationY = ad * ad * size.height * 0.035f
                        rotationY = (d * CARD_YAW).coerceIn(-60f, 60f)
                        rotationZ = tilt.value * (1f - 0.5f * min(ad, 1f)) + (d * 2.5f).coerceIn(-6f, 6f)
                        val sc = if (ad <= 1f) 1f - 0.14f * ad else 0.86f - 0.1f * (ad - 1f)
                        scaleX = sc
                        scaleY = sc
                        alpha = if (ad <= 1.15f) 1f else (1f - (ad - 1.15f)).coerceIn(0f, 1f)
                        cameraDistance = 14f * this.density
                        shadowElevation = (14f - 7f * min(ad, 1f)).dp.toPx()
                        shape = cardShape
                        clip = true
                    }
                    .pointerInput(i) { detectTapGestures { tapCard(i) } },
            ) {
                MusicCardFace(state, tab, counts.getOrElse(i) { "" }, look, cardW) { min(abs(i - pos.value), 1f) }
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row {
                for (i in 0 until n) {
                    Spacer(
                        Modifier
                            .padding(horizontal = 5.dp)
                            .size(5.dp)
                            .drawWithCache {
                                onDrawBehind {
                                    val on = 1f - min(abs(i - pos.value), 1f)
                                    drawCircle(look.gold.copy(alpha = 0.3f + 0.7f * on), size.minDimension / 2f * (0.7f + 0.3f * on))
                                }
                            },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            SmallCaps("Swipe · tap the card to open", look.inkDim, size = 9.sp)
        }
    }
}

/** A music card: lacquer, the section's name in the display serif, its live face and a tiny caps count. */
@Composable
private fun MusicCardFace(state: AppState, tab: CrateTab, count: String, look: SettingsLook, cardW: Dp, dim: () -> Float) {
    val skin = LocalSkin.current
    val titleSize = with(LocalDensity.current) { (cardW * 0.15f).toSp() }
    Box(
        Modifier
            .fillMaxSize()
            .lacquerStock(look)
            .drawWithCache {
                onDrawWithContent {
                    drawContent()
                    val d = dim()
                    if (d > 0.01f) drawRect(Color.Black, alpha = 0.42f * d)
                }
            },
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(0.55f))
            Text(tab.label, color = look.goldBright, fontFamily = skin.display, fontSize = titleSize, maxLines = 1)
            Spacer(Modifier.height(4.dp))
            Ornament(look, Modifier.width(cardW * 0.46f).height(10.dp))
            Spacer(Modifier.weight(0.35f))
            Box(Modifier.size(cardW * 0.62f), contentAlignment = Alignment.Center) {
                CardLiveFace(state, tab, look, cardW)
            }
            Spacer(Modifier.weight(0.45f))
            Text(
                count.uppercase(),
                color = look.ink.copy(alpha = 0.66f),
                fontFamily = skin.body,
                fontSize = 8.5.sp,
                letterSpacing = 2.2.sp,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.weight(0.5f))
        }
    }
}

private fun lastPlayedAlbum(lib: Library?): Album? {
    val l = lib ?: return null
    val best = Store.allStats().entries.filter { it.value.lastPlayed > 0 }.maxByOrNull { it.value.lastPlayed }
    return best?.let { l.byId[it.key] }?.let { l.albumOf(it) } ?: l.recentlyAdded.firstOrNull()
}

/** What each card shows: real covers, a medallion, tiny frames, a record or an engraved icon. */
@Composable
private fun CardLiveFace(state: AppState, tab: CrateTab, look: SettingsLook, cardW: Dp) {
    val lib = state.library
    val storeVersion by Store.version.collectAsState()
    when (tab) {
        CrateTab.ALBUMS -> {
            val picks = remember(lib) { lib?.recentlyAdded?.take(4) ?: emptyList() }
            if (picks.isEmpty()) {
                EngravedRowIcon(RowIcon.ART, Modifier.size(cardW * 0.3f))
            } else {
                val side = cardW * 0.34f
                Box(Modifier.size(cardW * 0.62f)) {
                    picks.forEachIndexed { i, a ->
                        CachedSleeve(
                            a.id, a.tracks.firstOrNull(), a.title,
                            Modifier
                                .align(Alignment.Center)
                                .offset(x = cardW * (-0.12f + 0.08f * i), y = cardW * (-0.05f + 0.035f * i))
                                .size(side)
                                .graphicsLayer { rotationZ = -9f + 6f * i },
                            corner = 1.dp,
                        )
                    }
                }
            }
        }
        CrateTab.ARTISTS -> Medallion(look, Modifier.size(cardW * 0.5f))
        CrateTab.PLAYLISTS -> {
            val lists = remember(storeVersion) { Store.playlists().sortedByDescending { it.createdAt }.take(3) }
            if (lists.isEmpty() || lib == null) {
                EngravedRowIcon(RowIcon.PLAYLIST, Modifier.size(cardW * 0.3f))
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(cardW * 0.03f), verticalAlignment = Alignment.CenterVertically) {
                    lists.forEachIndexed { i, p ->
                        val side = if (i == 1) cardW * 0.2f else cardW * 0.16f
                        Box(Modifier.size(side).brassFrame(look, 2.dp)) {
                            PlaylistCover(p, lib, Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
        CrateTab.SONGS -> CardRecord(look, Modifier.size(cardW * 0.48f))
        CrateTab.RECENT -> {
            // 2.15.0: scanning every play stat ran on the main thread on each play; the first frame is computed once, refreshes run off-thread and keep the last cover meanwhile.
            val last = produceState(remember { lastPlayedAlbum(lib) }, lib, storeVersion) {
                value = withContext(Dispatchers.Default) { lastPlayedAlbum(lib) }
            }.value
            if (last == null) {
                EngravedRowIcon(RowIcon.CLOCK, Modifier.size(cardW * 0.3f))
            } else {
                Box(Modifier.size(cardW * 0.44f).brassFrame(look, 2.dp)) {
                    CachedSleeve(last.id, last.tracks.firstOrNull(), last.title, Modifier.fillMaxSize(), corner = 0.dp)
                }
            }
        }
        CrateTab.GENRES -> EngravedRowIcon(RowIcon.SHELF, Modifier.size(cardW * 0.32f))
        CrateTab.FOLDERS -> EngravedRowIcon(RowIcon.FOLDER, Modifier.size(cardW * 0.32f))
        CrateTab.SMART -> EngravedRowIcon(RowIcon.SMART, Modifier.size(cardW * 0.32f))
    }
}

/** An engraved bust in a medallion, in the room's metal: rings, a laurel and a classical profile. */
@Composable
private fun Medallion(look: SettingsLook, modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val s = size.minDimension
            val ox = (size.width - s) / 2f
            val oy = (size.height - s) / 2f
            val c = Offset(s / 2f, s / 2f)
            val head = Path().apply {
                moveTo(s * 0.56f, s * 0.22f)
                cubicTo(s * 0.42f, s * 0.20f, s * 0.35f, s * 0.29f, s * 0.36f, s * 0.38f)
                lineTo(s * 0.32f, s * 0.46f)
                lineTo(s * 0.36f, s * 0.48f)
                cubicTo(s * 0.35f, s * 0.52f, s * 0.37f, s * 0.54f, s * 0.36f, s * 0.56f)
                cubicTo(s * 0.37f, s * 0.60f, s * 0.41f, s * 0.62f, s * 0.45f, s * 0.62f)
                lineTo(s * 0.46f, s * 0.67f)
                cubicTo(s * 0.41f, s * 0.71f, s * 0.35f, s * 0.73f, s * 0.31f, s * 0.77f)
                lineTo(s * 0.70f, s * 0.77f)
                cubicTo(s * 0.68f, s * 0.71f, s * 0.64f, s * 0.67f, s * 0.62f, s * 0.63f)
                cubicTo(s * 0.69f, s * 0.55f, s * 0.71f, s * 0.42f, s * 0.67f, s * 0.31f)
                cubicTo(s * 0.65f, s * 0.25f, s * 0.61f, s * 0.22f, s * 0.56f, s * 0.22f)
                close()
            }
            val curls = Path().apply {
                moveTo(s * 0.50f, s * 0.26f)
                cubicTo(s * 0.56f, s * 0.28f, s * 0.60f, s * 0.33f, s * 0.60f, s * 0.38f)
                moveTo(s * 0.55f, s * 0.24f)
                cubicTo(s * 0.62f, s * 0.27f, s * 0.66f, s * 0.34f, s * 0.64f, s * 0.42f)
                moveTo(s * 0.45f, s * 0.70f)
                cubicTo(s * 0.50f, s * 0.72f, s * 0.58f, s * 0.72f, s * 0.64f, s * 0.70f)
            }
            // The laurel: small leaves along the lower half of the inner ring.
            val leaves = Path()
            val rr = s * 0.40f
            for (k in 0 until 9) {
                for (side in 0..1) {
                    val deg = if (side == 0) 100.0 + k * 9.5 else 80.0 - k * 9.5
                    val a = Math.toRadians(deg)
                    val bx = c.x + (kotlin.math.cos(a) * rr).toFloat()
                    val by = c.y + (kotlin.math.sin(a) * rr).toFloat()
                    val ta = Math.toRadians(if (side == 0) deg + 20.0 else deg - 20.0)
                    val tx = c.x + (kotlin.math.cos(ta) * (rr - s * 0.015f)).toFloat()
                    val ty = c.y + (kotlin.math.sin(ta) * (rr - s * 0.015f)).toFloat()
                    val dx = tx - bx
                    val dy = ty - by
                    val px = -dy * 0.35f
                    val py = dx * 0.35f
                    leaves.moveTo(bx, by)
                    leaves.cubicTo(bx + dx * 0.3f + px, by + dy * 0.3f + py, tx - dx * 0.3f + px, ty - dy * 0.3f + py, tx, ty)
                    leaves.cubicTo(tx - dx * 0.3f - px, ty - dy * 0.3f - py, bx + dx * 0.3f - px, by + dy * 0.3f - py, bx, by)
                    leaves.close()
                }
            }
            val metal = Brush.linearGradient(listOf(look.goldBright, look.gold, look.goldDeep, look.gold), Offset.Zero, Offset(s * 0.3f, s))
            val ring = Stroke(max(1f, s * 0.018f))
            val ringFine = Stroke(max(1f, s * 0.007f))
            val cut = Stroke(max(1f, s * 0.008f), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val dark = Color.Black.copy(alpha = 0.55f)
            val light = Color.White.copy(alpha = 0.24f)
            val depth = max(1f, s * 0.012f)
            val field = Brush.radialGradient(listOf(lerp(look.stock, Color.Black, 0.3f), lerp(look.stock, Color.Black, 0.7f)), c, s * 0.46f)
            onDrawBehind {
                translate(ox, oy) {
                    drawCircle(field, s * 0.46f, c)
                    drawCircle(dark, s * 0.47f, c + Offset(0f, depth), style = ring)
                    drawCircle(metal, s * 0.47f, c, style = ring)
                    drawCircle(look.gold.copy(alpha = 0.7f), s * 0.43f, c, style = ringFine)
                    drawPath(leaves, metal)
                    translate(0f, depth) { drawPath(head, dark) }
                    translate(0f, -depth * 0.7f) { drawPath(head, light) }
                    drawPath(head, metal)
                    drawPath(curls, look.goldDeep.copy(alpha = 0.9f), style = cut)
                }
            }
        },
    )
}

/** A record seen from above, drawn in code (the Songs card). */
@Composable
private fun CardRecord(look: SettingsLook, modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val r = size.minDimension / 2f
            val cache = RecordCache(Offset(size.width / 2f, size.height / 2f), r * 0.98f, look.gold, look.glow)
            onDrawBehind {
                drawRecord(cache, 0f, null, null, null, look.goldDeep, 1f, -35f, 0f, 0f)
            }
        },
    )
}

/** The centre card grown into its section page: the same grow as the settings, in lacquer. */
@Composable
private fun MusicPageLayer(
    state: AppState,
    look: SettingsLook,
    grow: Animatable<Float, AnimationVector1D>,
    cardRect: Rect,
    pageRect: Rect,
    pageW: Dp,
    columns: Int,
) {
    val ui = state.ui
    val view = LocalView.current
    val reduce = rememberReduceMotion()
    var shown by remember { mutableStateOf(false) }
    val page = ui.browsePage
    LaunchedEffect(page) {
        if (page) {
            shown = true
            if (reduce) grow.snapTo(1f) else grow.animateTo(1f, tween(450, easing = LinearOutSlowInEasing))
        } else {
            if (reduce) grow.snapTo(0f) else grow.animateTo(0f, tween(380, easing = FastOutSlowInEasing))
            shown = false
        }
    }
    if (!shown) return
    val sections = BROWSE_SECTIONS

    fun go(dir: Int) {
        val next = sections.indexOf(ui.crateTab) + dir
        if (next in sections.indices) {
            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
            ui.crateStack = emptyList()
            ui.crateTab = sections[next]
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { } }
            .drawWithCache {
                val s1 = Stroke(0.8.dp.toPx())
                val inset = 6.dp.toPx()
                val rad = CornerRadius(10.dp.toPx())
                val hair = CornerRadius(3.dp.toPx())
                val mid = lerp(look.stock, Color.Black, 0.38f)
                val deep = lerp(look.stock, Color.Black, 0.62f)
                val bg = Brush.verticalGradient(listOf(mid, deep, lerp(deep, Color.Black, 0.35f)), pageRect.top, pageRect.bottom)
                val shadow = Color.Black.copy(alpha = 0.14f)
                val rule = look.gold.copy(alpha = 0.82f)
                onDrawWithContent {
                    val g = grow.value
                    val l = mixF(cardRect.left, pageRect.left, g)
                    val t = mixF(cardRect.top, pageRect.top, g)
                    val r = mixF(cardRect.right, pageRect.right, g)
                    val b = mixF(cardRect.bottom, pageRect.bottom, g)
                    val w = r - l
                    val h = b - t
                    for (k in 1..3) {
                        drawRoundRect(shadow, Offset(l - k * 2f, t + k * 3f), Size(w + k * 4f, h + k * 2f), rad)
                    }
                    drawRoundRect(bg, Offset(l, t), Size(w, h), rad)
                    drawRoundRect(rule, Offset(l + inset, t + inset), Size(w - 2 * inset, h - 2 * inset), hair, style = s1)
                    clipRect(l, t, r, b) {
                        this@onDrawWithContent.drawContent()
                    }
                }
            },
    ) {
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .width(pageW)
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(top = 16.dp, bottom = 14.dp)
                .graphicsLayer {
                    val g = grow.value
                    alpha = ((g - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    val sc = 0.94f + 0.06f * g
                    scaleX = sc
                    scaleY = sc
                },
        ) {
            AnimatedContent(
                targetState = ui.crateTab,
                transitionSpec = {
                    val dir = if (sections.indexOf(targetState) > sections.indexOf(initialState)) 1 else -1
                    (slideInHorizontally(tween(320)) { full -> dir * full / 3 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(260)) { full -> -dir * full / 3 } + fadeOut(tween(200)))
                },
                label = "browsePage",
                modifier = Modifier.fillMaxSize(),
            ) { tab ->
                Column(Modifier.fillMaxSize()) {
                    BrowsePageHeader(state, tab, look, onSwipe = { go(it) })
                    val lib = state.library
                    // 2.16.0: no endless "Gathering your records…" when there is no access to read them.
                    val access = rememberMusicAccess(state)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (lib == null || lib.isEmpty) {
                            BrowseEmpty(lib == null && access, look)
                        } else {
                            SectionBody(state, lib, tab, detailDest(ui.crateStack), look, columns, Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}

/** The page's header: back and close, the magnifier, the title over a gold hairline and the engraved tab row. */
@Composable
private fun BrowsePageHeader(state: AppState, tab: CrateTab, look: SettingsLook, onSwipe: (Int) -> Unit) {
    val ui = state.ui
    val skin = LocalSkin.current
    val view = LocalView.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .pointerInput(tab) {
                var acc = 0f
                detectHorizontalDragGestures(
                    onDragStart = { acc = 0f },
                    onDragEnd = {
                        val th = 56.dp.toPx()
                        if (acc < -th) onSwipe(1) else if (acc > th) onSwipe(-1)
                    },
                ) { change, dx ->
                    change.consume()
                    acc += dx
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { if (!ui.back()) ui.crateOpen = false }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .size(40.dp)
                    .tap {
                        view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                        ui.searchOpen = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                EngravedRowIcon(RowIcon.RESCAN, Modifier.size(20.dp))
            }
            GlyphIcon(Glyph.QUEUE, look.goldBright, 17.dp) { ui.queueOpen = true }
            GlyphIcon(Glyph.CLOSE, look.inkDim, 15.dp) { ui.crateOpen = false }
        }
        Text(tab.label, color = look.goldBright, fontFamily = skin.display, fontSize = 38.sp, maxLines = 1)
        Hairline(look.gold.copy(alpha = 0.8f), Modifier.padding(horizontal = 30.dp, vertical = 4.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            for (t in BROWSE_SECTIONS) {
                val on = t == tab
                Box(
                    Modifier
                        .tap {
                            if (t != ui.crateTab) {
                                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                                ui.crateStack = emptyList()
                                ui.crateTab = t
                            } else if (ui.crateStack.isNotEmpty()) {
                                ui.crateStack = emptyList()
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    SmallCaps(t.label, if (on) look.goldBright else look.inkDim, size = 9.sp, spacing = 2.4.sp)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

// ---------------------------------------------------------------- The sleeve pull

/** Shows the sleeve pull while the top of the browse stack is an album; it slides back when that is popped. */
@Composable
private fun SleevePullLayer(state: AppState, look: SettingsLook) {
    val ui = state.ui
    val reduce = rememberReduceMotion()
    val top = ui.crateStack.lastOrNull()
    val wantId: Long? = (top as? CrateDest.AlbumAt)?.id
    val pull = remember { Animatable(0f) }
    var shownId by remember { mutableStateOf<Long?>(null) }
    var from by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(wantId) {
        if (wantId != null) {
            if (shownId != wantId) {
                if (shownId != null) pull.snapTo(0f)
                from = ui.pullFrom
                shownId = wantId
            }
            if (reduce) pull.snapTo(1f) else pull.animateTo(1f, tween(620, easing = FastOutSlowInEasing))
        } else if (shownId != null) {
            if (reduce) pull.snapTo(0f) else pull.animateTo(0f, tween(420, easing = FastOutSlowInEasing))
            shownId = null
        }
    }
    val id = shownId ?: return
    val album = state.library?.albumById?.get(id) ?: return
    SleevePull(state, album, look, pull, from)
}

private fun popAlbum(ui: UiState) {
    if (ui.crateStack.lastOrNull() is CrateDest.AlbumAt) ui.crateStack = ui.crateStack.dropLast(1)
}

@Composable
private fun SleevePull(state: AppState, album: Album, look: SettingsLook, pull: Animatable<Float, AnimationVector1D>, from: Rect) {
    val ui = state.ui
    val view = LocalView.current
    val context = LocalContext.current
    val reduce = rememberReduceMotion()
    val ink = rememberLinerInk()
    val art = rememberAlbumArt(album.id, album.tracks.firstOrNull())
    val artState = rememberUpdatedState(art)
    val vinyl by produceState<ImageBitmap?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { SkinStore.vinyl(context, 1024) }.getOrNull() }
    }
    val vinylState = rememberUpdatedState(vinyl)
    // The record turns (with the deck's own platter) only while this album is the one playing.
    val spin by remember(album.id, reduce) {
        derivedStateOf { !reduce && state.now.isPlaying && state.current?.albumId == album.id }
    }
    val ctx = remember(album.id) { albumContext(album) }
    val hiRes = remember(album.id) { album.tracks.firstOrNull { it.isHiRes() } ?: album.tracks.firstOrNull() }
    val plaques = remember(album.id) {
        listOf(
            LinerAction("Queue") { state.enqueue(album.tracks) },
            LinerAction("More") {
                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                ui.menu = MenuTarget(null, album)
            },
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val wide = maxWidth >= 600.dp && maxWidth.value > maxHeight.value * 0.75f
        val insetTop = WindowInsets.statusBars.getTop(dens).toFloat()
        val insetBottom = WindowInsets.navigationBars.getBottom(dens).toFloat()
        val gap = with(dens) { 14.dp.toPx() }
        val bar = with(dens) { 52.dp.toPx() }
        val sleeve: Float
        val sx: Float
        val sy: Float
        val listL: Float
        val listT: Float
        val listR: Float
        val listB: Float
        if (wide) {
            // Unfolded: the sleeve at the left, the liner notes beside it.
            sleeve = min(wPx * 0.38f, (hPx - insetTop - insetBottom - bar) * 0.66f).coerceAtLeast(1f)
            sx = wPx * 0.26f - sleeve / 2f
            sy = insetTop + bar + (hPx - insetTop - insetBottom - bar - sleeve) * 0.5f + sleeve * 0.12f
            listL = wPx * 0.5f
            listT = insetTop + gap
            listR = wPx - gap
            listB = hPx
        } else {
            // Phone and cover screen: the sleeve at the top, the liner notes below it.
            sleeve = min(wPx * 0.64f, (hPx - insetTop) * 0.3f).coerceAtLeast(1f)
            sx = (wPx - sleeve) / 2f
            sy = insetTop + bar + sleeve * 0.3f
            listL = 0f
            listT = sy + sleeve + gap
            listR = wPx
            listB = hPx
        }
        val sleeveDp = with(dens) { sleeve.toDp() }
        val recR = sleeve * 0.46f
        val recDp = with(dens) { (recR * 2f).toDp() }
        val listW = with(dens) { (listR - listL).coerceAtLeast(1f).toDp() }
        val listH = with(dens) { (listB - listT).coerceAtLeast(1f).toDp() }
        val known = from.width > 1f && from.height > 1f

        // The room dims around the pulled sleeve; a tap there puts it back.
        Spacer(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { popAlbum(ui) } }
                .drawBehind { drawRect(Color.Black, alpha = 0.74f * pull.value) },
        )
        // The record, behind the sleeve: it slides out of the sleeve's top once the sleeve has arrived.
        Spacer(
            Modifier
                .size(recDp)
                .graphicsLayer {
                    val e = pull.value
                    val es = FastOutSlowInEasing.transform((e / 0.7f).coerceIn(0f, 1f))
                    val er = FastOutSlowInEasing.transform(((e - 0.5f) / 0.5f).coerceIn(0f, 1f))
                    val fs = if (known) from.width else sleeve * 0.5f
                    val fx = if (known) from.left else (wPx - fs) / 2f
                    val fy = if (known) from.top else hPx
                    val cur = mixF(fs, sleeve, es)
                    val k = cur / sleeve
                    val cx = mixF(fx, sx, es) + sleeve * 0.5f * k
                    val cy = mixF(fy, sy, es) + (sleeve * 0.5f - sleeve * 0.32f * er) * k
                    translationX = cx - recR
                    translationY = cy - recR
                    scaleX = k
                    scaleY = k
                    alpha = if (er > 0.001f) 1f else 0f
                }
                .drawWithCache {
                    val r = size.minDimension / 2f
                    val cache = RecordCache(Offset(size.width / 2f, size.height / 2f), r, look.gold, look.glow)
                    onDrawBehind {
                        val rot = if (spin) state.motion.rotation else 0f
                        drawRecord(cache, rot, vinylState.value, artState.value, null, look.goldDeep, 1f, -32f, 0f, 0f)
                    }
                },
        )
        // The sleeve: it slides forward from where it was tapped and grows.
        Box(
            Modifier
                .size(sleeveDp)
                .graphicsLayer {
                    val e = pull.value
                    val es = FastOutSlowInEasing.transform((e / 0.7f).coerceIn(0f, 1f))
                    val fs = if (known) from.width else sleeve * 0.5f
                    val fx = if (known) from.left else (wPx - fs) / 2f
                    val fy = if (known) from.top else hPx
                    val cur = mixF(fs, sleeve, es)
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = mixF(fx, sx, es)
                    translationY = mixF(fy, sy, es)
                    scaleX = cur / sleeve
                    scaleY = cur / sleeve
                    rotationZ = (1f - es) * -3f
                    alpha = if (known) 1f else es.coerceIn(0f, 1f)
                    shadowElevation = 18.dp.toPx() * es
                }
                .tapAndHold(onTap = { }, onLongPress = {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    ui.menu = MenuTarget(null, album)
                }),
        ) {
            // v0.9 A: the pulled sleeve's art is decoded at its own (large) size.
            CachedSleeve(album.id, album.tracks.firstOrNull(), album.title, Modifier.fillMaxSize(), corner = 1.dp, px = sleeve.roundToInt())
            if (hiRes != null) {
                Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)) { HiResBadge(hiRes) }
            }
        }
        // v1.0.11: the "Now playing" tag points the liner notes at the playing song (+1: the header item).
        val listState = rememberLazyListState()
        FocusTrackEffect(state, albumPlace(album.id), listState, album.tracks, 1)
        // The cream liner notes: below the sleeve on a phone, beside it unfolded; they scroll for long albums.
        LazyColumn(
            state = listState,
            modifier = Modifier
                .offset { IntOffset(listL.roundToInt(), listT.roundToInt()) }
                .size(listW, listH)
                .graphicsLayer {
                    val e = pull.value
                    val er = ((e - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    alpha = er
                    translationY = (1f - er) * hPx * 0.25f
                },
        ) {
            linerNotes(
                key = "pull:${album.id}",
                title = album.title,
                caption = songsAndTime(album.tracks.size, album.tracks.sumOf { it.durationMs }),
                byline = album.artist + if (album.year > 0) " · ${album.year}" else "",
                note = album.tracks.firstOrNull()?.formatTag(),
                tracks = album.tracks,
                context = ctx,
                state = state,
                ink = ink,
                reorder = null,
                plaques = plaques,
            ) { list, i ->
                if (list.isNotEmpty()) {
                    view.haptic(HapticFeedbackConstants.CONFIRM)
                    SoundFx.play(SoundFx.Kind.SLIDE)
                    state.play(list, i, ctx)
                }
            }
            item(key = "pull:end") { Spacer(Modifier.height(64.dp)) }
        }
        Row(
            Modifier
                .fillMaxWidth(0.5f) // v2.2.0 final: a long (multi-artist) name ellipsizes before the Now playing tag instead of running under it
                .statusBarsPadding()
                .padding(start = 4.dp, top = 4.dp)
                .graphicsLayer { alpha = pull.value },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { popAlbum(ui) }
            SmallCaps(album.artist, look.inkDim, Modifier.padding(start = 2.dp), size = 9.sp)
        }
        // v1.0.11: the "Now playing" tag, top right of the pulled sleeve.
        NowPlayingTag(
            state,
            look,
            Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(end = 12.dp, top = 12.dp)
                .graphicsLayer { alpha = pull.value },
            onTap = { openPlayingAlbum(state) },
        )
    }
}
