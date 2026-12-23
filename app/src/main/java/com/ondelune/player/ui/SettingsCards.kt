package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.store.Store
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v0.7 "Concierge Cards": settings as five letterpress cards on a 3D carousel, full screen over the
 * dimmed and blurred room. Tapping the centre card grows it into its section page. Every row that
 * lived on the rear panel and in the output panel is re-housed in the sections (see RearPanel.kt).
 */

/** The settings sections, in carousel order. v2.8.0 C2: seven, with Touch & Feel and Listening. */
enum class SettingsSection(val title: String) {
    SOUND("Sound"),
    ROOM("Room"),
    TOUCH("Touch & Feel"),
    LIBRARY("Library"),
    LISTENING("Listening"),
    LYRICS("Lyrics"),
    CARE("Care"),
}

/** How far the side cards turn about their vertical axis; if they face outward on a device, flip the sign. */
internal const val CARD_YAW = 32f // v0.8: shared with the Music cards (Browse.kt); this sign works on the device
private const val CARD_RATIO = 1.6f

internal const val MAT_VELVET = 0
internal const val MAT_WOOD = 1
internal const val MAT_MARBLE = 2

/** The skin's material for the settings and the wall backdrop. */
internal fun materialFor(id: String): Int = when (id) {
    "salon", "shanghai", "noir", "modern" -> MAT_MARBLE
    "study", "gramophone", "kissa" -> MAT_WOOD
    else -> MAT_VELVET
}

/** The card stock, the gold and the inks, from the panel palette (readable on every skin, Modern included). */
@Immutable
internal class SettingsLook(
    val stock: Color,
    val stockHi: Color,
    val stockLo: Color,
    val gold: Color,
    val goldBright: Color,
    val goldDeep: Color,
    val ink: Color,
    val inkDim: Color,
    val glow: Color,
    val material: Int,
)

@Composable
internal fun rememberSettingsLook(): SettingsLook {
    val skin = LocalSkin.current
    return remember(skin) {
        val p = skin.spec.palette
        val bg = p.background
        // Navy card stock on Midnight; a light room (Modern) gets a dark stock tinted by its shadow colour.
        val stock = if (bg.luminance() > 0.25f) lerp(Color(0xFF1F2125), p.shadow, 0.3f) else lerp(bg, Color.White, 0.06f)
        SettingsLook(
            stock = stock,
            stockHi = lerp(stock, Color.White, 0.05f),
            stockLo = lerp(stock, Color.Black, 0.28f),
            gold = skin.accent,
            goldBright = skin.accentBright,
            goldDeep = lerp(skin.accent, Color.Black, 0.5f),
            ink = skin.text,
            inkDim = skin.text.copy(alpha = 0.6f),
            glow = p.glow,
            material = materialFor(skin.spec.id),
        )
    }
}

private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

// ---------------------------------------------------------------- The room behind

/** Dims nothing itself: softly blurs and recedes the room while the settings are open (API 31+ blur; minSdk is 34). */
fun Modifier.settingsBackdrop(state: AppState): Modifier = composed {
    // v0.8: the browse screen (state.ui.crateOpen) blurs and recedes the room as the settings do.
    val open = state.ui.rearOpen || state.ui.crateOpen
    val reduce = rememberReduceMotion()
    val veil = remember { Animatable(0f) }
    LaunchedEffect(open) {
        val target = if (open) 1f else 0f
        if (reduce) veil.snapTo(target) else veil.animateTo(target, tween(if (open) 420 else 340, easing = FastOutSlowInEasing))
    }
    this.graphicsLayer {
        val v = veil.value
        if (v > 0.01f) {
            val r = 16.dp.toPx() * v
            renderEffect = BlurEffect(r, r, TileMode.Decal)
            val sc = 1f - 0.035f * v
            scaleX = sc
            scaleY = sc
        } else {
            renderEffect = null
            scaleX = 1f
            scaleY = 1f
        }
    }
}

// ---------------------------------------------------------------- The screen

/** v2.9.0 C8: the style Settings actually uses: the Console only in a room that has one (otherwise the Cards). */
internal fun effectiveSettingsStyle(spec: com.ondelune.player.skin.SkinSpec): String {
    val s = Prefs.settingsStyle
    return if (s == "console" && spec.console == null) "cards" else s
}

/** The settings screen: shown while [UiState.rearOpen]; [UiState.settingsPage] picks a section (null = the carousel). */
@Composable
fun SettingsScreen(state: AppState, prefsVersion: Int) {
    val ui = state.ui
    val reduce = rememberReduceMotion()
    val appear = remember { Animatable(0f) }
    LaunchedEffect(ui.rearOpen) {
        if (ui.rearOpen) ui.settingsPage = null
        val target = if (ui.rearOpen) 1f else 0f
        if (reduce) appear.snapTo(target) else appear.animateTo(target, tween(if (ui.rearOpen) 380 else 300, easing = FastOutSlowInEasing))
        // Closed from a page (Look, a lamp step, Replay intro…): the next visit starts at the cards.
        if (!ui.rearOpen) ui.settingsPage = null
    }
    val visible by remember { derivedStateOf { ui.rearOpen || appear.value > 0.001f } }
    if (!visible) return
    val look = rememberSettingsLook()
    val summaries = rememberSummaries(state, prefsVersion)
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = appear.value }
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        val wide = maxWidth >= 600.dp
        var cardW: Dp = if (wide) maxWidth * 0.27f else maxWidth * 0.62f
        var cardH: Dp = cardW * CARD_RATIO
        val limit: Dp = maxHeight * 0.62f
        if (cardH > limit) {
            cardH = limit
            cardW = cardH / CARD_RATIO
        }
        val spacing: Dp = if (wide) cardW * 1.06f else cardW * 0.8f
        val shift: Dp = -(maxHeight * 0.02f)
        val margin: Dp = if (wide) 18.dp else 10.dp
        val pageW: Dp = minOf(maxWidth - margin * 2, 720.dp)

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

        MaterialBackdrop(look, Modifier.fillMaxSize())

        // v2.9.0 C7: the List style shows every section on one scrolling page instead of the cards.
        val spec = LocalSkin.current.spec
        val style = remember(prefsVersion, spec.id) { effectiveSettingsStyle(spec) }
        val console = spec.console
        if (style == "console" && console != null) {
            ConsoleSettings(state, prefsVersion, console) // v2.9.0 C11: the Signature console
        } else if (style == "list") {
            SettingsListPage(state, prefsVersion, look, pageW)
        } else {
        val grow = remember { Animatable(0f) }
        SettingsCarousel(
            state = state,
            look = look,
            summaries = summaries,
            cardW = cardW,
            cardH = cardH,
            spacing = spacing,
            shift = shift,
            fade = { (1f - grow.value / 0.4f).coerceIn(0f, 1f) },
        )
        SettingsPageLayer(state, prefsVersion, look, grow, cardRect, pageRect, pageW)
        }
    }
}

