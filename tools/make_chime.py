#!/usr/bin/env python3
"""Synthesises the Maglet's chime (app/src/main/res/raw/chime.wav).

A rising sparkle of small bells over a soft pad. Entirely generated here, so
there is no third-party audio in the app. Re-run to regenerate:

    python3 tools/make_chime.py
"""
import os
import wave

import numpy as np

RATE = 44100
LENGTH = 2.6
t = np.arange(int(RATE * LENGTH)) / RATE
out = np.zeros_like(t)


def bell(freq, start, gain, decay):
    """A struck bell: a few inharmonic partials, each dying away at its own speed."""
    local = t - start
    on = local >= 0
    env_t = np.where(on, local, 0)
    sound = np.zeros_like(t)
    for ratio, amp, speed in ((1.0, 1.0, 1.0), (2.76, 0.32, 1.9), (5.40, 0.12, 3.2), (8.93, 0.05, 5.0)):
        sound += amp * np.sin(2 * np.pi * freq * ratio * env_t) * np.exp(-decay * speed * env_t)
    attack = np.clip(env_t / 0.004, 0, 1)
    return gain * sound * attack * on


# E major, climbing, then one high twinkle that hangs in the air.
notes = [(1318.5, 0.00), (1661.2, 0.09), (1975.5, 0.18), (2637.0, 0.27), (3322.4, 0.37), (3951.1, 0.50)]
for i, (freq, start) in enumerate(notes):
    out += bell(freq, start, gain=0.55 - i * 0.04, decay=3.2)
out += bell(5274.0, 0.72, gain=0.22, decay=2.2)
out += bell(659.3, 0.0, gain=0.25, decay=1.6)  # the pad underneath

out *= np.clip((LENGTH - t) / 0.4, 0, 1)  # fade the tail to silence
out = out / np.max(np.abs(out)) * 0.8

path = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "raw", "chime.wav")
with wave.open(path, "wb") as f:
    f.setnchannels(1)
    f.setsampwidth(2)
    f.setframerate(RATE)
    f.writeframes((out * 32767).astype("<i2").tobytes())
print("wrote", os.path.normpath(path))
