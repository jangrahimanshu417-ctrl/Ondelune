// Ondelune Direct: isochronous USB audio streaming over Linux usbdevfs.
//
// Kotlin opens the device through UsbManager, claims the audio interfaces, sets the clock and the
// alternate setting, then hands the file descriptor here. This file only moves bytes: it never
// changes a sample. Kotlin packs every sample into the exact format the alt setting declares and
// writes it into a lock-free single-producer/single-consumer ring. The streaming thread fills
// isochronous OUT URBs from the ring, sized per (micro)frame from the nominal rate or from the
// device's feedback endpoint, and sends zeros whenever there is nothing to play.

#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/types.h>
#include <poll.h>
#include <errno.h>
#include <unistd.h>
#include <string.h>
#include <stdlib.h>
#include <stdint.h>
#include <atomic>
#include <android/log.h>

#define LOG_TAG "OndeluneDirect"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

#ifndef USBDEVFS_GET_SPEED
#define USBDEVFS_GET_SPEED _IO('U', 31)
#endif

namespace {

constexpr int kMaxOutUrbs = 16;
constexpr int kFbUrbs = 4;
constexpr int kMaxPacketsPerUrb = 64;
constexpr int kMaxConsecutivePacketErrorUrbs = 24;

struct Urb {
    usbdevfs_urb* urb = nullptr;
    uint8_t* buf = nullptr;
    int bufSize = 0;
    bool feedback = false;
    bool submitted = false;
    uint32_t ringFrames = 0;
    uint32_t gen = 0;
};

struct Engine {
    int fd = -1;
    uint8_t ep = 0;
    int maxPacket = 0;
    uint8_t fbEp = 0;
    int fbMaxPacket = 0;
    bool highSpeed = false;
    int dataIntervalLog = 0;
    int rate = 0;
    int frameBytes = 0;

    uint32_t freqn = 0;              // nominal frames per (micro)frame, Q16.16
    std::atomic<uint32_t> freqm{0};  // current frames per (micro)frame, Q16.16
    uint32_t phase = 0;
    int fbShift = 0;
    bool fbShiftKnown = false;
    bool fbValid = false;

    int packetsPerUrb = 0;
    int numUrbs = 0;
    int maxFramesPerPacket = 0;
    int primePackets = 0;
    int primeLeft = 0;
    int packetErrorRun = 0;

    Urb out[kMaxOutUrbs];
    Urb fb[kFbUrbs];
    int numFb = 0;

    // Ring of whole frames, in the DAC's exact byte format.
    uint8_t* ring = nullptr;
    uint64_t capFrames = 0;
    std::atomic<uint64_t> writePos{0};
    std::atomic<uint64_t> readPos{0};
    std::atomic<uint64_t> flushPos{0};
    std::atomic<uint32_t> flushGen{0};
    uint32_t appliedGen = 0;
    bool hasData = false;

    std::atomic<int64_t> inFlight{0};
    std::atomic<uint64_t> played{0};

    std::atomic<bool> stop{false};
    std::atomic<bool> paused{true};
    std::atomic<bool> eos{false};
    std::atomic<bool> running{false};

