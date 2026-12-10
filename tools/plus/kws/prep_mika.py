"""Данные для дообучения «Эй, Мика»: нарезка записей, синтетика Piper, аугментации.

  python -I prep_mika.py <raw-dir> <piper-models-dir> <out-dir>

raw-dir: wake-*.wav / neg-*.wav (16 кГц моно). Повторы режутся Silero VAD; каждый 4-й повтор каждого файла уходит
в test (не аугментируется и в обучение не попадает). Выход: out/wav/*.wav + out/manifest.jsonl
({"path","text","split","kind"}), split ∈ train/test, kind ∈ real/aug/synth/neg.
"""

import os
import json
import random
import sys
from pathlib import Path

import numpy as np
import sherpa_onnx
import soundfile as sf

SR = 16000
PHRASE = "эй мика"
VAD = os.path.expanduser(os.environ.get("MIKA_DATA", "~/mika-data")) + "/models/silero_vad.onnx"
ASR = os.path.expanduser(os.environ.get("MIKA_DATA", "~/mika-data")) + "/models/sherpa-onnx-streaming-zipformer-small-ru-vosk-2025-08-16/"
AUG_PER_REAL = 15
rng = random.Random(1234)
nrng = np.random.default_rng(1234)


def segments(x: np.ndarray) -> list[np.ndarray]:
    cfg = sherpa_onnx.VadModelConfig()
    cfg.silero_vad.model = VAD
    cfg.silero_vad.threshold = 0.4
    cfg.silero_vad.min_silence_duration = 0.35
    cfg.silero_vad.min_speech_duration = 0.2
    cfg.silero_vad.max_speech_duration = 4
    cfg.sample_rate = SR
    vad = sherpa_onnx.VoiceActivityDetector(cfg, buffer_size_in_seconds=180)
    for i in range(0, len(x), 512):
        vad.accept_waveform(x[i : i + 512])
    vad.flush()
    out = []
    while not vad.empty():
        a = np.array(vad.front.samples, np.float32)
        pad = np.zeros(int(0.15 * SR), np.float32)
        out.append(np.concatenate([pad, a, pad]))
        vad.pop()
    return out


_rec = None


def asr(x: np.ndarray) -> str:
    global _rec
    if _rec is None:
        _rec = sherpa_onnx.OnlineRecognizer.from_transducer(
            tokens=ASR + "tokens.txt",
            encoder=ASR + "encoder.onnx",
            decoder=ASR + "decoder.onnx",
            joiner=ASR + "joiner.onnx",
            num_threads=4,
        )
    s = _rec.create_stream()
    s.accept_waveform(SR, x)
    s.accept_waveform(SR, np.zeros(SR, np.float32))
    s.input_finished()
    while _rec.is_ready(s):
        _rec.decode_stream(s)
    return _rec.get_result(s)


def resample(x: np.ndarray, factor: float) -> np.ndarray:
    n = int(len(x) / factor)
    return np.interp(np.arange(n) * factor, np.arange(len(x)), x).astype(np.float32)


def rir(rt60: float) -> np.ndarray:
    n = int(rt60 * SR)
    t = np.arange(n) / SR
    h = nrng.standard_normal(n) * np.exp(-6.9 * t / rt60)
    h[0] = 1.0
    return (h / np.sqrt(np.sum(h * h))).astype(np.float32)


