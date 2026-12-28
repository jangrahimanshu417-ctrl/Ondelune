package com.ondelune.player.audio

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import com.ondelune.player.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** One stream format: an alternate setting at a verified rate, carrying a source of [srcBits]. */
data class DirectFormat(val alt: UsbAlt, val rate: Int, val srcBits: Int) {
    /** The format family that the safe-start check covers: alt setting, bit depth and subslot. */
    fun family(vidPid: String): String = "$vidPid:${alt.alt}:${alt.bits}/${alt.subslot}"
    fun label(): String = "${alt.bits}-bit · ${khz(rate)}"
}

data class DirectUi(
    val deviceName: String? = null,
    val vidPid: String = "",
    val uac: String = "",
    val speed: String = "",
    val open: Boolean = false,
    val streaming: Boolean = false,
    val format: DirectFormat? = null,
    val verifiedRate: Int? = null,
    val rateVerified: Boolean = false,
    val supportedRates: List<Int> = emptyList(),
    val altLines: List<String> = emptyList(),
    val hasVolume: Boolean = false,
    val volume: Float = 0f,
    val volumeDb: Float? = null,
    val volumeRange: String = "",
    val error: String? = null,
    val note: String? = null,
)

/** The card shown each time a DAC connects. */
class DacCard(val device: UsbDevice, val name: String, val preselectDirect: Boolean)

enum class SafePhase { ASK, PLAYING, QUESTION }

data class SafeStart(val phase: SafePhase, val deviceName: String, val label: String)

/**
 * Ondelune Direct: our own USB audio driver, like HiBy's USB Exclusive. This object owns the claimed
 * device, its controls and the native streaming engine; [UsbDirectAudioSink] feeds it.
 *
 * Hearing safety: the volume starts at 30% on every connect, a new format family must pass the soft
 * chime check first, and any USB error stops the stream (the DAC then receives nothing) and pauses playback.
 */
@SuppressLint("StaticFieldLeak")
object DirectEngine {
    const val CLAIM_FAILED = "Another app (like HiBy) is using the DAC. Close it and try again."
    private const val ACTION_PERMISSION = "com.ondelune.player.USB_PERMISSION"
    private const val RING_MS = 500
    private const val PRIME_MS = 30
    private const val SAFE_VOLUME = 0.30f
    private const val VOLUME_SPAN_DB = 60
    val STANDARD_RATES = listOf(44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000)
    private val EXTRA_RATES = listOf(8000, 11025, 16000, 22050, 24000, 32000, 705600, 768000)

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val control: Handler by lazy { Handler(HandlerThread("ondelune-usb-ctl").apply { start() }.looper) }
    private val lock = Any()

    /** Null when the packing self-check passed; otherwise Direct stays off and the report says why. */
    val selfCheckError: String? = runCatching { PcmPacker.selfCheck() }.getOrElse { "self-check crashed: ${it.message}" }
    val available: Boolean get() = UsbNative.loaded && selfCheckError == null

    private val _ui = MutableStateFlow(DirectUi())
    val ui: StateFlow<DirectUi> = _ui.asStateFlow()
    val card = MutableStateFlow<DacCard?>(null)
    val safeStart = MutableStateFlow<SafeStart?>(null)

    /** A short message for the interface to show once (it clears it). */
    val notice = MutableStateFlow<String?>(null)

    /** True when the Sound report should be offered after a failure. */
    val reportOffer = MutableStateFlow(false)

    /** Incremented whenever playback must pause right now (USB error, detach, safe-start gate). */
    val pauseRequests = MutableStateFlow(0)

    /** Incremented when a passed safe-start check may resume playback. */
    val resumeRequests = MutableStateFlow(0)

    /** v0.9.5 T4: a calm in-scene line (never an error) shown as the pilot-light whisper; [at] is elapsedRealtime. */
    class GentleNote(val id: Int, val text: String, val at: Long)

    val gentleNote = MutableStateFlow<GentleNote?>(null)
    private var gentleId = 0

    /** Posts a gentle note; the same line twice within two seconds shows once. Main thread or any thread. */
    fun gentle(text: String) {
        main.post {
            val now = SystemClock.elapsedRealtime()
            val last = gentleNote.value
            if (last == null || last.text != text || now - last.at >= 2000L) {
                gentleNote.value = GentleNote(++gentleId, text, now)
            }
        }
    }

    /** elapsedRealtime of the last unplug of the Direct DAC (0 = none), so late I/O errors read as the unplug. */
    @Volatile var unpluggedAt = 0L
        private set

    fun unpluggedRecently(windowMs: Long = 5000L): Boolean =
        unpluggedAt != 0L && SystemClock.elapsedRealtime() - unpluggedAt < windowMs

    val lastErrors = ArrayList<String>()

    /** Bits of the source that is playing and of the next item, from [FormatProbe] (null = unknown). */
    @Volatile var currentSourceBits: Int? = null
    @Volatile var nextSourceBits: Int? = null

    // ---- Session
    private var device: UsbDevice? = null
    private var conn: UsbDeviceConnection? = null
    private var info: UsbAudioInfo? = null
    private var ctrl: UacControl? = null
    private var acIface: UsbInterface? = null
    private var asIface: UsbInterface? = null
    private var highSpeed = true
    private var vidPid = ""
    private var supportedRates: List<Int> = emptyList()
    private var rateRangesText = ""

    // ---- Stream
    @Volatile private var handle = 0L
    private var current: DirectFormat? = null
    private var thread: Thread? = null
    @Volatile private var stopping = false