/** One line of tiny small caps per card: the current state of its section. */
@Composable
private fun rememberSummaries(state: AppState, prefsVersion: Int): List<String> {
    val path by AudioBus.path.collectAsState()
    val samsung by AudioBus.samsungEffects.collectAsState()
    val engine by AudioBus.engine.collectAsState()
    val storeVersion by Store.version.collectAsState()
    val skin = LocalSkin.current
    val lib = state.library
    return remember(path, samsung, engine, storeVersion, prefsVersion, lib, skin.spec.id) {
        val sound = if (path == OutputPath.DIRECT) {
            "Pure Direct · ${(DirectEngine.ceiling * 100f).roundToInt()}% ceiling"
        } else {
            (if (samsung) "Android + Samsung · " else "Android · ") + (if (engine == AndroidEngine.CLASSIC) "Classic" else "Studio")
        }
        val view = Prefs.PORTRAIT_LABELS.getOrElse(Prefs.PORTRAIT_VIEWS.indexOf(effectivePortraitView(skin.spec, Prefs.portraitHero))) { "Close-up" } // v2.2.0
        val shownLower = skin.spec.lowerStyleFor(Prefs.lowerStyle) // v1.0.9: a Signature room's own style names
        val shelf = lowerChoices(skin.spec).firstOrNull { it.first == shownLower }?.second ?: "Gallery Rail"
        val room = "${skin.spec.name} · $view · $shelf"
        val songs = lib?.tracks?.size ?: 0
        val lists = Store.playlists().size
        val library = "${"%,d".format(songs)} song${if (songs == 1) "" else "s"} · $lists playlist${if (lists == 1) "" else "s"}"
        val lyrics = (if (Prefs.lyricsOnline) "Online on Wi-Fi" else "Offline") + " · Embedded first"
        // v2.8.0 C2: one summary per section, in SettingsSection order.
        val level = listOf(0.1f to "Hush", 0.25f to "Soft", 0.4f to "Clear", 0.6f to "Present")
            .minByOrNull { abs(it.first - Prefs.soundVolume) }?.second ?: "Soft"
        val touch = (if (Prefs.haptics) "Haptics on" else "Haptics off") + " · " + (if (Prefs.sounds) "Sounds $level" else "Sounds off")
        val listening = "The Year · Hall of Records · The Case"
        listOf(sound, room, touch, library, listening, lyrics, "Backup · About")
    }
}

// ---------------------------------------------------------------- The carousel

@Composable
private fun SettingsCarousel(
    state: AppState,
    look: SettingsLook,
    summaries: List<String>,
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
    val n = SettingsSection.entries.size
    val pos = remember { Animatable(ui.settingsCard.coerceIn(0, n - 1).toFloat()) }
    val tilt = remember { Animatable(0f) }
    val dragPos = remember { floatArrayOf(0f) }
    val spacingPx = with(density) { spacing.toPx() }.coerceAtLeast(1f)
    val cardShape = remember { RoundedCornerShape(8.dp) }

    // A page swiped to its neighbour recentres the carousel there.
    LaunchedEffect(ui.settingsCard) {
        if (!pos.isRunning && pos.value.roundToInt() != ui.settingsCard) pos.snapTo(ui.settingsCard.toFloat())
    }
    // A haptic tick for every card that passes the centre.
    LaunchedEffect(Unit) {
        var last = pos.value.roundToInt()
        snapshotFlow { pos.value.roundToInt() }.collect { k ->
            if (k != last) {
                last = k
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                ui.settingsCard = k.coerceIn(0, n - 1)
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
            ui.settingsPage = SettingsSection.entries[i]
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
                        // Paper-card physics: a slight 1–2° lean while dragging.
                        val lean = if (reduce) 0f else (-dx * 0.25f).coerceIn(-2f, 2f)
                        scope.launch {
                            pos.snapTo(p)
                            tilt.snapTo(tilt.value * 0.7f + lean * 0.3f)
                        }
                    },
                )
            },
    ) {
        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            SmallCaps("Ondelune · Settings", look.gold, size = 10.sp, spacing = 3.4.sp)
        }
        Box(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 6.dp, top = 2.dp)) {
            GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { ui.rearOpen = false }
        }
        for (i in 0 until n) {
            val section = SettingsSection.entries[i]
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
                CardFace(section, summaries.getOrElse(i) { "" }, look, cardW) { min(abs(i - pos.value), 1f) }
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

/** A letterpress card: navy (skin) stock, a fine inset gold border, the engraved icon, the name and its state. */
@Composable
private fun CardFace(section: SettingsSection, summary: String, look: SettingsLook, cardW: Dp, dim: () -> Float) {
    val skin = LocalSkin.current
    val titleSize = with(LocalDensity.current) { (cardW * 0.155f).toSp() }
    Box(
        Modifier
            .fillMaxSize()
            .cardStock(look)
            .drawWithCache {
                onDrawWithContent {
                    drawContent()
                    val d = dim()
                    if (d > 0.01f) drawRect(Color.Black, alpha = 0.4f * d)
                }
            },
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(0.9f))
            CardIcon(section, look, Modifier.size(cardW * 0.4f))
            Spacer(Modifier.weight(0.45f))
            // v2.8.0 C2: longer titles ("Touch & Feel") shrink to fit the card on one line instead of wrapping away.
            val fit = if (section.title.length > 9) 9f / section.title.length else 1f
            Text(section.title, color = look.ink, fontFamily = skin.display, fontSize = titleSize * fit, maxLines = 1, softWrap = false)
            Spacer(Modifier.height(6.dp))
            Ornament(look, Modifier.width(cardW * 0.5f).height(10.dp))
            Spacer(Modifier.height(10.dp))
            Text(
                summary.uppercase(),
                color = look.ink.copy(alpha = 0.62f),
                fontFamily = skin.body,
                fontSize = 8.5.sp,
                letterSpacing = 1.4.sp,
                lineHeight = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.weight(1.1f))
        }
    }
}

/** The card stock with a double inset gold rule. */
internal fun Modifier.cardStock(look: SettingsLook): Modifier = this.drawWithCache {
    val w = size.width
    val h = size.height
    val bg = Brush.verticalGradient(listOf(look.stockHi, look.stock, look.stockLo))
    val sheen = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.05f), Color.Transparent, Color.Black.copy(alpha = 0.14f)), Offset.Zero, Offset(w, h))
    val i1 = 7.dp.toPx()
    val i2 = 10.dp.toPx()
    val s1 = Stroke(1.dp.toPx())
    val s2 = Stroke(0.6.dp.toPx())
    val c1 = CornerRadius(2.dp.toPx())
    val dot = 1.4.dp.toPx()
    onDrawBehind {
        drawRect(bg)
        drawRect(sheen)
        drawRoundRect(look.gold.copy(alpha = 0.85f), Offset(i1, i1), Size(w - 2 * i1, h - 2 * i1), c1, style = s1)
        drawRect(look.gold.copy(alpha = 0.5f), Offset(i2, i2), Size(w - 2 * i2, h - 2 * i2), style = s2)
        drawCircle(look.gold, dot, Offset(i2 + 4 * dot, i2 + 4 * dot))
        drawCircle(look.gold, dot, Offset(w - i2 - 4 * dot, i2 + 4 * dot))
        drawCircle(look.gold, dot, Offset(i2 + 4 * dot, h - i2 - 4 * dot))
        drawCircle(look.gold, dot, Offset(w - i2 - 4 * dot, h - i2 - 4 * dot))
    }
}