def noise(kind: str, n: int, babble: list[np.ndarray]) -> np.ndarray:
    if kind == "babble" and babble:
        out = np.zeros(n, np.float32)
        for _ in range(rng.randint(1, 4)):
            b = babble[rng.randrange(len(babble))]
            if len(b) < n:
                b = np.tile(b, n // len(b) + 1)
            st = rng.randrange(len(b) - n + 1)
            out += b[st : st + n]
        return out
    w = nrng.standard_normal(n).astype(np.float32)
    if kind == "pink":
        f = np.fft.rfft(w)
        f /= np.sqrt(np.maximum(np.arange(len(f)), 1))
        return np.fft.irfft(f, n).astype(np.float32)
    if kind == "brown":
        return np.cumsum(w).astype(np.float32) * 0.02
    return w


def augment(x: np.ndarray, babble: list[np.ndarray]) -> np.ndarray:
    y = resample(x, rng.uniform(0.88, 1.12))
    if rng.random() < 0.6:  # комната / даль
        y = np.convolve(y, rir(rng.uniform(0.15, 0.8)))[
            : len(y) + int(0.2 * SR)
        ].astype(np.float32)
    if rng.random() < 0.3:  # карман / ткань: глушим верха
        k = rng.randint(3, 9)
        y = np.convolve(y, np.ones(k, np.float32) / k, mode="same")
    if rng.random() < 0.85:
        nz = noise(
            rng.choice(["babble", "babble", "pink", "white", "brown"]), len(y), babble
        )
        snr = rng.uniform(3, 25)
        ps = float(np.mean(y * y)) + 1e-9
        pn = float(np.mean(nz * nz)) + 1e-9
        y = y + nz * np.sqrt(ps / (pn * 10 ** (snr / 10)))
    y *= 10 ** (rng.uniform(-20, 0) / 20) / max(float(np.abs(y).max()), 1e-6)
    return y.astype(np.float32)


def synth(piper_dir: Path) -> list[tuple[np.ndarray, str]]:
    """Синтетические «Эй, Мика» голосами Piper (через phonemizer, как в tools/plus/jarvis_fx.py)."""
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
    import jarvis_fx as J

    texts = [
        "Эй, Мика.",
        "Эй, Мика!",
        "Эй, Мика?",
        "Эй Мика",
        "Эй, Мика, слушай.",
        "Эй... Мика.",
    ]
    out = []
    for d in sorted(piper_dir.glob("vits-piper-ru_RU-*")):
        for ns in (0.4, 0.667, 0.9):
            eng, voice = J.tts(str(d), ns, rng.uniform(0.5, 1.0))
            for t in texts:
                for sp in (0.8, 1.0, 1.2):
                    a, sr = J.speak(eng, voice, t, fx=False, speed=sp)
                    out.append(
                        (
                            resample(a, sr / SR),
                            " ".join(
                                t.lower()
                                .replace(",", " ")
                                .replace(".", " ")
                                .replace("!", " ")
                                .replace("?", " ")
                                .split()
                            ),
                        )
                    )
    return out


# Похожие на «Эй, Мика», но чужие фразы: модель должна их различать (иначе срабатывает на «Миша», «мини»…)
HARD_NEG = [
    "Эй, Миша.",
    "Эй, Ника!",
    "Эй, Вика.",
    "Эй, Мила?",
    "Эй, Майк.",
    "Миша, привет.",
    "Мишка.",
    "Мимика.",
    "Микро.",
    "Михаил.",
    "Эмиграция.",
    "Химика.",
    "Мика-мини.",
    "Мини.",
    "Мистер.",
    "Мираж.",
    "Михалков.",
    "Ника.",
    "Вика.",
    "Эй, мама.",
    "Эй, Ми.",
    "Мыка.",
    "Эй, Нина!",
    "Эй, Дима.",
    "Майка.",
    "Микрофон.",
    "Эй, Лика.",
    "Мими.",
    "Эй, Мишаня.",
]


def synth_neg(piper_dir: Path) -> list[tuple[np.ndarray, str]]:
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
    import jarvis_fx as J

    out = []
    for d in sorted(piper_dir.glob("vits-piper-ru_RU-*")):
        for ns in (0.5, 0.8):
            eng, voice = J.tts(str(d), ns, rng.uniform(0.5, 1.0))
            for t in HARD_NEG:
                a, sr = J.speak(
                    eng, voice, t, fx=False, speed=rng.choice([0.85, 1.0, 1.15])
                )
                label = " ".join(
                    t.lower()
                    .replace("-", " ")
                    .replace(",", " ")
                    .replace(".", " ")
                    .replace("!", " ")
                    .replace("?", " ")
                    .split()
                )
                out.append((resample(a, sr / SR), label))
    return out


def main() -> None:
    raw, piper, out = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    (out / "wav").mkdir(parents=True, exist_ok=True)
    rows = []

    def put(name: str, x: np.ndarray, text: str, split: str, kind: str) -> None:
        p = out / "wav" / f"{name}.wav"
        sf.write(p, np.clip(x, -1, 1), SR, subtype="PCM_16")
        rows.append(
            {"path": f"wav/{p.name}", "text": text, "split": split, "kind": kind}
        )

    babble = []
    train_pos = []
    for f in sorted(raw.glob("*.wav")):
        x, sr = sf.read(f, dtype="float32")
        assert sr == SR, f
        segs = segments(x)
        stem = f.stem
        if stem.startswith("neg-"):
            for i, s in enumerate(segs):
                t = asr(s)
                if t:
                    put(f"{stem}-{i:02d}", s, t, "train" if i % 2 else "test", "neg")
            babble.append(x)
            continue
        if stem == "wake-far-quiet":  # почти тишина в записи — только для теста
            continue
        k = 0
        for i, s in enumerate(segs):
            if len(s) < int(0.6 * SR):
                continue  # обрывки вроде одиночного «эй»
            if stem == "wake-tv" and not any(
                w in asr(s) for w in ("ми", "ник", "век", "мик")
            ):
                continue  # в записи с ТВ берём только то, где слышна фраза, а не телевизор
            split = "test" if k % 4 == 3 else "train"
            put(f"{stem}-{i:02d}", s, PHRASE, split, "real")
            if split == "train":
                train_pos.append(s)
            k += 1
    for i, s in enumerate(train_pos):
        for j in range(AUG_PER_REAL):
            put(f"aug-{i:03d}-{j:02d}", augment(s, babble), PHRASE, "train", "aug")
    for i, (s, text) in enumerate(synth(piper)):
        put(f"synth-{i:03d}", s, text, "train", "synth")
        put(f"synth-{i:03d}-aug", augment(s, babble), text, "train", "synth")
    for i, (s, text) in enumerate(synth_neg(piper)):
        put(f"hardneg-{i:03d}", s, text, "train", "hardneg")
        put(f"hardneg-{i:03d}-aug", augment(s, babble), text, "train", "hardneg")
    with open(out / "manifest.jsonl", "w", encoding="utf-8") as fo:
        fo.writelines(json.dumps(r, ensure_ascii=False) + "\n" for r in rows)
    from collections import Counter

    print(Counter((r["split"], r["kind"]) for r in rows))


if __name__ == "__main__":
    main()
