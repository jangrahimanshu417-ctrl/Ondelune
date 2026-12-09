package com.ondelune.player.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import com.ondelune.player.Prefs
import kotlinx.coroutines.delay
import java.util.Calendar
import kotlin.math.sin

/** The evening lamp's extra warmth and the golden hour's light. */
val DAYLIGHT_AMBER = Color(0xFFFFA24A)

/**
 * "Room follows the clock" (v0.7): the room's light follows the local time, graded in code over the plate and
 * the app-drawn layers, with no new art.
 * - Morning (06:00–10:00): a cooler, brighter, lower-contrast grade and a faint, slowly moving window streak.
 * - Day (10:00–16:30): the plate as authored.
 * - Golden hour (16:30–19:00): a warm amber grade with lifted reds and a low warm streak across the tabletop.
 * - Evening (19:00–22:30): about 35% toward the night plate, and a slightly warmer lamp.
 * - Late night (22:30–06:00): about 60% toward the night plate.
 * The weights below are blended phases (they sum to at most 1; the rest is Day). Re-evaluated every minute;
 * a change fades over about 20 s. The lamp's own states always win (see [RoomDeck] and [DayLightLayer]).
 */
object DayLight {
    const val MORNING = 0
    const val DAY = 1
    const val GOLDEN = 2
    const val EVENING = 3
    const val LATE = 4

    var morning by mutableFloatStateOf(0f)
        private set
    var golden by mutableFloatStateOf(0f)
        private set
    var evening by mutableFloatStateOf(0f)
        private set
    var late by mutableFloatStateOf(0f)
        private set

    private var settled = false

    /** How far the room goes toward its night plate. */
    val nightMix: Float get() = 0.35f * evening + 0.60f * late

    /** The evening's slightly warmer lamp glow, 0..1. */
    val lampWarm: Float get() = evening + 0.5f * late

    fun phaseAt(minuteOfDay: Int): Int = when (minuteOfDay) {
        in 360 until 600 -> MORNING
        in 600 until 990 -> DAY
        in 990 until 1140 -> GOLDEN
        in 1140 until 1350 -> EVENING
        else -> LATE
    }

    /** The phase the room should show now: the hidden preview override, else the clock (Day when the pref is off). */
    fun targetPhase(): Int {
        if (!Prefs.dayLight) return DAY
        val preview = Prefs.dayLightPreview
        if (preview in 0..4) return preview
        val cal = Calendar.getInstance()
        return phaseAt(cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE))
    }

    private fun set(m: Float, g: Float, e: Float, l: Float) {
        morning = m
        golden = g
        evening = e
        late = l
    }

    /** Fades from the current blend to [phase] over [ms] (0 cuts). Needs a frame clock (a LaunchedEffect). */
    suspend fun fadeTo(phase: Int, ms: Long) {
        val tm = if (phase == MORNING) 1f else 0f
        val tg = if (phase == GOLDEN) 1f else 0f
        val te = if (phase == EVENING) 1f else 0f
        val tl = if (phase == LATE) 1f else 0f
        if (morning == tm && golden == tg && evening == te && late == tl) return
        if (ms <= 0L) {
            set(tm, tg, te, tl)
            return
        }
        val m0 = morning
        val g0 = golden
        val e0 = evening
        val l0 = late
        val start = withFrameNanos { it }
        var t = 0f
        while (t < 1f) {
            t = withFrameNanos { now -> ((now - start) / (ms * 1_000_000f)).coerceIn(0f, 1f) }
            val k = easeInOut(t)
            set(m0 + (tm - m0) * k, g0 + (tg - g0) * k, e0 + (te - e0) * k, l0 + (tl - l0) * k)
        }
    }

    /** The first evaluation in a process cuts straight to the phase (no fade at app start). */
    fun takeFirst(): Boolean {
        val first = !settled
        settled = true
        return first
    }
}

/** Keeps [DayLight] on the clock: every minute, and at once when the preference or its preview changes. */
@Composable
fun DayLightDriver(reduceMotion: Boolean) {
    val prefsVersion by Prefs.version.collectAsState()
    LaunchedEffect(prefsVersion, reduceMotion) {
        var first = DayLight.takeFirst()
        while (true) {
            DayLight.fadeTo(DayLight.targetPhase(), if (first || reduceMotion) 0L else 20_000L)
            first = false
            val now = System.currentTimeMillis()
            delay(60_000L - now % 60_000L + 50L)
        }
    }
}