/** The tiny ornament under a title: two gold hairlines, a diamond and two dots. */
@Composable
internal fun Ornament(look: SettingsLook, modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val cy = size.height / 2f
            val cx = size.width / 2f
            val r = size.height * 0.34f
            val diamond = Path().apply {
                moveTo(cx, cy - r)
                lineTo(cx + r * 0.75f, cy)
                lineTo(cx, cy + r)
                lineTo(cx - r * 0.75f, cy)
                close()
            }
            val gapL = cx - r * 1.7f
            val gapR = cx + r * 1.7f
            val left = Brush.horizontalGradient(listOf(Color.Transparent, look.gold), 0f, gapL.coerceAtLeast(1f))
            val right = Brush.horizontalGradient(listOf(look.gold, Color.Transparent), gapR, size.width)
            onDrawBehind {
                drawLine(left, Offset(0f, cy), Offset(gapL, cy), 1f)
                drawLine(right, Offset(gapR, cy), Offset(size.width, cy), 1f)
                drawPath(diamond, look.goldBright)
                drawCircle(look.gold, r * 0.26f, Offset(cx - r * 1.2f, cy))
                drawCircle(look.gold, r * 0.26f, Offset(cx + r * 1.2f, cy))
            }
        },
    )
}

// ---------------------------------------------------------------- Engraved icons

/** An engraved drawing: filled metal, stroked metal lines and darker cut lines, all in a square of side s. */
private class Engraving(val fill: Path?, val lines: Path?, val lineW: Float, val cuts: Path?, val cutW: Float)

private fun cardEngraving(section: SettingsSection, s: Float): Engraving = when (section) {
    SettingsSection.SOUND -> {
        // An engraved waveform: rounded bars under a symmetric envelope.
        val env = floatArrayOf(0.16f, 0.28f, 0.42f, 0.33f, 0.58f, 0.78f, 0.52f, 1f, 0.62f, 0.84f, 0.48f, 0.6f, 0.36f, 0.26f, 0.14f)
        val span = s * 0.88f
        val step = span / env.size
        val bw = step * 0.46f
        val x0 = (s - span) / 2f + step / 2f
        val fill = Path()
        for (k in env.indices) {
            val hh = s * 0.8f * env[k]
            val cx = x0 + k * step
            fill.addRoundRect(RoundRect(cx - bw / 2f, s / 2f - hh / 2f, cx + bw / 2f, s / 2f + hh / 2f, CornerRadius(bw / 2f)))
        }
        val cuts = Path().apply {
            moveTo(s * 0.02f, s / 2f)
            lineTo(s * 0.98f, s / 2f)
        }
        Engraving(fill, null, 0f, cuts, max(1f, s * 0.006f))
    }
    SettingsSection.ROOM -> {
        // A table lamp: pleated shade, finial, urn and base.
        val fill = Path().apply {
            moveTo(s * 0.36f, s * 0.10f)
            lineTo(s * 0.64f, s * 0.10f)
            lineTo(s * 0.82f, s * 0.44f)
            cubicTo(s * 0.62f, s * 0.47f, s * 0.38f, s * 0.47f, s * 0.18f, s * 0.44f)
            close()
            addOval(Rect(Offset(s * 0.5f, s * 0.065f), s * 0.028f))
            addRect(Rect(s * 0.475f, s * 0.49f, s * 0.525f, s * 0.62f))
            addOval(Rect(s * 0.40f, s * 0.58f, s * 0.60f, s * 0.76f))
            addRect(Rect(s * 0.465f, s * 0.75f, s * 0.535f, s * 0.84f))
            addRoundRect(RoundRect(s * 0.30f, s * 0.835f, s * 0.70f, s * 0.9f, CornerRadius(s * 0.02f)))
        }
        val cuts = Path().apply {
            for (k in 1..5) {
                val f = k / 6f
                moveTo(s * (0.36f + 0.28f * f), s * 0.11f)
                lineTo(s * (0.18f + 0.64f * f), s * 0.44f)
            }
            moveTo(s * 0.43f, s * 0.67f)
            lineTo(s * 0.57f, s * 0.67f)
        }
        Engraving(fill, null, 0f, cuts, max(1f, s * 0.008f))
    }
    SettingsSection.LIBRARY -> {
        // A record: the disc with its spindle hole, grooves and label ring cut in.
        val c = Offset(s / 2f, s / 2f)
        val fill = Path().apply {
            addOval(Rect(c, s * 0.44f))
            addOval(Rect(c, s * 0.024f))
            fillType = PathFillType.EvenOdd
        }
        val cuts = Path().apply {
            for (r in floatArrayOf(0.40f, 0.355f, 0.31f, 0.265f, 0.22f)) addOval(Rect(c, s * r))
            addOval(Rect(c, s * 0.15f))
        }
        Engraving(fill, null, 0f, cuts, max(1f, s * 0.007f))
    }
    SettingsSection.TOUCH -> {
        // v2.8.0 C2: a knob seen from above: its rim, a pointer, a knurled ring and the scale's ticks.
        val c = Offset(s / 2f, s / 2f)
        val lines = Path().apply {
            addOval(Rect(c, s * 0.27f))
            for (k in 0..6) {
                val a = (135.0 + k * 45.0) * kotlin.math.PI / 180.0
                val cx = kotlin.math.cos(a).toFloat()
                val sy = kotlin.math.sin(a).toFloat()
                moveTo(c.x + cx * s * 0.36f, c.y + sy * s * 0.36f)
                lineTo(c.x + cx * s * 0.44f, c.y + sy * s * 0.44f)
            }
        }
        val fill = Path().apply {
            addRoundRect(RoundRect(s * 0.485f, s * 0.27f, s * 0.515f, s * 0.45f, CornerRadius(s * 0.015f)))
        }
        val cuts = Path().apply { addOval(Rect(c, s * 0.21f)) }
        Engraving(fill, lines, max(1f, s * 0.04f), cuts, max(1f, s * 0.008f))
    }
    SettingsSection.LISTENING -> {
        // v2.8.0 C2: headphones: the band, its two stems and the ear cups.
        val lines = Path().apply {
            addArc(Rect(s * 0.2f, s * 0.2f, s * 0.8f, s * 0.8f), 180f, 180f)
            moveTo(s * 0.2f, s * 0.5f)
            lineTo(s * 0.2f, s * 0.6f)
            moveTo(s * 0.8f, s * 0.5f)
            lineTo(s * 0.8f, s * 0.6f)
        }
        val fill = Path().apply {
            addRoundRect(RoundRect(s * 0.13f, s * 0.56f, s * 0.29f, s * 0.84f, CornerRadius(s * 0.06f)))
            addRoundRect(RoundRect(s * 0.71f, s * 0.56f, s * 0.87f, s * 0.84f, CornerRadius(s * 0.06f)))
        }
        Engraving(fill, lines, max(1f, s * 0.045f), null, 0f)
    }
    SettingsSection.LYRICS -> {
        // A quill: the vane, its shaft and a flourish of ink.
        val fill = Path().apply {
            moveTo(s * 0.88f, s * 0.08f)
            cubicTo(s * 0.60f, s * 0.12f, s * 0.36f, s * 0.36f, s * 0.29f, s * 0.70f)
            lineTo(s * 0.36f, s * 0.66f)
            cubicTo(s * 0.56f, s * 0.56f, s * 0.80f, s * 0.38f, s * 0.88f, s * 0.08f)
            close()
        }
        val lines = Path().apply {
            moveTo(s * 0.86f, s * 0.10f)
            cubicTo(s * 0.62f, s * 0.30f, s * 0.40f, s * 0.55f, s * 0.20f, s * 0.86f)
            moveTo(s * 0.20f, s * 0.86f)
            cubicTo(s * 0.30f, s * 0.93f, s * 0.50f, s * 0.86f, s * 0.68f, s * 0.90f)
        }
        val cuts = Path().apply {
            for (k in 1..6) {
                val t = k / 7f
                val x = mix(s * 0.84f, s * 0.36f, t)
                val y = mix(s * 0.13f, s * 0.62f, t)
                moveTo(x, y)
                lineTo(x - s * 0.08f, y - s * 0.015f)
            }
        }
        Engraving(fill, lines, max(1f, s * 0.022f), cuts, max(1f, s * 0.008f))
    }
    SettingsSection.CARE -> {
        // A key: a trefoil bow, a collar, the shaft and its bit.
        val lines = Path().apply {
            addOval(Rect(Offset(s * 0.5f, s * 0.14f), s * 0.075f))
            addOval(Rect(Offset(s * 0.4f, s * 0.27f), s * 0.075f))
            addOval(Rect(Offset(s * 0.6f, s * 0.27f), s * 0.075f))
        }
        val fill = Path().apply {
            addRoundRect(RoundRect(s * 0.42f, s * 0.35f, s * 0.58f, s * 0.40f, CornerRadius(s * 0.015f)))
            addRect(Rect(s * 0.475f, s * 0.40f, s * 0.525f, s * 0.88f))
            addRect(Rect(s * 0.525f, s * 0.70f, s * 0.66f, s * 0.75f))
            addRect(Rect(s * 0.525f, s * 0.79f, s * 0.62f, s * 0.84f))
            addOval(Rect(Offset(s * 0.5f, s * 0.88f), s * 0.03f))
        }
        Engraving(fill, lines, max(1f, s * 0.045f), null, 0f)
    }
}

