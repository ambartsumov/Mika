"""Детерминированный зашумлённый тест: чужая речь (babble) или розовый шум с заданным SNR."""

import random

import numpy as np


def noisy(
    x: np.ndarray, babble: list[np.ndarray], rng: random.Random, snr: float
) -> np.ndarray:
    n = len(x)
    if babble and rng.random() < 0.5:
        b = babble[rng.randrange(len(babble))]
        b = np.tile(b, n // len(b) + 1)
        st = rng.randrange(len(b) - n + 1)
        nz = b[st : st + n]
    else:
        w = np.random.default_rng(rng.randrange(1 << 30)).standard_normal(n)
        f = np.fft.rfft(w) / np.sqrt(np.maximum(np.arange(n // 2 + 1), 1))
        nz = np.fft.irfft(f, n)
    ps, pnz = float(np.mean(x * x)) + 1e-9, float(np.mean(nz * nz)) + 1e-9
    return (x + nz * np.sqrt(ps / (pnz * 10 ** (snr / 10)))).astype(np.float32)