/**
 * The time-of-day grade, drawn over the plate and the deck the way [NightLayer] composites: a multiply and a
 * soft screen lift, the morning window streak, the golden streak across the tabletop at [tabletopY], and (when
 * there is no night plate, [synth]) the evening's relight in code. The lamp's night always wins: everything
 * here fades out as [DeckMotion.dim] rises. [light] is the very light version for the lower panel (grade only).
 * Brushes are built once per size; a frame allocates nothing.
 */
@Composable
fun DayLightLayer(
    motion: DeckMotion,
    synth: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    tabletopY: Float = -1f,
    light: Boolean = false,
) {
    val skin = LocalSkin.current
    val pal = skin.spec.palette
    Spacer(
        modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val relight = nightRelight(pal)
                // Morning: a soft diagonal band of window light across the back of the room, pale gold.
                val pale = lerp(pal.text, Color(0xFFFFE6B0), 0.55f)
                val bandTop = h * 0.04f
                val bandH = h * 0.22f
                val morningBand = Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.35f to pale.copy(alpha = 0.10f),
                    0.55f to pale.copy(alpha = 0.13f),
                    1f to Color.Transparent,
                    startY = bandTop,
                    endY = bandTop + bandH,
                )
                val bandPivot = Offset(w * 0.55f, bandTop + bandH / 2f)
                // Golden hour: a low-angle warm streak across the tabletop from the right.
                val ty = if (tabletopY > 0f) tabletopY else h * 0.72f
                val goldenR = w * 0.85f
                val goldenC = Offset(w * 1.04f, ty + h * 0.04f)
                val goldenStreak = Brush.radialGradient(
                    0f to DAYLIGHT_AMBER.copy(alpha = 0.22f),
                    0.45f to DAYLIGHT_AMBER.copy(alpha = 0.09f),
                    1f to Color.Transparent,
                    center = goldenC,
                    radius = goldenR,
                )
                val drift = w * 0.04f
                onDrawBehind {
                    val keep = (1f - motion.dim).coerceIn(0f, 1f)
                    if (keep <= 0.002f) return@onDrawBehind
                    val s = if (light) 0.35f * keep else keep
                    val m = DayLight.morning * s
                    val g = DayLight.golden * s
                    val e = DayLight.evening * s
                    val l = DayLight.late * s
                    if (m + g + e + l <= 0.002f) return@onDrawBehind
                    // The grade: cooler and softer in the morning, amber at golden hour, a touch warmer at night.
                    val mr = 1f - 0.03f * m - 0.02f * e
                    val mg = 1f - 0.01f * m - 0.07f * g - 0.04f * e - 0.02f * l
                    val mb = 1f - 0.20f * g - 0.09f * e - 0.04f * l
                    if (mr < 0.999f || mg < 0.999f || mb < 0.999f) drawRect(Color(mr, mg, mb), blendMode = BlendMode.Multiply)
                    val lr = 0.05f * m + 0.07f * g
                    val lg = 0.06f * m + 0.03f * g
                    val lb = 0.08f * m
                    if (lr + lg + lb > 0.003f) drawRect(Color(lr, lg, lb), blendMode = BlendMode.Screen)
                    if (light) {
                        val dim = 0.18f * DayLight.nightMix * keep
                        if (dim > 0.002f) drawRect(Color.Black, alpha = dim)
                        return@onDrawBehind
                    }
                    // Without a night plate the evening relights the room in code (the lamp's own night adds the rest).
                    if (synth) {
                        val x = (DayLight.nightMix - motion.dim).coerceIn(0f, 1f)
                        if (x > 0.002f) drawRect(lerp(Color.White, relight, x), blendMode = BlendMode.Multiply)
                    }
                    if (m > 0.01f) {
                        val dx = if (reduceMotion) 0f else drift * sin(motion.time * 0.035f)
                        withTransform({
                            translate(dx, 0f)
                            rotate(-22f, bandPivot)
                        }) {
                            drawRect(morningBand, Offset(-w * 0.3f, bandTop), Size(w * 1.6f, bandH), alpha = m.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                        }
                    }
                    if (g > 0.01f) {
                        withTransform({
                            rotate(-5f, goldenC)
                            scale(1f, 0.16f, goldenC)
                        }) {
                            drawCircle(goldenStreak, goldenR, goldenC, alpha = g.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                        }
                    }
                }
            },
    )
}