@Composable
internal fun CardIcon(section: SettingsSection, look: SettingsLook, modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val s = size.minDimension
            val ox = (size.width - s) / 2f
            val oy = (size.height - s) / 2f
            val art = cardEngraving(section, s)
            val metal = Brush.linearGradient(
                listOf(look.goldBright, look.gold, look.goldDeep, look.gold),
                Offset(0f, 0f),
                Offset(s * 0.3f, s),
            )
            val depth = max(1f, s * 0.012f)
            val lineStroke = Stroke(art.lineW, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val cutStroke = Stroke(art.cutW, cap = StrokeCap.Round)
            val dark = Color.Black.copy(alpha = 0.55f)
            val light = Color.White.copy(alpha = 0.28f)
            val cutColor = look.goldDeep.copy(alpha = 0.9f)
            onDrawBehind {
                translate(ox, oy + depth) {
                    art.fill?.let { drawPath(it, dark) }
                    art.lines?.let { drawPath(it, dark, style = lineStroke) }
                }
                translate(ox, oy - depth * 0.7f) {
                    art.fill?.let { drawPath(it, light) }
                    art.lines?.let { drawPath(it, light, style = lineStroke) }
                }
                translate(ox, oy) {
                    art.fill?.let { drawPath(it, metal) }
                    art.lines?.let { drawPath(it, metal, style = lineStroke) }
                    art.cuts?.let { drawPath(it, cutColor, style = cutStroke) }
                }
            }
        },
    )
}

/** The small engraved icons at the left of each settings row. */
enum class RowIcon {
    PATH, ENGINE, CEILING, EQ, FADE, GAPLESS, SLEEP, SEAL, REPORT, DETAILS, CAR, SPEAKER,
    THEME, VIEW, SHELF, LAMP, WARMTH, CLOCK, TILT, HAPTIC, LEVEL, TITLE, SCREEN,
    FOLDER, ADD, SYNC, LENGTH, RESCAN, PLAYLIST, IMPORT, EXPORT, SMART, FIND, MOOD,
    LYRICS, FILE, ART, CACHE, BACKUP, RESTORE, INFO, REPLAY, RESET,
    AWARD, // v2.8.0 C5: the Hall of Records (a framed disc)
}

