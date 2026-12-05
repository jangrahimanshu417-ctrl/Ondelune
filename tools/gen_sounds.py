#!/usr/bin/env python3
"""Generates Ondelune's small mechanical sounds and the music-box signature.

All files are 16-bit mono 44.1 kHz WAVs written to app/src/main/res/raw/.
Run from the repository root:  python3 tools/gen_sounds.py
"""
import os
import wave

import numpy as np

SR = 44100
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "raw")
rng = np.random.default_rng(417)


def t_axis(seconds):
    return np.arange(int(SR * seconds)) / SR


def lowpass(x, cutoff):
    a = np.exp(-2 * np.pi * cutoff / SR)
    y = np.zeros_like(x)
    acc = 0.0
    for i, v in enumerate(x):
        acc = (1 - a) * v + a * acc
        y[i] = acc
    return y


def highpass(x, cutoff):
    return x - lowpass(x, cutoff)


def bandpass(x, lo, hi):
    return lowpass(highpass(x, lo), hi)


def fade(x, ms_in=1.0, ms_out=8.0):
    n_in = max(1, int(SR * ms_in / 1000))
    n_out = max(1, int(SR * ms_out / 1000))
    x = x.copy()
    x[:n_in] *= np.linspace(0, 1, n_in)
    x[-n_out:] *= np.linspace(1, 0, n_out)
    return x


def write(name, x, peak=0.5):
    x = np.asarray(x, dtype=np.float64)
    m = np.max(np.abs(x)) or 1.0
    x = x / m * peak
    data = (np.clip(x, -1, 1) * 32767).astype("<i2")
    path = os.path.join(OUT, name + ".wav")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(data.tobytes())
    return path


def tick(freq, decay_ms, length=0.06, noise=0.4):
    t = t_axis(length)
    env = np.exp(-t / (decay_ms / 1000))
    tone = np.sin(2 * np.pi * freq * t)
    burst = rng.standard_normal(len(t)) * np.exp(-t / 0.002)
    return (tone * (1 - noise) + burst * noise) * env


# Per-set colour: (brightness multiplier, low-end weight, metallic ring, lowpass cutoff, level)
SETS = {
    "glass":  dict(bright=1.25, low=0.8, ring=0.15, cutoff=9000, level=0.42),
    "studio": dict(bright=1.0,  low=1.0, ring=0.0,  cutoff=7000, level=0.45),
    "wood":   dict(bright=0.7,  low=1.2, ring=0.0,  cutoff=3500, level=0.48),
    "club":   dict(bright=0.95, low=1.6, ring=0.0,  cutoff=6000, level=0.5),
    "brass":  dict(bright=0.9,  low=1.0, ring=0.45, cutoff=6500, level=0.44),
}


def ring(length, base, amount):
    if amount <= 0:
        return np.zeros(int(SR * length))
    t = t_axis(length)
    partials = [1.0, 2.76, 5.40, 8.93]
    s = sum(np.sin(2 * np.pi * base * p * t) / (k + 1) for k, p in enumerate(partials))
    return s * np.exp(-t / 0.09) * amount