    /** Set when the stream died on a USB error; nothing restarts it until the user plays again. */
    @Volatile private var faulted = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var errorCount = 0
    private var lastErrorAt = 0L
    private val stats = LongArray(13)
    @Volatile private var pauseStopToken = 0

    // ---- Volume
    private var volUnit = 0
    private var volChannels: List<Int> = emptyList()
    private var volMin = 0
    private var volMax = 0
    private var volRes = 256
    @Volatile private var volTarget = -1
    private var volRaw = 0
    private var restoreVolRaw = -1

    // ---- Safe start
    @Volatile private var gateFormat: DirectFormat? = null
    @Volatile var gated: Boolean = false
        private set

    fun init(context: Context) {
        app = context.applicationContext
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        runCatching { app.registerReceiver(usbReceiver, usbFilter, Context.RECEIVER_EXPORTED) }
        runCatching { app.registerReceiver(permissionReceiver, IntentFilter(ACTION_PERMISSION), Context.RECEIVER_NOT_EXPORTED) }
        // A DAC that was already plugged in when Ondelune started gets the same card.
        val um = app.getSystemService(UsbManager::class.java)
        val present = runCatching { um?.deviceList?.values?.firstOrNull { isAudio(it) } }.getOrNull()
        if (present != null) card.value = DacCard(present, nameOf(present), false)
    }