private fun rowIconPath(icon: RowIcon, s: Float): Path {
    val p = Path()
    fun m(x: Float, y: Float) = p.moveTo(x * s, y * s)
    fun l(x: Float, y: Float) = p.lineTo(x * s, y * s)
    fun c(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = p.cubicTo(x1 * s, y1 * s, x2 * s, y2 * s, x * s, y * s)
    fun circle(x: Float, y: Float, r: Float) = p.addOval(Rect(Offset(x * s, y * s), r * s))
    fun arc(x: Float, y: Float, r: Float, start: Float, sweep: Float) = p.addArc(Rect(Offset(x * s, y * s), r * s), start, sweep)
    fun box(x0: Float, y0: Float, x1: Float, y1: Float) {
        m(x0, y0); l(x1, y0); l(x1, y1); l(x0, y1); p.close()
    }
    fun tray() {
        m(0.18f, 0.62f); l(0.18f, 0.84f); l(0.82f, 0.84f); l(0.82f, 0.62f)
    }
    when (icon) {
        RowIcon.PATH -> {
            m(0.08f, 0.5f)
            c(0.2f, 0.2f, 0.3f, 0.2f, 0.4f, 0.5f)
            c(0.5f, 0.8f, 0.6f, 0.8f, 0.7f, 0.5f)
            c(0.78f, 0.28f, 0.86f, 0.3f, 0.92f, 0.5f)
        }
        RowIcon.ENGINE -> {
            circle(0.5f, 0.5f, 0.2f)
            circle(0.5f, 0.5f, 0.06f)
            for (k in 0 until 8) {
                val a = Math.toRadians(k * 45.0)
                val ca = kotlin.math.cos(a).toFloat()
                val sa = kotlin.math.sin(a).toFloat()
                m(0.5f + ca * 0.26f, 0.5f + sa * 0.26f)
                l(0.5f + ca * 0.36f, 0.5f + sa * 0.36f)
            }
        }
        RowIcon.CEILING -> {
            arc(0.5f, 0.62f, 0.36f, 180f, 180f)
            m(0.5f, 0.62f); l(0.68f, 0.36f)
            m(0.1f, 0.74f); l(0.9f, 0.74f)
            m(0.78f, 0.3f); l(0.84f, 0.24f)
        }
        RowIcon.EQ -> {
            m(0.28f, 0.14f); l(0.28f, 0.86f)
            m(0.5f, 0.14f); l(0.5f, 0.86f)
            m(0.72f, 0.14f); l(0.72f, 0.86f)
            circle(0.28f, 0.62f, 0.07f)
            circle(0.5f, 0.36f, 0.07f)
            circle(0.72f, 0.54f, 0.07f)
        }
        RowIcon.FADE -> {
            m(0.1f, 0.2f); c(0.4f, 0.2f, 0.6f, 0.8f, 0.9f, 0.8f)
            m(0.1f, 0.8f); c(0.4f, 0.8f, 0.6f, 0.2f, 0.9f, 0.2f)
        }
        RowIcon.GAPLESS -> {
            circle(0.32f, 0.5f, 0.18f)
            circle(0.68f, 0.5f, 0.18f)
        }
        RowIcon.SLEEP, RowIcon.MOOD -> {
            m(0.6f, 0.12f)
            c(0.2f, 0.16f, 0.16f, 0.84f, 0.62f, 0.88f)
            c(0.38f, 0.7f, 0.38f, 0.3f, 0.6f, 0.12f)
            if (icon == RowIcon.MOOD) circle(0.78f, 0.3f, 0.04f)
        }
        RowIcon.SEAL -> {
            circle(0.5f, 0.4f, 0.26f)
            circle(0.5f, 0.4f, 0.16f)
            m(0.36f, 0.62f); l(0.28f, 0.92f); l(0.4f, 0.84f); l(0.46f, 0.66f)
            m(0.64f, 0.62f); l(0.72f, 0.92f); l(0.6f, 0.84f); l(0.54f, 0.66f)
        }
        RowIcon.REPORT, RowIcon.FILE -> {
            m(0.24f, 0.1f); l(0.62f, 0.1f); l(0.78f, 0.26f); l(0.78f, 0.9f); l(0.24f, 0.9f); p.close()
            m(0.62f, 0.1f); l(0.62f, 0.26f); l(0.78f, 0.26f)
            if (icon == RowIcon.REPORT) {
                m(0.34f, 0.44f); l(0.68f, 0.44f)
                m(0.34f, 0.58f); l(0.68f, 0.58f)
                m(0.34f, 0.72f); l(0.56f, 0.72f)
            } else {
                m(0.34f, 0.5f); l(0.34f, 0.72f); l(0.46f, 0.72f)
                m(0.54f, 0.5f); l(0.54f, 0.72f)
                m(0.54f, 0.5f); c(0.7f, 0.5f, 0.7f, 0.62f, 0.54f, 0.62f)
            }
        }
        RowIcon.DETAILS -> {
            for (k in 0 until 3) {
                val y = 0.28f + 0.22f * k
                circle(0.2f, y, 0.035f)
                m(0.34f, y); l(0.86f, y)
            }
        }
        RowIcon.CAR -> {
            m(0.1f, 0.66f); l(0.1f, 0.5f); l(0.24f, 0.46f); l(0.36f, 0.3f); l(0.66f, 0.3f); l(0.78f, 0.46f); l(0.9f, 0.5f); l(0.9f, 0.66f); p.close()
            circle(0.28f, 0.68f, 0.08f)
            circle(0.72f, 0.68f, 0.08f)
        }
        RowIcon.SPEAKER -> {
            m(0.14f, 0.4f); l(0.3f, 0.4f); l(0.48f, 0.22f); l(0.48f, 0.78f); l(0.3f, 0.6f); l(0.14f, 0.6f); p.close()
            arc(0.48f, 0.5f, 0.18f, -45f, 90f)
            arc(0.48f, 0.5f, 0.32f, -45f, 90f)
        }
        RowIcon.THEME, RowIcon.ART -> {
            box(0.12f, 0.18f, 0.88f, 0.82f)
            if (icon == RowIcon.THEME) {
                m(0.2f, 0.74f); l(0.42f, 0.44f); l(0.56f, 0.6f); l(0.66f, 0.5f); l(0.8f, 0.74f)
                circle(0.7f, 0.32f, 0.05f)
            } else {
                circle(0.5f, 0.5f, 0.2f)
                circle(0.5f, 0.5f, 0.05f)
            }
        }
        RowIcon.VIEW -> {
            p.addRoundRect(RoundRect(0.3f * s, 0.1f * s, 0.7f * s, 0.9f * s, CornerRadius(0.06f * s)))
            m(0.44f, 0.8f); l(0.56f, 0.8f)
        }
        RowIcon.SHELF -> {
            m(0.08f, 0.8f); l(0.92f, 0.8f)
            box(0.16f, 0.36f, 0.36f, 0.8f)
            box(0.4f, 0.26f, 0.6f, 0.8f)
            m(0.66f, 0.8f); l(0.78f, 0.34f); l(0.88f, 0.37f); l(0.78f, 0.8f)
        }
        RowIcon.LAMP -> {
            m(0.36f, 0.14f); l(0.64f, 0.14f); l(0.78f, 0.44f); l(0.22f, 0.44f); p.close()
            m(0.5f, 0.44f); l(0.5f, 0.8f)
            m(0.3f, 0.86f); l(0.7f, 0.86f)
        }
        RowIcon.WARMTH -> {
            circle(0.5f, 0.5f, 0.16f)
            for (k in 0 until 8) {
                val a = Math.toRadians(k * 45.0 + 22.5)
                val ca = kotlin.math.cos(a).toFloat()
                val sa = kotlin.math.sin(a).toFloat()
                m(0.5f + ca * 0.26f, 0.5f + sa * 0.26f)
                l(0.5f + ca * 0.38f, 0.5f + sa * 0.38f)
            }
        }
        RowIcon.CLOCK -> {
            circle(0.5f, 0.5f, 0.36f)
            m(0.5f, 0.5f); l(0.5f, 0.26f)
            m(0.5f, 0.5f); l(0.66f, 0.6f)
        }
        RowIcon.TILT -> {
            m(0.3f, 0.2f); l(0.66f, 0.12f); l(0.74f, 0.78f); l(0.38f, 0.86f); p.close()
            arc(0.5f, 0.5f, 0.44f, 200f, 50f)
            arc(0.5f, 0.5f, 0.44f, 20f, 50f)
        }
        RowIcon.HAPTIC -> {
            p.addRoundRect(RoundRect(0.36f * s, 0.16f * s, 0.64f * s, 0.84f * s, CornerRadius(0.05f * s)))
            m(0.22f, 0.36f); l(0.16f, 0.44f); l(0.22f, 0.52f); l(0.16f, 0.6f)
            m(0.78f, 0.36f); l(0.84f, 0.44f); l(0.78f, 0.52f); l(0.84f, 0.6f)
        }
        RowIcon.LEVEL -> {
            m(0.2f, 0.84f); l(0.2f, 0.66f)
            m(0.4f, 0.84f); l(0.4f, 0.5f)
            m(0.6f, 0.84f); l(0.6f, 0.34f)
            m(0.8f, 0.84f); l(0.8f, 0.16f)
        }
        RowIcon.TITLE -> {
            m(0.2f, 0.24f); l(0.2f, 0.16f); l(0.8f, 0.16f); l(0.8f, 0.24f)
            m(0.5f, 0.16f); l(0.5f, 0.84f)
            m(0.38f, 0.84f); l(0.62f, 0.84f)
        }
        RowIcon.SCREEN -> {
            p.addRoundRect(RoundRect(0.28f * s, 0.1f * s, 0.72f * s, 0.9f * s, CornerRadius(0.06f * s)))
            circle(0.5f, 0.46f, 0.1f)
            m(0.5f, 0.24f); l(0.5f, 0.28f)
            m(0.5f, 0.64f); l(0.5f, 0.68f)
        }
        RowIcon.FOLDER, RowIcon.ADD -> {
            m(0.12f, 0.26f); l(0.4f, 0.26f); l(0.48f, 0.34f); l(0.88f, 0.34f); l(0.88f, 0.8f); l(0.12f, 0.8f); p.close()
            if (icon == RowIcon.ADD) {
                m(0.5f, 0.44f); l(0.5f, 0.7f)
                m(0.37f, 0.57f); l(0.63f, 0.57f)
            }
        }
        RowIcon.SYNC, RowIcon.RESET, RowIcon.RESTORE -> {
            arc(0.5f, 0.5f, 0.32f, 200f, 140f)
            m(0.82f, 0.38f); l(0.8f, 0.5f); l(0.7f, 0.44f)
            if (icon == RowIcon.SYNC) {
                arc(0.5f, 0.5f, 0.32f, 20f, 140f)
                m(0.18f, 0.62f); l(0.2f, 0.5f); l(0.3f, 0.56f)
            } else {
                arc(0.5f, 0.5f, 0.32f, 20f, 120f)
                if (icon == RowIcon.RESTORE) {
                    m(0.5f, 0.34f); l(0.5f, 0.5f); l(0.62f, 0.58f)
                }
            }
        }
        RowIcon.LENGTH -> {
            box(0.08f, 0.36f, 0.92f, 0.64f)
            for (k in 1..7) {
                val x = 0.08f + 0.105f * k
                m(x, 0.36f); l(x, if (k % 2 == 0) 0.52f else 0.46f)
            }
        }
        RowIcon.RESCAN, RowIcon.FIND -> {
            circle(0.42f, 0.42f, 0.24f)
            m(0.6f, 0.6f); l(0.84f, 0.84f)
            if (icon == RowIcon.FIND) {
                m(0.42f, 0.3f); l(0.42f, 0.5f)
                circle(0.38f, 0.52f, 0.04f)
            }
        }
        RowIcon.PLAYLIST -> {
            m(0.12f, 0.26f); l(0.6f, 0.26f)
            m(0.12f, 0.44f); l(0.6f, 0.44f)
            m(0.12f, 0.62f); l(0.4f, 0.62f)
            circle(0.62f, 0.76f, 0.09f)
            m(0.71f, 0.76f); l(0.71f, 0.34f); l(0.88f, 0.4f)
        }
        RowIcon.IMPORT -> {
            tray()
            m(0.5f, 0.12f); l(0.5f, 0.62f)
            m(0.36f, 0.48f); l(0.5f, 0.62f); l(0.64f, 0.48f)
        }
        RowIcon.EXPORT -> {
            tray()
            m(0.5f, 0.62f); l(0.5f, 0.12f)
            m(0.36f, 0.26f); l(0.5f, 0.12f); l(0.64f, 0.26f)
        }
        RowIcon.SMART -> {
            m(0.5f, 0.1f); c(0.54f, 0.4f, 0.6f, 0.46f, 0.9f, 0.5f)
            c(0.6f, 0.54f, 0.54f, 0.6f, 0.5f, 0.9f)
            c(0.46f, 0.6f, 0.4f, 0.54f, 0.1f, 0.5f)
            c(0.4f, 0.46f, 0.46f, 0.4f, 0.5f, 0.1f)
        }
        RowIcon.LYRICS -> {
            m(0.82f, 0.12f)
            c(0.56f, 0.2f, 0.36f, 0.44f, 0.26f, 0.8f)
            m(0.82f, 0.12f); c(0.8f, 0.36f, 0.6f, 0.56f, 0.32f, 0.66f)
            m(0.18f, 0.88f); c(0.36f, 0.84f, 0.56f, 0.92f, 0.82f, 0.86f)
        }
        RowIcon.CACHE -> {
            m(0.2f, 0.28f); l(0.8f, 0.28f)
            m(0.28f, 0.3f); l(0.34f, 0.86f); l(0.66f, 0.86f); l(0.72f, 0.3f)
            m(0.42f, 0.16f); l(0.58f, 0.16f)
        }
        RowIcon.BACKUP -> {
            box(0.14f, 0.24f, 0.86f, 0.4f)
            box(0.2f, 0.4f, 0.8f, 0.86f)
            m(0.4f, 0.54f); l(0.6f, 0.54f)
        }
        RowIcon.INFO -> {
            circle(0.5f, 0.5f, 0.38f)
            m(0.5f, 0.44f); l(0.5f, 0.7f)
            circle(0.5f, 0.31f, 0.025f)
        }
        RowIcon.REPLAY -> {
            circle(0.5f, 0.5f, 0.38f)
            m(0.42f, 0.34f); l(0.66f, 0.5f); l(0.42f, 0.66f); p.close()
        }
        RowIcon.AWARD -> {
            // v2.8.0 C5: a framed disc, as on the Hall of Records wall.
            box(0.14f, 0.14f, 0.86f, 0.86f)
            circle(0.5f, 0.5f, 0.27f)
            circle(0.5f, 0.5f, 0.09f)
        }
    }
    return p
}

/** A delicate engraved icon in the skin's metal: a dark lower edge, a light upper edge, then the metal. */
@Composable
fun EngravedRowIcon(icon: RowIcon, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    Spacer(
        modifier.drawWithCache {
            val s = size.minDimension
            val ox = (size.width - s) / 2f
            val oy = (size.height - s) / 2f
            val path = rowIconPath(icon, s)
            val stroke = Stroke(max(1f, s * 0.06f), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val metal = Brush.verticalGradient(listOf(skin.accentBright, skin.accent, lerp(skin.accent, Color.Black, 0.4f)), 0f, s)
            val d = max(0.7f, s * 0.035f)
            val dark = Color.Black.copy(alpha = 0.5f)
            val light = Color.White.copy(alpha = 0.16f)
            onDrawBehind {
                translate(ox, oy + d) { drawPath(path, dark, style = stroke) }
                translate(ox, oy - d * 0.6f) { drawPath(path, light, style = stroke) }
                translate(ox, oy) { drawPath(path, metal, style = stroke) }
            }
        },
    )
}

// ---------------------------------------------------------------- Rows and groups (used by RearPanel.kt)

/** A group of rows under a small-caps heading, with a fine gold rule above (except the first). */
@Composable
fun SettingGroup(title: String, first: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val skin = LocalSkin.current
    Column(Modifier.fillMaxWidth()) {
        if (!first) {
            Spacer(Modifier.height(12.dp))
            Hairline(skin.accent.copy(alpha = 0.55f))
            Spacer(Modifier.height(16.dp))
        } else {
            Spacer(Modifier.height(6.dp))
        }
        SmallCaps(title, skin.accent, size = 10.sp, spacing = 3.sp)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

/** A row: an engraved icon, the label in the serif, a helper line in small Jost, and the control at the right. */
@Composable
fun SettingRow(icon: RowIcon, label: String, hint: String? = null, control: @Composable () -> Unit) = ConsoleRowScope(label) { focusMod -> // v2.9.0 C12: the console's dial can rest here
    Row(Modifier.fillMaxWidth().then(focusMod).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        // v2.2.0 polish: the icon sits beside the label's first line, not adrift in the middle of a long hint.
        // v2.2.0 final: icon+label share their own row, so a label-only row stays centred against the 44 dp toggle (Top alone dropped the icon 10 dp above its label).
        Row(Modifier.weight(1f).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            EngravedRowIcon(icon, Modifier.align(Alignment.Top).size(24.dp))
            Spacer(Modifier.width(14.dp))
            SettingLabel(label, hint, Modifier.weight(1f))
        }
        control()
    }
}

/** A row whose control is wide (pills, several buttons): the label above, the control below. */
@Composable
fun SettingStack(icon: RowIcon, label: String, hint: String? = null, control: @Composable () -> Unit) = ConsoleRowScope(label) { focusMod -> // v2.9.0 C12
    Column(Modifier.fillMaxWidth().then(focusMod).padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EngravedRowIcon(icon, Modifier.align(Alignment.Top).size(24.dp)) // v2.2.0 polish: beside the label's first line, as in SettingRow
            Spacer(Modifier.width(14.dp))
            SettingLabel(label, hint, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.padding(start = 38.dp)) { control() }
    }
}

@Composable
private fun SettingLabel(label: String, hint: String?, modifier: Modifier) {
    val skin = LocalSkin.current
    Column(modifier) {
        Text(label, color = skin.text, fontFamily = skin.display, fontSize = 19.sp, lineHeight = 22.sp)
        if (hint != null) {
            Text(
                hint,
                color = LocalConsoleSpec.current?.inkDim ?: skin.text.copy(alpha = 0.6f), // v2.11.0 F1: the console's own hint ink
                fontFamily = skin.body,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- The section page

@Composable
private fun SettingsPageLayer(
    state: AppState,
    prefsVersion: Int,
    look: SettingsLook,
    grow: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    cardRect: Rect,
    pageRect: Rect,
    pageW: Dp,
) {
    val ui = state.ui
    val view = LocalView.current
    val reduce = rememberReduceMotion()
    var shown by remember { mutableStateOf<SettingsSection?>(null) }
    val page = ui.settingsPage
    LaunchedEffect(page) {
        if (page != null) {
            shown = page
            // The centre card grows to fill the screen, easing out.
            if (reduce) grow.snapTo(1f) else grow.animateTo(1f, tween(450, easing = LinearOutSlowInEasing))
        } else {
            if (reduce) grow.snapTo(0f) else grow.animateTo(0f, tween(380, easing = FastOutSlowInEasing))
            shown = null
        }
    }
    val current = shown ?: return

    fun go(dir: Int) {
        val next = current.ordinal + dir
        if (next in 0 until SettingsSection.entries.size) {
            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
            ui.settingsCard = next
            ui.settingsPage = SettingsSection.entries[next]
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { } }
            .drawWithCache {
                val s1 = Stroke(1.dp.toPx())
                val s2 = Stroke(0.6.dp.toPx())
                val i1 = 7.dp.toPx()
                val i2 = 10.dp.toPx()
                val rad = CornerRadius(10.dp.toPx())
                val hair = CornerRadius(2.dp.toPx())
                val bg = Brush.verticalGradient(listOf(look.stockHi, look.stock, look.stockLo), pageRect.top, pageRect.bottom)
                val shadow = Color.Black.copy(alpha = 0.12f)
                val rule1 = look.gold.copy(alpha = 0.85f)
                val rule2 = look.gold.copy(alpha = 0.5f)
                onDrawWithContent {
                    val g = grow.value
                    val l = mix(cardRect.left, pageRect.left, g)
                    val t = mix(cardRect.top, pageRect.top, g)
                    val r = mix(cardRect.right, pageRect.right, g)
                    val b = mix(cardRect.bottom, pageRect.bottom, g)
                    val w = r - l
                    val h = b - t
                    for (k in 1..3) {
                        drawRoundRect(shadow, Offset(l - k * 2f, t + k * 3f), Size(w + k * 4f, h + k * 2f), rad)
                    }
                    drawRoundRect(bg, Offset(l, t), Size(w, h), rad)
                    drawRoundRect(rule1, Offset(l + i1, t + i1), Size(w - 2 * i1, h - 2 * i1), hair, style = s1)
                    drawRect(rule2, Offset(l + i2, t + i2), Size(w - 2 * i2, h - 2 * i2), style = s2)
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
                .padding(top = 20.dp, bottom = 18.dp)
                .graphicsLayer {
                    val g = grow.value
                    alpha = ((g - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    val sc = 0.94f + 0.06f * g
                    scaleX = sc
                    scaleY = sc
                },
        ) {
            AnimatedContent(
                targetState = current,
                transitionSpec = {
                    val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally(tween(320)) { full -> dir * full / 3 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(260)) { full -> -dir * full / 3 } + fadeOut(tween(200)))
                },
                label = "settingsPage",
                modifier = Modifier.fillMaxSize(),
            ) { section ->
                Column(Modifier.fillMaxSize()) {
                    PageHeader(section, look, onBack = { ui.settingsPage = null }, onClose = { ui.rearOpen = false }, onSwipe = { go(it) })
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp),
                    ) {
                        SettingsSectionContent(section, state, prefsVersion)
                        Spacer(Modifier.height(40.dp))
                    }
                }
            }
        }
    }
}

/** The page's title in the display serif over a gold hairline; swipe it sideways for the neighbouring section. */
@Composable
private fun PageHeader(section: SettingsSection, look: SettingsLook, onBack: () -> Unit, onClose: () -> Unit, onSwipe: (Int) -> Unit) {
    val skin = LocalSkin.current
    val entries = SettingsSection.entries
    val prev = entries.getOrNull(section.ordinal - 1)
    val next = entries.getOrNull(section.ordinal + 1)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .pointerInput(section) {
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
            GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { onBack() }
            Spacer(Modifier.weight(1f))
            CardIcon(section, look, Modifier.size(30.dp))
            Spacer(Modifier.weight(1f))
            GlyphIcon(Glyph.CLOSE, look.inkDim, 15.dp) { onClose() }
        }
        // v2.8.0 C4: a long title ("Touch & Feel") shrinks to stay on one line on the cover screen instead of wrapping away.
        val fit = if (section.title.length > 9) 9f / section.title.length else 1f
        Text(section.title, color = look.ink, fontFamily = skin.display, fontSize = 40.sp * fit, maxLines = 1, softWrap = false)
        Hairline(look.gold.copy(alpha = 0.8f), Modifier.padding(horizontal = 40.dp, vertical = 4.dp))
        // v2.8.0 C4: larger Prev/Next (48 dp tall targets) and an index of every section between them.
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).heightIn(min = 48.dp).tap { if (prev != null) onSwipe(-1) }, contentAlignment = Alignment.CenterStart) {
                if (prev != null) SmallCaps("‹ " + prev.title, look.inkDim, Modifier.padding(start = 8.dp), size = if (prev.title.length > 9) 9.sp else 10.sp, spacing = 1.2.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (e in entries) {
                    val here = e == section
                    Box(
                        Modifier
                            .size(width = 10.dp, height = 40.dp)
                            .tap { if (!here) onSwipe(e.ordinal - section.ordinal) }
                            .semantics { contentDescription = e.title },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(if (here) 7.dp else 5.dp)
                                .background(if (here) look.goldBright else look.inkDim.copy(alpha = 0.45f), CircleShape),
                        )
                    }
                }
            }
            Box(Modifier.weight(1f).heightIn(min = 48.dp).tap { if (next != null) onSwipe(1) }, contentAlignment = Alignment.CenterEnd) {
                if (next != null) SmallCaps(next.title + " ›", look.inkDim, Modifier.padding(end = 8.dp), size = if (next.title.length > 9) 9.sp else 10.sp, spacing = 1.2.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

// ---------------------------------------------------------------- The material backdrop

/** Velvet, wood or marble in the skin's palette, with a gentle vignette; built once per size. */
@Composable
internal fun MaterialBackdrop(look: SettingsLook, modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val dim = Color.Black.copy(alpha = 0.42f)
            val base = Brush.verticalGradient(listOf(lerp(look.stock, Color.Black, 0.35f), lerp(look.stock, Color.Black, 0.1f), lerp(look.stock, Color.Black, 0.45f)))
            val vignette = Brush.radialGradient(
                listOf(Color.Transparent, Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                Offset(w / 2f, h * 0.48f),
                max(w, h) * 0.75f,
            )
            val rnd = java.util.Random(7L)
            // Velvet: a few broad, soft folds across the middle.
            val folds = ArrayList<Brush>()
            if (look.material == MAT_VELVET) {
                val hi = lerp(look.stock, Color.White, 0.16f).copy(alpha = 0.22f)
                for (k in 0 until 6) {
                    val y = h * (0.3f + 0.08f * k + 0.04f * rnd.nextFloat())
                    val tiltY = h * (0.06f - 0.12f * rnd.nextFloat())
                    folds += Brush.linearGradient(
                        listOf(Color.Transparent, hi, Color.Transparent),
                        Offset(w * 0.5f + tiltY * 0.3f, y - h * 0.035f),
                        Offset(w * 0.5f - tiltY * 0.3f, y + h * 0.035f),
                    )
                }
            }
            // Wood: long, slightly wavy grain lines.
            val grain = Path()
            val grainHi = Path()
            if (look.material == MAT_WOOD) {
                var y = 0f
                while (y < h) {
                    val target = if (rnd.nextInt(5) == 0) grainHi else grain
                    target.moveTo(0f, y)
                    var x = 0f
                    var yy = y
                    while (x < w) {
                        val nx = x + w * (0.18f + 0.12f * rnd.nextFloat())
                        val ny = yy + (rnd.nextFloat() - 0.5f) * 6f
                        target.cubicTo(x + (nx - x) * 0.4f, yy + (rnd.nextFloat() - 0.5f) * 8f, x + (nx - x) * 0.7f, ny, nx, ny)
                        x = nx
                        yy = ny
                    }
                    y += 3f + rnd.nextFloat() * 7f
                }
            }
            // Marble: a handful of long veins, a soft wide stroke under a fine one.
            val veins = Path()
            if (look.material == MAT_MARBLE) {
                for (k in 0 until 7) {
                    var x = w * rnd.nextFloat()
                    var y = -h * 0.05f
                    veins.moveTo(x, y)
                    while (y < h * 1.05f) {
                        val nx = x + (rnd.nextFloat() - 0.4f) * w * 0.3f
                        val ny = y + h * (0.08f + 0.1f * rnd.nextFloat())
                        veins.cubicTo(x + (rnd.nextFloat() - 0.5f) * w * 0.2f, y + (ny - y) * 0.3f, nx + (rnd.nextFloat() - 0.5f) * w * 0.2f, y + (ny - y) * 0.7f, nx, ny)
                        x = nx
                        y = ny
                    }
                }
            }
            val woodTint = lerp(look.stock, Color(0xFF3A2414), 0.55f).copy(alpha = 0.55f)
            val marbleTint = lerp(look.stock, Color.White, 0.08f).copy(alpha = 0.5f)
            val grainDark = Color.Black.copy(alpha = 0.16f)
            val grainLight = lerp(look.gold, Color.White, 0.3f).copy(alpha = 0.05f)
            val grainStroke = Stroke(1f)
            val veinSoft = Stroke(6f, cap = StrokeCap.Round)
            val veinFine = Stroke(1f, cap = StrokeCap.Round)
            val veinSoftColor = Color.White.copy(alpha = 0.035f)
            val veinFineColor = lerp(look.gold, Color.White, 0.5f).copy(alpha = 0.12f)
            onDrawBehind {
                drawRect(dim)
                drawRect(base, alpha = 0.9f)
                when (look.material) {
                    MAT_WOOD -> {
                        drawRect(woodTint)
                        drawPath(grain, grainDark, style = grainStroke)
                        drawPath(grainHi, grainLight, style = grainStroke)
                    }
                    MAT_MARBLE -> {
                        drawRect(marbleTint)
                        drawPath(veins, veinSoftColor, style = veinSoft)
                        drawPath(veins, veinFineColor, style = veinFine)
                    }
                    else -> for (f in folds) drawRect(f)
                }
                drawRect(vignette)
            }
        },
    )
}
