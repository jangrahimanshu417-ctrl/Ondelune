// Ondelune HQ resampler for the Studio path (phone speaker, Bluetooth, wired and USB through Android).
//
// A rational polyphase resampler: up by L, low-pass, down by M, with L/M = outRate/inRate in lowest
// terms (44.1 kHz -> 48 kHz is 160/147). The prototype low-pass is a Kaiser-windowed sinc designed at
// L * inRate:
//   - passband edge 0.91 x the lower Nyquist, stopband edge at the lower Nyquist itself, so nothing
//     above the lower rate's Nyquist folds back or images through;
//   - Kaiser beta for 130 dB (the measured stopband is >= 120 dB, see v04/rs_test);
//   - symmetric (linear phase) with an odd length N = 2 * D * M + 1, so its group delay is exactly D
//     output frames. The first D outputs after a reset are discarded and drain() supplies the last D,
//     so the output covers exactly the same time span as the input: frame n of the output is the
//     input at time n * M / L, and N input frames always give ceil(N * L / M) output frames;
//   - normalised so the coefficients sum to L (unity gain at DC).
// Coefficients are double, samples float in and out, every dot product accumulates in double.
// After create() nothing allocates: process() and drain() work in preallocated buffers.

#include <cmath>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#ifndef ONDELUNE_NO_JNI
#include <jni.h>
#endif

