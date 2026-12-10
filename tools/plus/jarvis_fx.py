"""Образцы голоса «в стиле Джарвиса» на ноутбуке: та же обработка, что JarvisFx.kt на телефоне.

Запуск (нужен venv с sherpa-onnx, numpy, soundfile, phonemizer-fork, espeakng-loader):
  python -I tools/plus/jarvis_fx.py <каталог-модели-piper> <out.wav> "текст" [pitch]

sherpa-onnx >= 2.0 не содержит espeak: фонемы считаем сами и отдаём через GenerationConfig.phoneme_codepoints.
Числа здесь и в JarvisFx.kt / JarvisTtsService.kt должны совпадать.
"""

import glob
import json
import math
import os
import re
import sys

import numpy as np
import sherpa_onnx
import soundfile as sf

# Синтез: меньше noise_scale — чище и ровнее звук, меньше noise_w — ровнее ритм (без «спотыканий»).
NOISE_SCALE = 0.5
NOISE_W = 0.6
# Темп модели (GenerationConfig.speed; length_scale в конфиге sherpa-onnx 2.0 не влияет). Понижение тона растягивает
# ещё в 1/pitch раз. Подобрано замером на 10 фразах: ~130 слов/мин по-русски, ~155 по-английски — спокойно, не устаёшь.
SPEED = {"ru": 0.8, "en": 0.65}
SENTENCE_PAUSE_S = 0.28