    std::atomic<uint64_t> underruns{0};
    std::atomic<uint64_t> urbErrors{0};
    std::atomic<uint64_t> packetErrors{0};
    std::atomic<uint64_t> fbAccepted{0};
    std::atomic<uint64_t> fbRejected{0};
    std::atomic<uint32_t> fbMin{0};
    std::atomic<uint32_t> fbMax{0};
    std::atomic<uint32_t> fbLast{0};
    std::atomic<int> lastError{0};
};

uint32_t nominalQ16(int rate, bool highSpeed) {
    // Frames per frame (full speed, 1 ms) or per microframe (high speed, 125 us), in 16.16.
    // Full speed: rate / 1000 * 65536 = (rate << 13) / 125. High speed: rate / 8000 * 65536 = (rate << 10) / 125.
    uint64_t r = static_cast<uint64_t>(rate);
    return highSpeed ? static_cast<uint32_t>(((r << 10) + 62) / 125) : static_cast<uint32_t>(((r << 13) + 62) / 125);
}

void freeUrb(Urb& u) {
    free(u.urb);
    free(u.buf);
    u.urb = nullptr;
    u.buf = nullptr;
}

bool allocUrb(Urb& u, int packets, int bufSize, bool feedback) {
    size_t sz = sizeof(usbdevfs_urb) + static_cast<size_t>(packets) * sizeof(usbdevfs_iso_packet_desc);
    u.urb = static_cast<usbdevfs_urb*>(calloc(1, sz));
    u.buf = static_cast<uint8_t*>(calloc(1, static_cast<size_t>(bufSize)));
    u.bufSize = bufSize;
    u.feedback = feedback;
    return u.urb != nullptr && u.buf != nullptr;
}

void destroyEngine(Engine* e) {
    if (e == nullptr) return;
    for (int i = 0; i < kMaxOutUrbs; i++) freeUrb(e->out[i]);
    for (int i = 0; i < kFbUrbs; i++) freeUrb(e->fb[i]);
    free(e->ring);
    delete e;
}

void applyFlushIfAny(Engine* e) {
    uint32_t g = e->flushGen.load(std::memory_order_acquire);
    if (g == e->appliedGen) return;
    uint64_t fp = e->flushPos.load(std::memory_order_acquire);
    uint64_t r = e->readPos.load(std::memory_order_relaxed);
    if (fp > r) e->readPos.store(fp, std::memory_order_release);
    e->appliedGen = g;
    e->hasData = false;
}

uint32_t nextPacketFrames(Engine* e) {
    uint32_t f = e->fbValid ? e->freqm.load(std::memory_order_relaxed) : e->freqn;
    e->phase = (e->phase & 0xFFFFu) + (f << e->dataIntervalLog);
    uint32_t frames = e->phase >> 16;
    if (frames > static_cast<uint32_t>(e->maxFramesPerPacket)) frames = static_cast<uint32_t>(e->maxFramesPerPacket);
    return frames;
}

// Fills one OUT URB with whole packets. Every byte is either a frame from the ring or zero.
void fillOut(Engine* e, Urb& u) {
    applyFlushIfAny(e);
    usbdevfs_urb* urb = u.urb;
    const int fbytes = e->frameBytes;
    const bool silent = e->paused.load(std::memory_order_acquire);
    const bool atEnd = e->eos.load(std::memory_order_acquire);
    uint64_t r = e->readPos.load(std::memory_order_relaxed);
    const uint64_t w = e->writePos.load(std::memory_order_acquire);
    uint32_t taken = 0;
    bool shortfall = false;
    int offset = 0;
    for (int i = 0; i < e->packetsPerUrb; i++) {
        const uint32_t frames = nextPacketFrames(e);
        const int bytes = static_cast<int>(frames) * fbytes;
        uint8_t* p = u.buf + offset;
        if (e->primeLeft > 0 || silent) {
            if (e->primeLeft > 0) e->primeLeft--;
            memset(p, 0, static_cast<size_t>(bytes));
        } else {
            uint64_t avail = w - r;
            uint32_t take = avail < frames ? static_cast<uint32_t>(avail) : frames;
            uint32_t done = 0;
            while (done < take) {
                uint64_t idx = (r + done) % e->capFrames;
                uint64_t run = e->capFrames - idx;
                uint32_t n = static_cast<uint32_t>(run < (take - done) ? run : (take - done));
                memcpy(p + done * fbytes, e->ring + idx * fbytes, static_cast<size_t>(n) * fbytes);
                done += n;
            }
            r += take;
            taken += take;
            if (take < frames) {
                memset(p + take * fbytes, 0, static_cast<size_t>(frames - take) * fbytes);
                shortfall = true;
            }
        }
        urb->iso_frame_desc[i].length = static_cast<unsigned int>(bytes);
        urb->iso_frame_desc[i].actual_length = 0;
        urb->iso_frame_desc[i].status = 0;
        offset += bytes;
    }
    if (taken > 0) {
        e->readPos.store(r, std::memory_order_release);
        e->hasData = true;
    }
    if (shortfall && e->hasData && !atEnd && !silent) e->underruns.fetch_add(1, std::memory_order_relaxed);
    if (atEnd && r == w) e->hasData = false;

    urb->type = USBDEVFS_URB_TYPE_ISO;
    urb->endpoint = e->ep;
    urb->status = 0;
    urb->flags = USBDEVFS_URB_ISO_ASAP;
    urb->buffer = u.buf;
    urb->buffer_length = offset;
    urb->actual_length = 0;
    urb->start_frame = 0;
    urb->number_of_packets = e->packetsPerUrb;
    urb->error_count = 0;
    urb->signr = 0;
    urb->usercontext = &u;
    u.ringFrames = taken;
    u.gen = e->appliedGen;
    e->inFlight.fetch_add(taken, std::memory_order_acq_rel);
}

void prepareFb(Engine* e, Urb& u) {
    usbdevfs_urb* urb = u.urb;
    memset(u.buf, 0, static_cast<size_t>(u.bufSize));
    urb->type = USBDEVFS_URB_TYPE_ISO;
    urb->endpoint = e->fbEp;
    urb->status = 0;
    urb->flags = USBDEVFS_URB_ISO_ASAP;
    urb->buffer = u.buf;
    urb->buffer_length = e->fbMaxPacket;
    urb->actual_length = 0;
    urb->start_frame = 0;
    urb->number_of_packets = 1;
    urb->error_count = 0;
    urb->signr = 0;
    urb->usercontext = &u;
    urb->iso_frame_desc[0].length = static_cast<unsigned int>(e->fbMaxPacket);
    urb->iso_frame_desc[0].actual_length = 0;
    urb->iso_frame_desc[0].status = 0;
}

// Explicit feedback: 10.14 in 3 bytes (full speed) or 16.16 in 4 bytes (high speed). Some devices use
// other alignments, so the first plausible value decides the shift, as the Linux driver does.
void handleFeedback(Engine* e, Urb& u) {
    usbdevfs_urb* urb = u.urb;
    if (urb->status != 0) return;
    unsigned int len = urb->iso_frame_desc[0].actual_length;
    if (urb->iso_frame_desc[0].status != 0 || len < 3) return;
    const uint8_t* b = u.buf;
    uint32_t raw = static_cast<uint32_t>(b[0]) | (static_cast<uint32_t>(b[1]) << 8) | (static_cast<uint32_t>(b[2]) << 16);
    if (len >= 4) raw |= static_cast<uint32_t>(b[3]) << 24;
    if (raw == 0) return;
    const uint32_t n = e->freqn;
    if (!e->fbShiftKnown) {
        uint64_t f = raw;
        int shift = 0;
        while (f < n - n / 4 && shift < 8) { f <<= 1; shift++; }
        while (f > n + n / 2 && shift > -8) { f >>= 1; shift--; }
        if (f < n - n / 4 || f > n + n / 2) {
            e->fbRejected.fetch_add(1, std::memory_order_relaxed);
            return;
        }
        e->fbShift = shift;
        e->fbShiftKnown = true;
    }
    uint64_t f = e->fbShift >= 0 ? (static_cast<uint64_t>(raw) << e->fbShift) : (static_cast<uint64_t>(raw) >> (-e->fbShift));
    // Accept only values near the nominal rate; anything else is ignored, never applied.
    if (f < n - n / 8 || f > n + n / 8) {
        e->fbRejected.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    uint32_t v = static_cast<uint32_t>(f);
    e->freqm.store(v, std::memory_order_relaxed);
    e->fbValid = true;
    e->fbLast.store(v, std::memory_order_relaxed);
    uint32_t mn = e->fbMin.load(std::memory_order_relaxed);
    if (mn == 0 || v < mn) e->fbMin.store(v, std::memory_order_relaxed);
    if (v > e->fbMax.load(std::memory_order_relaxed)) e->fbMax.store(v, std::memory_order_relaxed);
    e->fbAccepted.fetch_add(1, std::memory_order_relaxed);
}

int submit(Engine* e, Urb& u) {
    if (ioctl(e->fd, USBDEVFS_SUBMITURB, u.urb) < 0) return -errno;
    u.submitted = true;
    return 0;
}

void teardown(Engine* e) {
    for (int i = 0; i < e->numUrbs; i++) {
        if (e->out[i].submitted) ioctl(e->fd, USBDEVFS_DISCARDURB, e->out[i].urb);
    }
    for (int i = 0; i < e->numFb; i++) {
        if (e->fb[i].submitted) ioctl(e->fd, USBDEVFS_DISCARDURB, e->fb[i].urb);
    }
    // Reap everything that was discarded so no URB still points at our buffers.
    for (int tries = 0; tries < 40; tries++) {
        bool any = false;
        for (int i = 0; i < e->numUrbs; i++) any = any || e->out[i].submitted;
        for (int i = 0; i < e->numFb; i++) any = any || e->fb[i].submitted;
        if (!any) break;
        pollfd pfd{e->fd, static_cast<short>(POLLOUT | POLLWRNORM), 0};
        poll(&pfd, 1, 10);
        for (;;) {
            usbdevfs_urb* done = nullptr;
            if (ioctl(e->fd, USBDEVFS_REAPURBNDELAY, &done) < 0) {
                if (errno == EAGAIN) break;
                // The device is gone: the kernel has already given the URBs back.
                for (int i = 0; i < e->numUrbs; i++) e->out[i].submitted = false;
                for (int i = 0; i < e->numFb; i++) e->fb[i].submitted = false;
                break;
            }
            if (done == nullptr) continue;
            Urb* u = static_cast<Urb*>(done->usercontext);
            if (u == nullptr) continue;
            u->submitted = false;
            if (!u->feedback) e->inFlight.fetch_sub(u->ringFrames, std::memory_order_acq_rel);
        }
    }
    for (int i = 0; i < e->numUrbs; i++) {
        if (e->out[i].submitted) {
            e->inFlight.fetch_sub(e->out[i].ringFrames, std::memory_order_acq_rel);
            e->out[i].submitted = false;
        }
    }
    e->inFlight.store(0, std::memory_order_release);
}

int runLoop(Engine* e) {
    // Best effort; Kotlin has already raised this thread to THREAD_PRIORITY_URGENT_AUDIO.
    setpriority(PRIO_PROCESS, 0, -19);
    e->running.store(true, std::memory_order_release);
    e->phase = 0;
    e->fbValid = false;
    e->fbShiftKnown = false;
    e->packetErrorRun = 0;
    e->primeLeft = e->primePackets;
    e->freqm.store(e->freqn, std::memory_order_relaxed);
    applyFlushIfAny(e);

    int err = 0;
    for (int i = 0; i < e->numFb && err == 0; i++) {
        prepareFb(e, e->fb[i]);
        err = submit(e, e->fb[i]);
    }
    if (err != 0) {
        // A device that refuses feedback URBs still plays at the nominal rate.
        LOGW("feedback endpoint refused URBs (%d); using the nominal rate", err);
        err = 0;
    }
    for (int i = 0; i < e->numUrbs && err == 0; i++) {
        fillOut(e, e->out[i]);
        err = submit(e, e->out[i]);
        if (err != 0) e->inFlight.fetch_sub(e->out[i].ringFrames, std::memory_order_acq_rel);
    }

    while (err == 0 && !e->stop.load(std::memory_order_acquire)) {
        pollfd pfd{e->fd, static_cast<short>(POLLOUT | POLLWRNORM), 0};
        int pr = poll(&pfd, 1, 100);
        if (pr < 0) {
            if (errno == EINTR) continue;
            err = -errno;
            break;
        }
        if (pr == 0) continue;
        if (pfd.revents & (POLLERR | POLLHUP)) {
            err = -ENODEV;
            break;
        }
        for (;;) {
            usbdevfs_urb* done = nullptr;
            if (ioctl(e->fd, USBDEVFS_REAPURBNDELAY, &done) < 0) {
                if (errno == EAGAIN) break;
                err = -errno;
                break;
            }
            if (done == nullptr) continue;
            Urb* u = static_cast<Urb*>(done->usercontext);
            if (u == nullptr) continue;
            u->submitted = false;
            if (u->feedback) {
                handleFeedback(e, *u);
                if (e->stop.load(std::memory_order_acquire)) continue;
                prepareFb(e, *u);
                if (submit(e, *u) != 0) LOGW("feedback URB resubmit failed");
                continue;
            }
            e->inFlight.fetch_sub(u->ringFrames, std::memory_order_acq_rel);
            if (u->gen == e->appliedGen) e->played.fetch_add(u->ringFrames, std::memory_order_acq_rel);
            if (done->status != 0) {
                e->urbErrors.fetch_add(1, std::memory_order_relaxed);
                err = done->status < 0 ? done->status : -EIO;
                break;
            }
            int pe = 0;
            for (int i = 0; i < done->number_of_packets; i++) {
                if (done->iso_frame_desc[i].status != 0) pe++;
            }
            if (pe > 0) {
                e->packetErrors.fetch_add(static_cast<uint64_t>(pe), std::memory_order_relaxed);
                if (++e->packetErrorRun >= kMaxConsecutivePacketErrorUrbs) {
                    e->urbErrors.fetch_add(1, std::memory_order_relaxed);
                    err = -EPROTO;
                    break;
                }
            } else {
                e->packetErrorRun = 0;
            }
            if (e->stop.load(std::memory_order_acquire)) continue;
            fillOut(e, *u);
            int s = submit(e, *u);
            if (s != 0) {
                e->inFlight.fetch_sub(u->ringFrames, std::memory_order_acq_rel);
                e->urbErrors.fetch_add(1, std::memory_order_relaxed);
                err = s;
                break;
            }
        }
    }
    if (err != 0) {
        e->lastError.store(err, std::memory_order_release);
        LOGW("streaming stopped with error %d", err);
    }
    teardown(e);
    e->running.store(false, std::memory_order_release);
    return err;
}

inline Engine* asEngine(jlong h) { return reinterpret_cast<Engine*>(static_cast<intptr_t>(h)); }

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeCreate(JNIEnv*, jclass, jint fd, jint ep, jint maxPacket, jint fbEp,
                                                      jint fbMaxPacket, jboolean highSpeed, jint dataIntervalLog,
                                                      jint rate, jint frameBytes, jint ringMs, jint primeMs) {
    if (fd < 0 || rate <= 0 || frameBytes <= 0 || maxPacket < frameBytes) return 0;
    Engine* e = new Engine();
    e->fd = fd;
    e->ep = static_cast<uint8_t>(ep);
    e->maxPacket = maxPacket;
    e->fbEp = static_cast<uint8_t>(fbEp);
    e->fbMaxPacket = fbMaxPacket;
    e->highSpeed = highSpeed == JNI_TRUE;
    e->dataIntervalLog = e->highSpeed ? (dataIntervalLog < 0 ? 0 : (dataIntervalLog > 3 ? 3 : dataIntervalLog)) : 0;
    e->rate = rate;
    e->frameBytes = frameBytes;
    e->freqn = nominalQ16(rate, e->highSpeed);
    e->freqm.store(e->freqn);
    e->maxFramesPerPacket = maxPacket / frameBytes;

    const int packetsPerSec = e->highSpeed ? (8000 >> e->dataIntervalLog) : 1000;
    int ppu = (packetsPerSec * 3 + 1000) / 2000;  // about 1.5 ms of packets per URB
    if (ppu < 1) ppu = 1;
    if (ppu > kMaxPacketsPerUrb) ppu = kMaxPacketsPerUrb;
    e->packetsPerUrb = ppu;
    e->numUrbs = 8;  // 8 x ~1.5 ms = ~12 ms queued (16 ms at full speed)
    e->primePackets = (packetsPerSec * (primeMs < 0 ? 0 : primeMs)) / 1000;

    bool ok = true;
    for (int i = 0; i < e->numUrbs && ok; i++) ok = allocUrb(e->out[i], ppu, ppu * maxPacket, false);
    if (ok && e->fbEp != 0 && fbMaxPacket >= 3) {
        e->numFb = kFbUrbs;
        for (int i = 0; i < e->numFb && ok; i++) ok = allocUrb(e->fb[i], 1, fbMaxPacket, true);
    }
    int ms = ringMs < 100 ? 100 : ringMs;
    e->capFrames = static_cast<uint64_t>(rate) * static_cast<uint64_t>(ms) / 1000u;
    e->ring = static_cast<uint8_t*>(calloc(static_cast<size_t>(e->capFrames), static_cast<size_t>(frameBytes)));
    ok = ok && e->ring != nullptr;
    if (!ok) {
        destroyEngine(e);
        return 0;
    }
    LOGI("engine: rate %d, %d B/frame, %s, interval log %d, %d packets/URB x %d URBs, feedback ep 0x%02x",
         rate, frameBytes, e->highSpeed ? "high speed" : "full speed", e->dataIntervalLog, ppu, e->numUrbs, e->fbEp);
    return static_cast<jlong>(reinterpret_cast<intptr_t>(e));
}

JNIEXPORT jint JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeRun(JNIEnv*, jclass, jlong h) {
    Engine* e = asEngine(h);
    if (e == nullptr) return -EINVAL;
    e->stop.store(false, std::memory_order_release);
    return runLoop(e);
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeStop(JNIEnv*, jclass, jlong h) {
    Engine* e = asEngine(h);
    if (e != nullptr) e->stop.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeDestroy(JNIEnv*, jclass, jlong h) {
    destroyEngine(asEngine(h));
}

JNIEXPORT jint JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeWrite(JNIEnv* env, jclass, jlong h, jobject buffer, jint len) {
    Engine* e = asEngine(h);
    if (e == nullptr || buffer == nullptr || len <= 0) return 0;
    uint8_t* src = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (src == nullptr) return 0;
    const int fbytes = e->frameBytes;
    uint64_t frames = static_cast<uint64_t>(len / fbytes);
    const uint64_t w = e->writePos.load(std::memory_order_relaxed);
    const uint64_t r = e->readPos.load(std::memory_order_acquire);
    const uint64_t used = w - r;
    const uint64_t space = used >= e->capFrames ? 0 : e->capFrames - used;
    if (frames > space) frames = space;
    uint64_t done = 0;
    while (done < frames) {
        uint64_t idx = (w + done) % e->capFrames;
        uint64_t run = e->capFrames - idx;
        uint64_t n = run < (frames - done) ? run : (frames - done);
        memcpy(e->ring + idx * fbytes, src + done * fbytes, static_cast<size_t>(n * fbytes));
        done += n;
    }
    e->writePos.store(w + frames, std::memory_order_release);
    return static_cast<jint>(frames * fbytes);
}

JNIEXPORT jlong JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeFreeFrames(JNIEnv*, jclass, jlong h) {
    Engine* e = asEngine(h);
    if (e == nullptr) return 0;
    uint64_t used = e->writePos.load(std::memory_order_relaxed) - e->readPos.load(std::memory_order_acquire);
    return used >= e->capFrames ? 0 : static_cast<jlong>(e->capFrames - used);
}

JNIEXPORT jlong JNICALL
Java_com_ondelune_player_audio_UsbNative_nativePendingFrames(JNIEnv*, jclass, jlong h) {
    Engine* e = asEngine(h);
    if (e == nullptr) return 0;
    uint64_t ring = e->writePos.load(std::memory_order_relaxed) - e->readPos.load(std::memory_order_acquire);
    int64_t flight = e->inFlight.load(std::memory_order_acquire);
    return static_cast<jlong>(ring) + (flight > 0 ? flight : 0);
}

JNIEXPORT jlong JNICALL
Java_com_ondelune_player_audio_UsbNative_nativePlayedFrames(JNIEnv*, jclass, jlong h) {
    Engine* e = asEngine(h);
    return e == nullptr ? 0 : static_cast<jlong>(e->played.load(std::memory_order_acquire));
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeSetPaused(JNIEnv*, jclass, jlong h, jboolean paused) {
    Engine* e = asEngine(h);
    if (e != nullptr) e->paused.store(paused == JNI_TRUE, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeSetEndOfStream(JNIEnv*, jclass, jlong h, jboolean eos) {
    Engine* e = asEngine(h);
    if (e != nullptr) e->eos.store(eos == JNI_TRUE, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeFlush(JNIEnv*, jclass, jlong h) {
    Engine* e = asEngine(h);
    if (e == nullptr) return;
    uint64_t w = e->writePos.load(std::memory_order_relaxed);
    if (!e->running.load(std::memory_order_acquire)) {
        // No consumer is running (Kotlin serialises start/stop with this call), so drop directly.
        e->readPos.store(w, std::memory_order_release);
        e->flushPos.store(w, std::memory_order_release);
        e->appliedGen = e->flushGen.fetch_add(1, std::memory_order_acq_rel) + 1;
        e->hasData = false;
        return;
    }
    e->flushPos.store(w, std::memory_order_release);
    e->flushGen.fetch_add(1, std::memory_order_acq_rel);
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeStats(JNIEnv* env, jclass, jlong h, jlongArray out) {
    Engine* e = asEngine(h);
    if (e == nullptr || out == nullptr) return;
    if (env->GetArrayLength(out) < 13) return;
    jlong v[13];
    v[0] = static_cast<jlong>(e->underruns.load());
    v[1] = static_cast<jlong>(e->urbErrors.load());
    v[2] = static_cast<jlong>(e->packetErrors.load());
    v[3] = static_cast<jlong>(e->fbMin.load());
    v[4] = static_cast<jlong>(e->fbMax.load());
    v[5] = static_cast<jlong>(e->fbLast.load());
    v[6] = static_cast<jlong>(e->fbAccepted.load());
    v[7] = static_cast<jlong>(e->fbRejected.load());
    v[8] = static_cast<jlong>(e->lastError.load());
    v[9] = e->running.load() ? 1 : 0;
    v[10] = static_cast<jlong>(e->played.load());
    v[11] = static_cast<jlong>(e->freqn);
    v[12] = static_cast<jlong>(e->fbShift);
    env->SetLongArrayRegion(out, 0, 13, v);
}

JNIEXPORT jint JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeGetSpeed(JNIEnv*, jclass, jint fd) {
    int r = ioctl(fd, USBDEVFS_GET_SPEED);
    return r < 0 ? -errno : r;
}

JNIEXPORT jint JNICALL
Java_com_ondelune_player_audio_UsbNative_nativeReattach(JNIEnv*, jclass, jint fd, jint iface) {
    usbdevfs_ioctl cmd;
    memset(&cmd, 0, sizeof(cmd));
    cmd.ifno = iface;
    cmd.ioctl_code = USBDEVFS_CONNECT;
    cmd.data = nullptr;
    int r = ioctl(fd, USBDEVFS_IOCTL, &cmd);
    return r < 0 ? -errno : 0;
}

}  // extern "C"