namespace ondelune_rs {

constexpr double kPi = 3.14159265358979323846;
constexpr double kDesignAttenuationDb = 130.0;
constexpr double kPassFraction = 0.91;
constexpr int kMaxL = 8192;
constexpr int kMaxM = 65536;
constexpr int64_t kMaxCoefficients = 4000000;
constexpr int kMaxChannels = 8;

int64_t gcd64(int64_t a, int64_t b) {
    while (b != 0) {
        int64_t t = a % b;
        a = b;
        b = t;
    }
    return a;
}

// Zeroth-order modified Bessel function of the first kind, by its power series.
double besselI0(double x) {
    double sum = 1.0;
    double term = 1.0;
    const double q = x * x * 0.25;
    for (int k = 1; k < 500; k++) {
        term *= q / (static_cast<double>(k) * static_cast<double>(k));
        sum += term;
        if (term < sum * 1e-18) break;
    }
    return sum;
}

// A plain struct (allocated zeroed with calloc in create()).
struct Resampler {
    int L;
    int M;
    int T;         // taps per phase
    int D;         // group delay in output frames
    int ch;
    int maxIn;     // most input frames per process() call
    int histCap;   // samples per channel in hist
    double* coef;  // L x T, phase-major; within a phase, oldest input sample first
    float* hist;   // ch x histCap, planar
    float* zeros;  // maxIn x ch, for drain()
    int fill;      // valid samples per channel in hist
    int64_t j;     // hist index of the newest input sample the next output uses
    int p;         // polyphase index of the next output
    int64_t fed;   // input frames since reset
    int64_t raw;   // outputs computed since reset, including the D discarded ones
};

void destroy(Resampler* r) {
    if (r == nullptr) return;
    free(r->coef);
    free(r->hist);
    free(r->zeros);
    free(r);
}

void reset(Resampler* r) {
    if (r->hist != nullptr) memset(r->hist, 0, sizeof(float) * static_cast<size_t>(r->histCap) * static_cast<size_t>(r->ch));
    r->fill = r->T - 1;
    r->j = r->T - 1;
    r->p = 0;
    r->fed = 0;
    r->raw = 0;
}

// Returns nullptr when the ratio or the channel count is out of range or memory is short.
Resampler* create(int inRate, int outRate, int channels, int maxIn) {
    if (inRate <= 0 || outRate <= 0 || channels < 1 || channels > kMaxChannels || maxIn < 1 || maxIn > 1 << 20) return nullptr;
    const int64_t g = gcd64(inRate, outRate);
    const int64_t L = outRate / g;
    const int64_t M = inRate / g;
    if (L > kMaxL || M > kMaxM) return nullptr;

    const double lowRate = static_cast<double>(inRate < outRate ? inRate : outRate);
    const double pass = kPassFraction * lowRate * 0.5;
    const double stop = lowRate * 0.5;
    const double fc = 0.5 * (pass + stop);
    const double F = static_cast<double>(L) * static_cast<double>(inRate);  // prototype rate
    const double dw = 2.0 * kPi * (stop - pass) / F;
    const double A = kDesignAttenuationDb;
    const double beta = 0.1102 * (A - 8.7);
    const int64_t n0 = static_cast<int64_t>(ceil((A - 7.95) / (2.285 * dw))) + 1;
    // Odd, symmetric, with an integer group delay of D output frames: N = 2 * D * M + 1.
    const int64_t D = (n0 - 1 + 2 * M - 1) / (2 * M);
    const int64_t N = 2 * D * M + 1;
    const int64_t T = (N + L - 1) / L;
    if (D < 1 || D > (1 << 20) || L * T > kMaxCoefficients) return nullptr;

    Resampler* r = static_cast<Resampler*>(calloc(1, sizeof(Resampler)));
    if (r == nullptr) return nullptr;
    r->L = static_cast<int>(L);
    r->M = static_cast<int>(M);
    r->T = static_cast<int>(T);
    r->D = static_cast<int>(D);
    r->ch = channels;
    r->maxIn = maxIn;
    r->histCap = r->T - 1 + maxIn;
    r->coef = static_cast<double*>(calloc(static_cast<size_t>(L * T), sizeof(double)));
    r->hist = static_cast<float*>(calloc(static_cast<size_t>(r->histCap) * static_cast<size_t>(channels), sizeof(float)));
    r->zeros = static_cast<float*>(calloc(static_cast<size_t>(maxIn) * static_cast<size_t>(channels), sizeof(float)));
    double* proto = static_cast<double*>(calloc(static_cast<size_t>(L * T), sizeof(double)));
    if (r->coef == nullptr || r->hist == nullptr || r->zeros == nullptr || proto == nullptr) {
        free(proto);
        destroy(r);
        return nullptr;
    }

    // Prototype: h[n] = L * 2fc/F * sinc(2fc/F * (n - c)) * kaiser(n), n = 0..N-1, centre c = D * M.
    const double c = static_cast<double>(D * M);
    const double i0beta = besselI0(beta);
    const double wc = 2.0 * kPi * fc / F;
    double sum = 0.0;
    for (int64_t n = 0; n < N; n++) {
        const double x = static_cast<double>(n) - c;
        const double s = (n == D * M) ? wc / kPi : sin(wc * x) / (kPi * x);
        const double u = x / c;
        const double arg = 1.0 - u * u;
        const double w = besselI0(beta * sqrt(arg > 0.0 ? arg : 0.0)) / i0beta;
        proto[n] = s * w;
        sum += proto[n];
    }
    const double scale = static_cast<double>(L) / sum;
    for (int64_t n = 0; n < N; n++) proto[n] *= scale;

    // Phase p, tap k (k = 0 is the newest input sample) is proto[p + k * L]; store oldest first.
    for (int64_t ph = 0; ph < L; ph++) {
        double* dst = r->coef + ph * T;
        for (int64_t k = 0; k < T; k++) {
            const int64_t idx = ph + k * L;
            dst[T - 1 - k] = idx < N ? proto[idx] : 0.0;
        }
    }
    free(proto);
    reset(r);
    return r;
}

// One output sample of one channel: the dot product of a phase with the T newest-ending inputs.
inline float dot(const double* c, const float* x, int T) {
    double a0 = 0.0, a1 = 0.0, a2 = 0.0, a3 = 0.0;
    int k = 0;
    for (; k + 4 <= T; k += 4) {
        a0 += c[k] * static_cast<double>(x[k]);
        a1 += c[k + 1] * static_cast<double>(x[k + 1]);
        a2 += c[k + 2] * static_cast<double>(x[k + 2]);
        a3 += c[k + 3] * static_cast<double>(x[k + 3]);
    }
    for (; k < T; k++) a0 += c[k] * static_cast<double>(x[k]);
    return static_cast<float>((a0 + a1) + (a2 + a3));
}

// Appends n interleaved frames (non-finite samples become 0), then computes outputs while their newest
// input exists, at most `limit` raw outputs. Returns the frames written to out (discarded ones excluded).
int run(Resampler* r, const float* in, int n, float* out, int64_t limit) {
    const int ch = r->ch;
    const int T = r->T;
    for (int c = 0; c < ch; c++) {
        float* h = r->hist + static_cast<size_t>(c) * static_cast<size_t>(r->histCap) + r->fill;
        const float* src = in + c;
        for (int i = 0; i < n; i++) {
            const float v = src[static_cast<size_t>(i) * static_cast<size_t>(ch)];
            h[i] = std::isfinite(v) ? v : 0.0f;
        }
    }
    r->fill += n;
    r->fed += n;

    int written = 0;
    while (r->j < r->fill && limit > 0) {
        if (r->raw >= r->D) {
            const double* cp = r->coef + static_cast<size_t>(r->p) * static_cast<size_t>(T);
            const int64_t start = r->j - (T - 1);
            for (int c = 0; c < ch; c++) {
                const float* x = r->hist + static_cast<size_t>(c) * static_cast<size_t>(r->histCap) + start;
                out[static_cast<size_t>(written) * static_cast<size_t>(ch) + c] = dot(cp, x, T);
            }
            written++;
        }
        r->raw++;
        limit--;
        r->p += r->M;
        r->j += r->p / r->L;
        r->p %= r->L;
    }

    // Keep the T - 1 newest samples at the front.
    const int keep = T - 1;
    const int drop = r->fill - keep;
    if (drop > 0) {
        for (int c = 0; c < ch; c++) {
            float* h = r->hist + static_cast<size_t>(c) * static_cast<size_t>(r->histCap);
            memmove(h, h + drop, sizeof(float) * static_cast<size_t>(keep));
        }
        r->fill = keep;
        r->j -= drop;
    }
    return written;
}

// Upper bound of the frames process() writes for n input frames.
int maxOutFor(const Resampler* r, int n) {
    return static_cast<int>((static_cast<int64_t>(n) * r->L + r->M - 1) / r->M) + 2;
}

// Returns the output frames, or -1 when n or outCap is out of range (nothing is consumed then).
int process(Resampler* r, const float* in, int n, float* out, int outCap) {
    if (n < 0 || n > r->maxIn) return -1;
    if (n == 0) return 0;
    if (outCap < maxOutFor(r, n)) return -1;
    return run(r, in, n, out, INT64_MAX);
}

// The last D outputs, computed from zero padding; then the state is reset. -1 if outCap < D + 2.
int drain(Resampler* r, float* out, int outCap) {
    if (outCap < r->D + 2) return -1;
    if (r->fed == 0) {
        reset(r);
        return 0;
    }
    // Exactly ceil(fed * L / M) frames in total after the D discarded ones.
    const int64_t target = r->D + (r->fed * r->L + r->M - 1) / r->M;
    int written = 0;
    while (r->raw < target) {
        int64_t need = target - r->raw;
        // Each zero frame yields about L / M outputs; never overshoot the target.
        int64_t zerosNeeded = (need * r->M) / r->L + 1;
        int n = zerosNeeded > r->maxIn ? r->maxIn : static_cast<int>(zerosNeeded);
        // At most D frames remain after the real input, so out (>= D + 2 frames) always has room.
        written += run(r, r->zeros, n, out + static_cast<size_t>(written) * static_cast<size_t>(r->ch), need);
    }
    reset(r);
    return written;
}

}  // namespace ondelune_rs