def make_set(name, c):
    b = c["bright"]

    # Needle drop: a soft thump plus a short crackle
    t = t_axis(0.42)
    thump = np.sin(2 * np.pi * (55 + 25 * np.exp(-t / 0.03)) * t) * np.exp(-t / 0.07) * c["low"]
    crackle = np.zeros_like(t)
    for _ in range(int(26 * b)):
        i = rng.integers(int(0.01 * SR), int(0.34 * SR))
        crackle[i] += rng.uniform(-1, 1) * np.exp(-(i / SR - 0.01) / 0.18)
    crackle = bandpass(crackle, 900 * b, min(c["cutoff"], 9000))
    hiss = bandpass(rng.standard_normal(len(t)) * 0.03, 2000, 8000) * np.exp(-t / 0.15)
    drop = thump * 0.9 + crackle * 3.0 + hiss
    write(f"sfx_{name}_drop", fade(lowpass(drop, c["cutoff"]), 0.5, 40), c["level"])

    # Arm lift: a soft mechanical tick
    lift = tick(2400 * b, 7, 0.08, 0.5) + 0.35 * tick(900 * b, 18, 0.08, 0.2)
    lift = lift + ring(0.08, 1800 * b, c["ring"] * 0.5)
    write(f"sfx_{name}_lift", fade(lowpass(lift, c["cutoff"]), 0.3, 10), c["level"] * 0.8)

    # Cue lever: two clicks and a damped thunk
    cue = np.zeros(int(SR * 0.16))
    a = tick(3000 * b, 4, 0.03, 0.6)
    cue[: len(a)] += a
    k = int(0.045 * SR)
    cue[k: k + len(a)] += 0.7 * a
    tt = t_axis(0.16)
    cue += 0.5 * np.sin(2 * np.pi * 140 * c["low"] * tt) * np.exp(-tt / 0.03)
    cue += ring(0.16, 1500 * b, c["ring"] * 0.6)
    write(f"sfx_{name}_cue", fade(lowpass(cue, c["cutoff"]), 0.3, 12), c["level"] * 0.85)

    # Button click
    click = tick(2100 * b, 5, 0.045, 0.55) + ring(0.045, 2600 * b, c["ring"] * 0.4)
    write(f"sfx_{name}_click", fade(lowpass(click, c["cutoff"]), 0.2, 8), c["level"] * 0.7)

    # Lamp switch: a sharp click with a little spring ring
    tt = t_axis(0.14)
    lamp = tick(3800 * b, 3, 0.14, 0.7)
    lamp += 0.25 * np.sin(2 * np.pi * 1250 * b * tt) * np.exp(-tt / 0.05)
    lamp += ring(0.14, 2100 * b, c["ring"])
    write(f"sfx_{name}_lamp", fade(lowpass(lamp, c["cutoff"]), 0.2, 15), c["level"] * 0.8)

    # Sleeve slide: a filtered noise whoosh
    tt = t_axis(0.38)
    env = np.sin(np.pi * np.clip(tt / 0.38, 0, 1)) ** 1.6
    noise = rng.standard_normal(len(tt))
    slide = bandpass(noise, 500 * b, 2600 * b) * env
    write(f"sfx_{name}_slide", fade(lowpass(slide, c["cutoff"]), 4, 30), c["level"] * 0.55)


def music_box_note(freq, length):
    t = t_axis(length)
    partials = [(1.0, 1.0, 1.4), (2.0, 0.25, 0.5), (5.43, 0.16, 0.18), (11.8, 0.07, 0.06)]
    s = np.zeros_like(t)
    for ratio, amp, tau in partials:
        s += amp * np.sin(2 * np.pi * freq * ratio * t) * np.exp(-t / tau)
    pluck = rng.standard_normal(len(t)) * np.exp(-t / 0.004) * 0.05
    attack = np.clip(t / 0.003, 0, 1)
    return (s + pluck) * attack


def reverb(x, mix=0.25):
    y = x.copy()
    for d_ms, g in [(29.7, 0.72), (37.1, 0.68), (41.1, 0.64), (43.7, 0.6)]:
        d = int(SR * d_ms / 1000)
        comb = np.zeros(len(x) + d * 40)
        comb[: len(x)] += x
        for i in range(d, len(comb)):
            comb[i] += g * comb[i - d]
        y = y + mix * 0.25 * comb[: len(x)]
    return y


def signature():
    # A – E-flat – (silent N) – B: the German note letters for A, S (Es) and H, an echo of Schumann's A-S-C-H.
    total = 3.1
    out = np.zeros(int(SR * total))
    notes = [(0.00, 880.00), (0.45, 1244.51), (1.35, 987.77)]
    for onset, f in notes:
        n = music_box_note(f, total - onset)
        i = int(onset * SR)
        out[i: i + len(n)] += n[: len(out) - i]
    out = reverb(out, 0.35)
    out = fade(out, 1, 400)
    write("signature", out, 0.6)


if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    for name, colour in SETS.items():
        make_set(name, colour)
    signature()
    files = sorted(f for f in os.listdir(OUT) if f.endswith(".wav"))
    print(len(files), "files:", ", ".join(files))