    private fun isAudio(d: UsbDevice): Boolean {
        if (d.deviceClass == UsbConstants.USB_CLASS_AUDIO) return true
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
            if (itf.interfaceClass == UsbConstants.USB_CLASS_AUDIO && itf.interfaceSubclass == 2) return true
        }
        return false
    }

    fun nameOf(d: UsbDevice): String {
        val raw = d.productName?.trim().orEmpty().ifEmpty { "USB DAC" }
        // "DAWN PRO2" reads better as "Dawn Pro 2".
        val pretty = if (raw == raw.uppercase()) {
            raw.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        } else {
            raw
        }
        return pretty.replace(Regex("([A-Za-z])(\\d)$"), "$1 $2")
    }

    private fun usbDevice(intent: Intent): UsbDevice? =
        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            val i = intent ?: return
            val d = usbDevice(i) ?: return
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    // Hearing safety: no stale mixer preference may survive a new connection, and a new
                    // connection always starts at the safe 30%, never at a level kept from before.
                    AndroidOutput.clearAllMixerPreferences()
                    if (isAudio(d)) restoreVolRaw = -1
                    if (isAudio(d)) onAttached(d, false)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device?.deviceName == d.deviceName) {
                        onDetached()
                    } else if (suspendedDevice?.deviceName == d.deviceName) {
                        suspendedDevice = null
                        restoreVolRaw = -1
                    }
                    if (card.value?.device?.deviceName == d.deviceName) card.value = null
                }
            }
        }
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            val i = intent ?: return
            val d = usbDevice(i) ?: return
            if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                openAsync(d)
            } else {
                notice.value = "Without USB permission Ondelune keeps using the Android path."
            }
        }
    }

    /** From MainActivity when Android opened us with "Open Ondelune to handle …?" (OK grants permission). */
    fun onAttachIntent(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val d = usbDevice(intent) ?: return
        if (isAudio(d)) onAttached(d, true)
    }

    private fun onAttached(d: UsbDevice, fromDialog: Boolean) {
        if (device?.deviceName == d.deviceName && _ui.value.open) return
        val existing = card.value
        if (existing != null && existing.device.deviceName == d.deviceName && !fromDialog) return
        card.value = DacCard(d, nameOf(d), fromDialog || existing?.preselectDirect == true)
    }

    fun dismissCard() {
        card.value = null
    }

    /** [Play direct · purest] on the connect card or the output panel. */
    fun chooseDirect(d: UsbDevice?) {
        card.value = null
        val target = d ?: device ?: findAudioDevice()
        if (target == null) {
            notice.value = "Connect a USB DAC to play direct."
            return
        }
        if (!available) {
            notice.value = "Ondelune Direct is unavailable on this build. The Sound report has details."
            reportOffer.value = true
            return
        }
        val um = app.getSystemService(UsbManager::class.java) ?: return
        if (um.hasPermission(target)) {
            openAsync(target)
        } else {
            val pi = PendingIntent.getBroadcast(
                app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            um.requestPermission(target, pi)
        }
    }

    /** [Use Android]: release the DAC back to Android's own driver. */
    fun chooseAndroid() {
        card.value = null
        clearGate()
        suspendedDevice = null
        restoreVolRaw = -1
        control.post { close(reattach = true, reason = null) }
    }

    fun findAudioDevice(): UsbDevice? {
        val um = app.getSystemService(UsbManager::class.java) ?: return null
        return runCatching { um.deviceList.values.firstOrNull { isAudio(it) } }.getOrNull()
    }

    private fun openAsync(d: UsbDevice) {
        control.post {
            val err = open(d)
            main.post {
                if (err == null) {
                    AudioBus.path.value = OutputPath.DIRECT
                } else {
                    notice.value = err
                    AudioBus.path.value = OutputPath.ANDROID
                }
            }
        }
    }

    private fun findInterface(d: UsbDevice, id: Int, alt: Int): UsbInterface? {
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
            if (itf.id == id && itf.alternateSetting == alt) return itf
        }
        return null
    }

    /** Opens and claims the DAC, reads its rates and volume, and sets the safe 30% level. */
    private fun open(d: UsbDevice): String? = synchronized(lock) {
        if (conn != null && device?.deviceName == d.deviceName) return null
        closeLocked(reattach = false)
        val um = app.getSystemService(UsbManager::class.java) ?: return "USB is unavailable"
        if (!um.hasPermission(d)) return "Ondelune has no permission for ${nameOf(d)}."
        val c = um.openDevice(d) ?: return "${nameOf(d)} could not be opened."
        val parsed = UsbAudioInfo.parse(c.rawDescriptors ?: ByteArray(0))
        if (parsed == null) {
            c.close()
            return "${nameOf(d)} does not describe a USB audio output Ondelune understands."
        }
        val ac = findInterface(d, parsed.controlIface, 0)
        val asI = findInterface(d, parsed.streamingIface, 0)
        if (ac == null || asI == null || !c.claimInterface(ac, true) || !c.claimInterface(asI, true)) {
            runCatching { if (ac != null) c.releaseInterface(ac) }
            c.close()
            return CLAIM_FAILED
        }
        c.setInterface(asI)
        device = d
        conn = c
        info = parsed
        acIface = ac
        asIface = asI
        ctrl = UacControl(c, parsed)
        vidPid = "%04x:%04x".format(d.vendorId, d.productId)
        val speed = UsbNative.nativeGetSpeed(c.fileDescriptor)
        highSpeed = if (speed > 0) speed >= 3 else parsed.uac2
        errorCount = 0
        faulted = false
        readRates()
        readVolume()
        // Safe volume on connect: 30% of the range. Coming back after a track Android played, the level
        // the listener had chosen is kept.
        val keep = restoreVolRaw
        restoreVolRaw = -1
        if (volChannels.isNotEmpty()) applyVolumeRaw(if (keep >= 0) minOf(keep.coerceIn(volMin, volMax), rawFor(ceiling)) else rawFor(SAFE_VOLUME))
        _ui.value = DirectUi(
            deviceName = nameOf(d),
            vidPid = vidPid,
            uac = if (parsed.uac2) "UAC2" else "UAC1",
            speed = when {
                speed >= 5 -> "SuperSpeed"
                speed == 3 -> "High speed (480 Mbit/s)"
                speed in 1..2 -> "Full speed (12 Mbit/s)"
                else -> if (highSpeed) "High speed (assumed)" else "Full speed (assumed)"
            },
            open = true,
            supportedRates = supportedRates,
            altLines = parsed.alts.map { it.describe() },
            hasVolume = volChannels.isNotEmpty(),
            volume = fractionFor(volRaw),
            volumeDb = if (volChannels.isNotEmpty()) volRaw / 256f else null,
            volumeRange = if (volChannels.isNotEmpty()) "%.1f to %.1f dB, step %.2f dB".format(volMin / 256f, volMax / 256f, volRes / 256f) else "none",
        )
        null
    }

    private fun readRates() {
        val i = info ?: return
        val c = ctrl ?: return
        val all = (STANDARD_RATES + EXTRA_RATES).sorted()
        if (i.uac2) {
            val clock = i.alts.firstOrNull()?.let { c.clockFor(it) }
            val ranges = if (clock != null) c.rateRanges(clock) else emptyList()
            rateRangesText = ranges.joinToString("; ") { "${it[0]}–${it[1]} step ${it[2]}" }
            supportedRates = if (ranges.isEmpty()) STANDARD_RATES else all.filter { r ->
                ranges.any { rg -> r >= rg[0] && r <= rg[1] && (rg[2] == 0L || (r - rg[0]) % rg[2] == 0L) }
            }
        } else {
            supportedRates = all.filter { r -> i.alts.any { altSupports(it, r) } }
            rateRangesText = i.alts.joinToString("; ") { a -> "alt ${a.alt}: " + if (a.continuous) "${a.rates.getOrNull(0)}–${a.rates.getOrNull(1)}" else a.rates.joinToString(", ") }
        }
    }

    private fun altSupports(a: UsbAlt, rate: Int): Boolean {
        if (info?.uac2 == true) return rate in supportedRates
        if (a.continuous) return a.rates.size >= 2 && rate >= a.rates[0] && rate <= a.rates[1]
        return rate in a.rates
    }

    /** Chooses the best alt setting for a source, or null when Direct must decline (never truncate or resample). */
    fun chooseAlt(srcBits: Int, rate: Int, channels: Int): UsbAlt? {
        val i = info ?: return null
        if (channels > 2) return null
        val bad = Prefs.directBad
        val cands = i.alts.filter { a ->
            a.channels == 2 && a.bits >= srcBits && a.subslot * 8 >= srcBits && altSupports(a, rate) &&
                a.frameBytes > 0 && a.maxPacket >= a.frameBytes && DirectFormat(a, rate, srcBits).family(vidPid) !in bad
        }
        if (cands.isEmpty()) return null
        // v0.4.1: one proven format for everything. The widest alt setting (24/32-bit in a 4-byte slot)
        // carries 16-bit samples left-justified, which is still bit-exact; the 16-bit alt is no longer used.
        return cands.sortedWith(
            compareByDescending<UsbAlt> { it.subslot == 4 }
                .thenByDescending { it.bits }
                .thenByDescending { it.subslot },
        ).first()
    }

    fun rateSupported(rate: Int): Boolean = info?.alts?.any { altSupports(it, rate) } == true

    val isOpen: Boolean get() = synchronized(lock) { conn != null }
    val deviceName: String get() = _ui.value.deviceName ?: "the DAC"

    // ---------------------------------------------------------------- Stream control (playback thread)

    fun isTrusted(f: DirectFormat): Boolean = f.family(vidPid) in Prefs.directTrusted

    /**
     * Sets the clock and the alt setting for [f] and builds the native engine. Returns null when the DAC
     * reads back exactly the requested rate; otherwise an error and nothing streams.
     */
    fun prepare(f: DirectFormat): String? = synchronized(lock) {
        val c = conn ?: return "The DAC is not open"
        val i = info ?: return "The DAC is not open"
        val cur = current
        if (handle != 0L && cur != null && cur.alt == f.alt && cur.rate == f.rate) {
            current = f
            updateUi { it.copy(format = f) }
            return null
        }
        stopLocked()
        destroyLocked()
        val d = device ?: return "The DAC is gone"
        val alt0 = asIface ?: return "The DAC is gone"
        val altIf = findInterface(d, f.alt.iface, f.alt.alt) ?: return "Alt setting ${f.alt.alt} is missing"
        c.setInterface(alt0)
        var verified: Int? = null
        var rateVerified = false
        val cc = ctrl ?: return "The DAC is not open"
        if (i.uac2) {
            val clock = cc.clockFor(f.alt) ?: return "The DAC has no clock source"
            if (cc.getClockRate(clock) != f.rate) cc.setClockRate(clock, f.rate)
            for (k in 0 until 8) {
                verified = cc.getClockRate(clock)
                if (verified == f.rate) break
                SystemClock.sleep(15)
            }
            if (verified != f.rate) {
                return "${deviceName} did not lock to ${khz(f.rate)} (it reports ${verified?.let { khz(it) } ?: "nothing"})."
            }
            rateVerified = true
            if (!c.setInterface(altIf)) return "${deviceName} refused alt setting ${f.alt.alt}"
        } else {
            if (!c.setInterface(altIf)) return "${deviceName} refused alt setting ${f.alt.alt}"
            cc.setEndpointRate(f.alt.ep, f.rate)
            verified = cc.getEndpointRate(f.alt.ep)
            if (verified != null && verified != f.rate) {
                return "${deviceName} did not lock to ${khz(f.rate)} (it reports ${khz(verified)})."
            }
            rateVerified = verified == f.rate
            if (verified == null) verified = f.rate
        }
        val dil = if (highSpeed) (f.alt.interval - 1).coerceIn(0, 3) else 0
        val h = UsbNative.nativeCreate(
            c.fileDescriptor, f.alt.ep, f.alt.maxPacket, f.alt.fbEp, f.alt.fbMaxPacket, highSpeed, dil,
            f.rate, f.alt.frameBytes, RING_MS, PRIME_MS,
        )
        if (h == 0L) return "The USB engine could not start"
        handle = h
        current = f
        UsbNative.nativeSetPaused(h, true)
        updateUi { it.copy(format = f, verifiedRate = verified, rateVerified = rateVerified, error = null) }
        null
    }

    fun frameBytes(): Int = current?.alt?.frameBytes ?: 0

    /** The native ring's size in frames at [rate] (as ondelune_usb.cpp sizes it), for the certificate's timing. */
    fun ringFrames(rate: Int): Long = rate.toLong() * maxOf(RING_MS, 100) / 1000L

    fun start() {
        synchronized(lock) { startLocked() }
    }

    private fun startLocked() {
        val h = handle
        if (h == 0L || thread != null || faulted) return
        stopping = false
        UsbNative.nativeSetEndOfStream(h, false)
        acquireWake()
        val t = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val rc = UsbNative.nativeRun(h)
            onStreamExit(h, rc)
        }, "ondelune-usb-stream")
        t.priority = Thread.MAX_PRIORITY
        thread = t
        t.start()
        updateUi { it.copy(streaming = true) }
    }

    val streaming: Boolean get() = thread != null

    /** Stops after the URBs in flight; the DAC then receives nothing, which it plays as silence. */
    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    private fun stopLocked() {
        val t = thread ?: return
        stopping = true
        UsbNative.nativeStop(handle)
        // The native loop exits within ~100 ms and its URB teardown takes up to ~500 ms more.
        runCatching { t.join(2000) }
        if (t.isAlive) zombie = t
        thread = null
        releaseWake()
        updateUi { it.copy(streaming = false) }
    }

    /** A stream thread that did not finish in time; its engine is leaked rather than freed under it. */
    private var zombie: Thread? = null

    private fun destroyLocked() {
        val h = handle
        if (h != 0L) {
            if (zombie?.isAlive == true) {
                addError("The USB stream thread did not stop in time; its engine was not freed.")
            } else {
                UsbNative.nativeStats(h, stats)
                UsbNative.nativeDestroy(h)
            }
        }
        zombie = null
        handle = 0L
        current = null
    }

    /** From the sink's play() and the chime: a user action may restart a stream that stopped on an error. */
    fun clearFault() {
        faulted = false
    }

    private fun onStreamExit(h: Long, rc: Int) {
        if (rc == 0 || stopping) return
        // Hearing safety: the stream stays stopped (the sink cannot restart it) until the user plays again.
        faulted = true
        // v0.9.5 T4: pause at once; an error that is really the DAC being unplugged is handled as the unplug.
        val dev = device
        main.post {
            pauseRequests.value = pauseRequests.value + 1
            synchronized(lock) {
                if (handle == h) {
                    thread = null
                    releaseWake()
                }
            }
            if (looksUnplugged(dev, rc)) {
                onUnplugged(dev)
            } else {
                // The detach broadcast can trail the failing transfer by a few hundred milliseconds.
                main.postDelayed({
                    if (looksUnplugged(dev, rc) || (dev != null && !UsbPresence.isAttached(app, dev.deviceName))) {
                        onUnplugged(dev)
                    } else {
                        onStreamError(h, rc)
                    }
                }, 450L)
            }
        }
    }

    private fun looksUnplugged(dev: UsbDevice?, rc: Int): Boolean =
        unpluggedRecently() || rc == -19 || (dev != null && UsbPresence.isUnplugCode(rc) && !UsbPresence.isAttached(app, dev.deviceName))

    private fun onStreamError(h: Long, rc: Int) {
        run {
            val msg = "The USB stream stopped (${errnoName(rc)}). Playback is paused; nothing more is sent."
            addError(msg)
            updateUi { it.copy(streaming = false, error = msg) }
            synchronized(lock) {
                if (handle == h) {
                    thread = null
                    releaseWake()
                }
            }
            pauseRequests.value = pauseRequests.value + 1
            reportOffer.value = true
            val now = SystemClock.elapsedRealtime()
            errorCount = if (now - lastErrorAt < 60_000L) errorCount + 1 else 1
            lastErrorAt = now
            if (errorCount >= 3 || rc == -19) {
                notice.value = "Ondelune Direct stopped after USB errors and switched to the Android path."
                AudioBus.pauseOnNextRebuild = true
                control.post { close(reattach = rc != -19, reason = msg) }
            } else {
                notice.value = msg
            }
        }
    }

    /**
     * v0.9.5 T4: the DAC went away (detach broadcast, ENODEV, or an I/O error with the device gone). Not a
     * failure: pause, stop the engine, release the interfaces, and hand back to the Android path paused, with
     * the queue and position kept. The next connection starts at the safe 30% again. Idempotent.
     */
    fun onUnplugged(dev: UsbDevice? = device) {
        val now = SystemClock.elapsedRealtime()
        val repeat = now - unpluggedAt < 1500L
        unpluggedAt = now
        suspendedDevice = null
        restoreVolRaw = -1
        AudioBus.pauseOnNextRebuild = true
        pauseRequests.value = pauseRequests.value + 1
        safeStart.value = null
        gated = false
        gateFormat = null
        if (dev == null || card.value?.device?.deviceName == dev.deviceName) card.value = null
        if (repeat) return
        runCatching { AndroidOutput.clearAllMixerPreferences() }
        gentle("Switching to Android audio")
        val name = deviceName
        control.post {
            synchronized(lock) { closeLocked(reattach = false) }
            faulted = false
            main.post {
                addError("$name was unplugged; playback paused and handed back to the Android path.")
                _ui.value = _ui.value.copy(open = false, streaming = false, hasVolume = false, error = null, note = null)
                AudioBus.path.value = OutputPath.ANDROID
            }
        }
    }

    /** v0.9.5 T4: the service saw a player error while Direct was playing; true when it is the unplug (handled here). */
    fun absorbPlayerError(): Boolean {
        val d = device
        val gone = unpluggedRecently() || (d != null && !UsbPresence.isAttached(app, d.deviceName)) || d == null
        if (gone) onUnplugged(d)
        return gone
    }

    // The native engine is only freed under [lock], so every call into it holds the lock too.
    fun write(buf: ByteBuffer, len: Int): Int = synchronized(lock) {
        val h = handle
        // v0.9.5 T4: a native failure (negative) after an unplug writes nothing; the stream exit handles it.
        if (h == 0L) 0 else UsbNative.nativeWrite(h, buf, len).coerceAtLeast(0)
    }

    fun freeFrames(): Long = synchronized(lock) { handle.let { if (it == 0L) 0L else UsbNative.nativeFreeFrames(it) } }
    fun pendingFrames(): Long = synchronized(lock) { handle.let { if (it == 0L) 0L else UsbNative.nativePendingFrames(it) } }
    fun playedFrames(): Long = synchronized(lock) { handle.let { if (it == 0L) 0L else UsbNative.nativePlayedFrames(it) } }
    fun setEndOfStream(eos: Boolean) {
        synchronized(lock) {
            val h = handle
            if (h != 0L) UsbNative.nativeSetEndOfStream(h, eos)
        }
    }

    fun flush() {
        synchronized(lock) {
            if (handle != 0L) UsbNative.nativeFlush(handle)
        }
    }

    /** Pause sends whole packets of zeros; after 30 s of pause the stream stops to save power. */
    fun setPaused(paused: Boolean) {
        synchronized(lock) {
            val h = handle
            if (h == 0L) return
            UsbNative.nativeSetPaused(h, paused)
        }
        val token = ++pauseStopToken
        if (paused) {
            main.postDelayed({ if (token == pauseStopToken) control.post { stop() } }, 30_000L)
        }
    }

    fun handleIsLive(): Boolean = handle != 0L

    // ---------------------------------------------------------------- Safe start

    /** Called by the sink: [f] has not passed the chime check, so music waits and the card appears. */
    fun requestSafeStart(f: DirectFormat) {
        if (gated && gateFormat == f) return
        gateFormat = f
        gated = true
        main.post {
            safeStart.value = SafeStart(SafePhase.ASK, deviceName, f.label() + " · ${f.alt.subslot}-byte slot")
            pauseRequests.value = pauseRequests.value + 1
        }
    }

    /** Plays the soft chime: 1.2 s of 880 Hz at -20 dBFS, in the negotiated format, at 30% DAC volume (about -62 dB overall). May be replayed. */
    fun playChime() {
        val f = gateFormat ?: return
        if (!isOpen) {
            safeStart.value = null
            gated = false
            gateFormat = null
            return
        }
        chimeAbort = false
        faulted = false
        safeStart.value = safeStart.value?.copy(phase = SafePhase.PLAYING)
        control.post {
            if (volChannels.isNotEmpty()) applyVolumeRaw(rawFor(SAFE_VOLUME))
            if (!isOpen) {
                main.post { safeStart.value = null; gated = false; gateFormat = null }
                return@post
            }
            val err = prepare(f)
            if (err != null) {
                if (!isOpen) main.post { safeStart.value = null; gated = false; gateFormat = null }
                else main.post { failSafeStart(f, err) }
                return@post
            }
            flush()
            val bytes = chimeBytes(f)
            val total = bytes.capacity()
            var off = writeFrom(bytes, 0)
            synchronized(lock) { if (handle != 0L) UsbNative.nativeSetPaused(handle, false) }
            start()
            val deadline = SystemClock.elapsedRealtime() + 3000L
            while (off < total && !chimeAbort && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(20)
                off += writeFrom(bytes, off)
            }
            setEndOfStream(true)
            while (!chimeAbort && pendingFrames() > 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
            SystemClock.sleep(80)
            stop()
            synchronized(lock) { if (handle != 0L) UsbNative.nativeSetPaused(handle, true) }
            flush()
            main.post { if (safeStart.value?.phase == SafePhase.PLAYING) safeStart.value = safeStart.value?.copy(phase = SafePhase.QUESTION) }
        }
    }

    @Volatile private var chimeAbort = false

    private fun writeFrom(bytes: ByteBuffer, off: Int): Int {
        if (off >= bytes.capacity()) return 0
        bytes.position(off)
        val n = write(bytes.slice(), bytes.capacity() - off)
        bytes.position(0)
        return n.coerceAtLeast(0)
    }

    private fun chimeBytes(f: DirectFormat): ByteBuffer {
        val rate = f.rate
        val n = (rate * 1.2).toInt()
        val bits = f.alt.bits.coerceAtMost(f.alt.subslot * 8)
        val amp = 0.1 * ((1L shl (bits - 1)) - 1).toDouble()
        val out = ByteBuffer.allocateDirect(n * f.alt.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        val attack = rate * 0.08
        val release = rate * 0.45
        var pos = 0
        for (k in 0 until n) {
            val env = when {
                k < attack -> 0.5 - 0.5 * cos(PI * k / attack)
                k > n - release -> 0.5 - 0.5 * cos(PI * (n - k) / release)
                else -> 1.0
            }
            val v = (amp * env * sin(2.0 * PI * 880.0 * k / rate)).roundToInt().toLong()
            for (c in 0 until f.alt.channels) {
                PcmPacker.writeSlot(out, pos, v, bits, f.alt.subslot)
                pos += f.alt.subslot
            }
        }
        out.position(0)
        return out
    }

    /** The user's answer. A clean chime trusts this DAC and format; anything else stops and falls back. */
    fun answerSafeStart(clean: Boolean) {
        val f = gateFormat
        if (clean && f != null) {
            Prefs.directTrusted = Prefs.directTrusted + f.family(vidPid)
            safeStart.value = null
            gateFormat = null
            gated = false
            resumeRequests.value = resumeRequests.value + 1
            return
        }
        // Stop immediately: zeros from the next packet, then the stream ends.
        chimeAbort = true
        synchronized(lock) {
            val h = handle
            if (h != 0L) UsbNative.nativeSetPaused(h, true)
        }
        control.post { stop() }
        if (f != null) failSafeStart(f, "The chime check reported noise for ${f.label()}.")
    }

    /** Cancel on the first step: back to Android without marking anything. */
    fun cancelSafeStart() {
        safeStart.value = null
        gateFormat = null
        gated = false
        control.post { close(reattach = true, reason = null) }
    }

    private fun failSafeStart(f: DirectFormat, why: String) {
        Prefs.directBad = Prefs.directBad + f.family(vidPid)
        addError(why)
        safeStart.value = null
        gateFormat = null
        gated = false
        notice.value = "Switched to the Android path. Next time Ondelune tries a different format on ${deviceName}."
        reportOffer.value = true
        pauseRequests.value = pauseRequests.value + 1
        AudioBus.pauseOnNextRebuild = true
        control.post { close(reattach = true, reason = why) }
    }

    // ---------------------------------------------------------------- Declined tracks

    /** A track Direct cannot play untouched. [next] is true when it was the gapless next item. */
    class Decline(val id: Int, val reason: String, val next: Boolean)

    val declines = MutableStateFlow<Decline?>(null)
    private var declineId = 0

    /** The DAC lent back to Android for a declined track; Direct comes back for the next playable one. */
    @Volatile var suspendedDevice: UsbDevice? = null
        private set

    fun declineTrack(reason: String, next: Boolean) {
        if (!isOpen) return
        main.post {
            updateUi { it.copy(note = reason) }
            declines.value = Decline(++declineId, reason, next)
        }
    }

    /** Called by the service once the declined track is due: hand the DAC to Android for it. */
    fun suspendForDecline() {
        val d = device ?: return
        suspendedDevice = d
        restoreVolRaw = volRaw
        control.post { close(reattach = true, reason = null) }
    }

    /** True when a suspended Direct session can take over again for a track at [rate]. */
    fun canResumeFor(rate: Int?): Boolean = suspendedDevice != null && rate != null && rate in supportedRates

    /** As [canResumeFor], and only for mono or stereo tracks (Direct declines anything wider). */
    fun canResumeFor(rate: Int?, channels: Int?): Boolean = canResumeFor(rate) && channels != null && channels in 1..2

    fun resumeDirect() {
        val d = suspendedDevice ?: return
        suspendedDevice = null
        updateUi { it.copy(note = null) }
        openAsync(d)
    }

    // ---------------------------------------------------------------- Detach and release

    private fun onDetached() {
        // v0.9.5 T4: an unplug is not a failure: pause, release, back to Android with a gentle note.
        onUnplugged(device)
    }

    /** Called on the control thread. [reattach] hands the interfaces back to Android's driver. */
    fun close(reattach: Boolean, reason: String?) {
        clearGate()
        synchronized(lock) { closeLocked(reattach) }
        main.post {
            if (reason != null) addError(reason)
            _ui.value = _ui.value.copy(open = false, streaming = false, hasVolume = false, error = reason ?: _ui.value.error)
            AudioBus.path.value = OutputPath.ANDROID
        }
    }

    /** The DAC is being released: drop any pending chime check so it cannot fail a format later or gate a new session. */
    private fun clearGate() {
        gated = false
        gateFormat = null
        chimeAbort = true
        main.post { safeStart.value = null }
    }

    private fun closeLocked(reattach: Boolean) {
        stopLocked()
        destroyLocked()
        val c = conn
        if (c != null) {
            runCatching { asIface?.let { c.setInterface(it) } }
            val fd = c.fileDescriptor
            val ifaces = listOfNotNull(asIface, acIface)
            ifaces.forEach { runCatching { c.releaseInterface(it) } }
            if (reattach) ifaces.forEach { runCatching { UsbNative.nativeReattach(fd, it.id) } }
            runCatching { c.close() }
        }
        conn = null
        info = null
        ctrl = null
        asIface = null
        acIface = null
        device = null
        volChannels = emptyList()
    }

    // ---------------------------------------------------------------- Hardware volume

    private fun readVolume() {
        val i = info ?: return
        val c = ctrl ?: return
        volChannels = emptyList()
        val fu = i.volumeUnit() ?: return
        val chans = if (0 in fu.volumeChannels) listOf(0) else fu.volumeChannels.filter { it in 1..2 }
        if (chans.isEmpty()) return
        val range = c.volumeRange(fu.unitId, chans[0]) ?: return
        if (range[1] <= range[0]) return
        volUnit = fu.unitId
        volChannels = chans
        volMin = range[0]
        volMax = range[1]
        volRes = range[2].coerceAtLeast(1)
        volRaw = c.getVolume(fu.unitId, chans[0]) ?: volMin
    }

    private val volLow: Int get() = maxOf(volMin, volMax - VOLUME_SPAN_DB * 256)

    /** Perceptual: equal dB per step across the top 60 dB of the range (30% is about -42 dB); 0 is the DAC's minimum. */
    private fun rawFor(f: Float): Int {
        if (f <= 0f) return volMin
        val target = volLow + (volMax - volLow) * f.coerceIn(0f, 1f)
        val steps = ((target - volMin) / volRes).roundToInt()
        return (volMin + steps * volRes).coerceIn(volMin, volMax)
    }

    private fun fractionFor(raw: Int): Float =
        if (volMax <= volLow) 0f else ((raw - volLow).toFloat() / (volMax - volLow)).coerceIn(0f, 1f)

    private fun applyVolumeRaw(raw: Int) {
        val c = ctrl ?: return
        for (ch in volChannels) c.setVolume(volUnit, ch, raw)
        volRaw = c.getVolume(volUnit, volChannels.first()) ?: raw
        val shown = fractionFor(volRaw)
        val db = volRaw / 256f
        main.post { updateUi { it.copy(volume = shown, volumeDb = db) } }
    }

    val hasVolume: Boolean get() = _ui.value.open && _ui.value.hasVolume

    /**
     * Hearing safety for the DAC's hardware volume (v0.5.1):
     * - the level never goes above the user's ceiling (default 60%, about -24 dB below the DAC's maximum);
     * - volume keys and remote/system volume requests move at most ONE step (about 2 dB) per press, measured
     *   from the DAC's real current level, which is read back first (so the DAC's own buttons are respected);
     * - an absolute request from the system (for example One UI's volume panel) is treated as a direction only,
     *   so it can never jump the level;
     * - upward steps are rate-limited to one per 120 ms.
     */
    private const val STEP_COUNT = 30
    @Volatile private var lastUpStepAt = 0L

    val ceiling: Float get() = Prefs.directCeiling.coerceIn(0.3f, 1f)

    /** Moves the DAC's own volume from a direct user drag on the deck's volume control; clamped to the ceiling. */
    fun setVolumeFraction(f: Float) {
        if (!hasVolume) {
            if (_ui.value.open) notice.value = "Use the DAC's own buttons"
            return
        }
        val lim = ceiling
        if (f > lim + 0.001f && _ui.value.volume < lim + 0.001f) {
            notice.value = "Volume ceiling reached. You can raise it in the output panel."
        }
        // A single drag event may raise the level by at most three steps; a real drag still moves smoothly.
        val cur = _ui.value.volume
        val capped = if (f > cur) minOf(f, cur + 3f / STEP_COUNT) else f
        val raw = rawFor(capped.coerceIn(0f, lim))
        volTarget = raw
        updateUi { it.copy(volume = fractionFor(raw)) }
        control.post {
            val t = volTarget
            if (t >= 0) {
                volTarget = -1
                synchronized(lock) { applyVolumeRaw(t) }
            }
        }
    }

    /** One step up or down from the DAC's actual level. Used by the volume keys and system volume requests. */
    fun stepVolume(dir: Int) {
        if (!hasVolume) {
            if (_ui.value.open) notice.value = "Use the DAC's own buttons"
            return
        }
        if (dir == 0) return
        val now = SystemClock.elapsedRealtime()
        if (dir > 0) {
            if (now - lastUpStepAt < 120L) return
            lastUpStepAt = now
        }
        control.post {
            synchronized(lock) {
                val c = ctrl ?: return@synchronized
                if (volChannels.isEmpty()) return@synchronized
                // Read the real level first: the DAC's own buttons may have moved it.
                val actual = c.getVolume(volUnit, volChannels.first()) ?: volRaw
                volRaw = actual
                val cur = fractionFor(actual)
                val lim = ceiling
                val step = 1f / STEP_COUNT
                var target = if (dir > 0) {
                    // Never more than one step above the current level, and never above the ceiling.
                    minOf(cur + step, lim)
                } else {
                    (cur - step).coerceAtLeast(0f)
                }
                if (dir > 0 && cur >= lim - 0.0005f) {
                    target = cur
                    main.post { notice.value = "Volume ceiling reached. You can raise it in the output panel." }
                }
                val raw = rawFor(target)
                // An upward step may never raise the level by more than about 2.5 dB.
                val safeRaw = if (dir > 0) minOf(raw, actual + 640) else raw
                if (safeRaw != actual) applyVolumeRaw(safeRaw.coerceIn(volMin, volMax))
                else main.post { updateUi { u -> u.copy(volume = fractionFor(actual), volumeDb = actual / 256f) } }
            }
        }
    }

    /** A system request for an absolute level is honoured only as a single step in its direction. */
    fun requestSystemVolume(steps: Int, maxSteps: Int) {
        val wanted = steps.toFloat() / maxSteps.coerceAtLeast(1)
        val cur = _ui.value.volume
        when {
            wanted > cur + 0.001f -> stepVolume(1)
            wanted < cur - 0.001f -> stepVolume(-1)
        }
    }

    /** Sets the user's volume ceiling and pulls the DAC down to it if it is currently louder. */
    fun setCeiling(f: Float) {
        Prefs.directCeiling = f.coerceIn(0.3f, 1f)
        if (hasVolume && _ui.value.volume > ceiling + 0.001f) setVolumeFraction(ceiling)
    }

    // ---------------------------------------------------------------- Status

    private fun updateUi(t: (DirectUi) -> DirectUi) {
        _ui.value = t(_ui.value)
    }

    fun addError(msg: String) {
        synchronized(lastErrors) {
            lastErrors += "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $msg"
            while (lastErrors.size > 12) lastErrors.removeAt(0)
        }
    }

    /** Counters for the report and the output panel. */
    fun counters(): LongArray = synchronized(lock) {
        if (handle != 0L) UsbNative.nativeStats(handle, stats)
        stats.copyOf()
    }

    fun rateRanges(): String = rateRangesText

    /** "FLAC 24-bit · 96 kHz  →  Dawn Pro 2 · 24-bit · 96 kHz · untouched", only from read-back values. */
    fun signalLine(track: TrackFormat?): String {
        val u = _ui.value
        val f = u.format
        val name = u.deviceName ?: "DAC"
        val left = track?.pathLabel() ?: "Nothing playing"
        if (!u.open) return "$left  →  Android mixer · may resample"
        if (f == null || u.verifiedRate == null) return "$left  →  $name · Direct, waiting for a track"
        val untouched = u.streaming && (track?.sampleRate == null || track.sampleRate == u.verifiedRate) && f.alt.bits >= f.srcBits
        val slot = if (f.alt.subslot * 8 != f.alt.bits) " in ${f.alt.subslot * 8}-bit slot" else ""
        return "$left  →  $name · ${f.alt.bits}-bit$slot · ${khz(u.verifiedRate)}" +
            (if (untouched) " · untouched" else if (u.streaming) "" else " · idle") +
            (if (!u.rateVerified) " (rate not read back)" else "")
    }

    // ---------------------------------------------------------------- Wake lock

    private fun acquireWake() {
        val wl = wakeLock ?: run {
            val pm = app.getSystemService(PowerManager::class.java) ?: return
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Ondelune:direct").also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
        }
        if (!wl.isHeld) wl.acquire(6 * 60 * 60 * 1000L)
    }

    private fun releaseWake() {
        val wl = wakeLock ?: return
        if (wl.isHeld) runCatching { wl.release() }
    }

    fun errnoName(rc: Int): String = when (rc) {
        -19 -> "device disconnected"
        -32 -> "endpoint stalled"
        -71 -> "protocol error"
        -110 -> "timeout"
        -108 -> "shut down"
        -75 -> "overflow"
        -5 -> "I/O error"
        else -> "error $rc"
    }
}