def stretch(x: np.ndarray, factor: float) -> np.ndarray:
    """Ресемплинг Катмулла-Рома: длина / factor; чище линейного (меньше «звона» на верхах)."""
    n = int(len(x) / factor)
    pos = np.arange(n) * factor
    j = np.floor(pos).astype(int)
    t = (pos - j).astype(np.float32)
    last = len(x) - 1
    p0 = x[np.clip(j - 1, 0, last)]
    p1 = x[np.clip(j, 0, last)]
    p2 = x[np.clip(j + 1, 0, last)]
    p3 = x[np.clip(j + 2, 0, last)]
    return 0.5 * (
        2 * p1
        + (-p0 + p2) * t
        + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t
        + (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t
    )


def biquad(x: np.ndarray, b: tuple, a: tuple) -> np.ndarray:
    y = np.zeros_like(x)
    x1 = x2 = y1 = y2 = 0.0
    b0, b1, b2 = b
    _, a1, a2 = a
    for i, v in enumerate(x):
        out = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2, x1, y2, y1 = x1, v, y1, out
        y[i] = out
    return y


def coeffs(
    kind: str, f0: float, sr: int, q: float = 0.7071, gain_db: float = 0.0
) -> tuple[tuple, tuple]:
    """RBJ cookbook: hp / lp / peak, нормированные на a0."""
    w = 2 * math.pi * f0 / sr
    c, s = math.cos(w), math.sin(w)
    alpha = s / (2 * q)
    if kind == "hp":
        b = ((1 + c) / 2, -(1 + c), (1 + c) / 2)
        a = (1 + alpha, -2 * c, 1 - alpha)
    elif kind == "lp":
        b = ((1 - c) / 2, 1 - c, (1 - c) / 2)
        a = (1 + alpha, -2 * c, 1 - alpha)
    else:
        g = 10 ** (gain_db / 40)
        b = (1 + alpha * g, -2 * c, 1 - alpha * g)
        a = (1 + alpha / g, -2 * c, 1 - alpha / g)
    return tuple(v / a[0] for v in b), tuple(v / a[0] for v in a)


def jarvis_fx(
    x: np.ndarray,
    sr: int,
    pitch: float = 0.90,
    sheen_ms: float = 6,
    sheen: float = 0.04,
    reflections: tuple = ((19, 0.07), (31, 0.045), (47, 0.025)),
) -> np.ndarray:
    if len(x) == 0:
        return x.astype(np.float32)
    low = stretch(x.astype(np.float32), pitch)
    # чистка: гул ниже 70 Гц, шипение синтеза выше ~8.5 кГц; лёгкая «бархатность» на 180 Гц
    low = biquad(low, *coeffs("hp", 70, sr))
    low = biquad(low, *coeffs("lp", 8500, sr))
    low = biquad(low, *coeffs("peak", 180, sr, q=0.9, gain_db=2.0))
    out = low.copy()
    d = int(sheen_ms * sr / 1000)
    out[d:] += sheen * low[:-d]
    for ms, g in reflections:
        r = int(ms * sr / 1000)
        out[r:] += g * low[:-r]
    # громкость одинаковая от фразы к фразе: RMS −20 dBFS, пик не выше −1 dBFS
    rms = math.sqrt(float(np.mean(out * out))) or 1e-9
    out *= 0.1 / rms
    peak = float(np.abs(out).max())
    if peak > 0.89:
        out *= 0.89 / peak
    fade = min(len(out) // 2, int(0.008 * sr))
    if fade:
        ramp = np.linspace(0, 1, fade, dtype=np.float32)
        out[:fade] *= ramp
        out[-fade:] *= ramp[::-1]
    return out.astype(np.float32)


def trim(
    x: np.ndarray, sr: int, thresh: float = 0.01, keep_s: float = 0.04
) -> np.ndarray:
    idx = np.nonzero(np.abs(x) > thresh * max(float(np.abs(x).max(initial=0)), 1e-9))[0]
    if len(idx) == 0:
        return x
    k = int(keep_s * sr)
    return x[max(0, idx[0] - k) : idx[-1] + k]


def tts(
    model_dir: str,
    noise_scale: float = NOISE_SCALE,
    noise_w: float = NOISE_W,
) -> tuple[sherpa_onnx.OfflineTts, str]:
    onnx = next(iter(glob.glob(os.path.join(model_dir, "*.onnx"))))
    with open(onnx + ".json", encoding="utf-8") as f:
        voice = json.load(f)["espeak"]["voice"]
    cfg = sherpa_onnx.OfflineTtsConfig(
        model=sherpa_onnx.OfflineTtsModelConfig(
            vits=sherpa_onnx.OfflineTtsVitsModelConfig(
                model=onnx,
                tokens=os.path.join(model_dir, "tokens.txt"),
                noise_scale=noise_scale,
                noise_scale_w=noise_w,
            ),
            num_threads=2,
        )
    )
    return sherpa_onnx.OfflineTts(cfg), voice


def sentences(text: str) -> list[str]:
    return [s for s in re.split(r"(?<=[.!?…])\s+", text.strip()) if s]


def phonemes(parts: list[str], voice: str) -> list[list[int]]:
    import espeakng_loader
    from phonemizer import phonemize
    from phonemizer.backend.espeak.wrapper import EspeakWrapper

    EspeakWrapper.set_library(espeakng_loader.get_library_path())
    EspeakWrapper.set_data_path(espeakng_loader.get_data_path())
    ipa = phonemize(
        parts,
        language=voice,
        backend="espeak",
        preserve_punctuation=True,
        with_stress=True,
    )
    return [[ord(c) for c in p.strip()] for p in ipa]


def speak(
    engine: sherpa_onnx.OfflineTts,
    voice: str,
    text: str,
    pitch: float = 0.90,
    fx: bool = True,
    speed: float | None = None,
) -> tuple[np.ndarray, int]:
    """По предложению: синтез → обрезка тишины → пауза; эффект поверх всей фразы."""
    chunks, sr = [], 22050
    sp = speed or SPEED.get(voice[:2], 1.0)
    for part in sentences(text):
        gen = sherpa_onnx.GenerationConfig()
        gen.speed = sp
        gen.phoneme_codepoints = phonemes([part], voice)
        audio = engine.generate(part, gen)
        sr = audio.sample_rate
        chunks += [
            trim(np.array(audio.samples, dtype=np.float32), sr),
            np.zeros(int(SENTENCE_PAUSE_S * sr), np.float32),
        ]
    x = np.concatenate(chunks[:-1]) if chunks else np.zeros(0, np.float32)
    return (jarvis_fx(x, sr, pitch) if fx else x), sr


if __name__ == "__main__":
    model, out, text = sys.argv[1:4]
    pitch = float(sys.argv[4]) if len(sys.argv) > 4 else 0.90
    engine, lang = tts(model)
    audio, rate = speak(engine, lang, text, pitch)
    sf.write(out, audio, rate)