#ifndef ONDELUNE_NO_JNI

namespace {

ondelune_rs::Resampler* asRs(jlong h) {
    return reinterpret_cast<ondelune_rs::Resampler*>(static_cast<intptr_t>(h));
}

float* floatsOf(JNIEnv* env, jobject buffer, int64_t needFloats) {
    if (buffer == nullptr) return nullptr;
    void* p = env->GetDirectBufferAddress(buffer);
    const jlong cap = env->GetDirectBufferCapacity(buffer);
    if (p == nullptr || cap < 0 || static_cast<int64_t>(cap) < needFloats * static_cast<int64_t>(sizeof(float))) return nullptr;
    return static_cast<float*>(p);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_ondelune_player_audio_StudioNative_nativeRsCreate(JNIEnv*, jclass, jint inRate, jint outRate, jint channels, jint maxIn) {
    return static_cast<jlong>(reinterpret_cast<intptr_t>(ondelune_rs::create(inRate, outRate, channels, maxIn)));
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_StudioNative_nativeRsDestroy(JNIEnv*, jclass, jlong h) {
    ondelune_rs::destroy(asRs(h));
}

JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_StudioNative_nativeRsReset(JNIEnv*, jclass, jlong h) {
    ondelune_rs::Resampler* r = asRs(h);
    if (r != nullptr) ondelune_rs::reset(r);
}

JNIEXPORT jint JNICALL
Java_com_ondelune_player_audio_StudioNative_nativeRsProcess(JNIEnv* env, jclass, jlong h, jobject in, jint inFrames,
                                                             jobject out, jint outCap) {
    ondelune_rs::Resampler* r = asRs(h);
    if (r == nullptr || inFrames < 0 || outCap < 0) return -1;
    const float* src = floatsOf(env, in, static_cast<int64_t>(inFrames) * r->ch);
    float* dst = floatsOf(env, out, static_cast<int64_t>(outCap) * r->ch);
    if (src == nullptr || dst == nullptr) return -1;
    return ondelune_rs::process(r, src, inFrames, dst, outCap);
}

JNIEXPORT jint JNICALL
Java_com_ondelune_player_audio_StudioNative_nativeRsDrain(JNIEnv* env, jclass, jlong h, jobject out, jint outCap) {
    ondelune_rs::Resampler* r = asRs(h);
    if (r == nullptr || outCap < 0) return -1;
    float* dst = floatsOf(env, out, static_cast<int64_t>(outCap) * r->ch);
    if (dst == nullptr) return -1;
    return ondelune_rs::drain(r, dst, outCap);
}

// out: L, M, taps per phase, delay in output frames, channels.
JNIEXPORT void JNICALL
Java_com_ondelune_player_audio_StudioNative_nativeRsInfo(JNIEnv* env, jclass, jlong h, jintArray out) {
    ondelune_rs::Resampler* r = asRs(h);
    if (r == nullptr || out == nullptr || env->GetArrayLength(out) < 5) return;
    const jint v[5] = {r->L, r->M, r->T, r->D, r->ch};
    env->SetIntArrayRegion(out, 0, 5, v);
}

}  // extern "C"

#endif  // ONDELUNE_NO_JNI
