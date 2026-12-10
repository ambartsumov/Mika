"""Сравнение моделей «Эй, Мика»: полнота на отложенных повторах (чистых и зашумлённых) и ложные срабатывания
на чужой речи (Golos validation — в обучение не входил) и на neg-*.wav.

  python eval_kws.py <model-dir> <data-dir> <golos-val.parquet> <raw16-dir> [boost thr]
"""

import io
import json
import random
import sys
from pathlib import Path

import numpy as np
import pyarrow.parquet as pq
import sherpa_onnx
import soundfile as sf

VARIANTS = ["▁э й ▁ми ка", "▁э й ми ка", "▁э ми ка", "▁х ей ▁ми ка", "▁а й ▁ми ка"]


def pick(d: Path, name: str) -> str:
    q = d / f"{name}.int8.onnx"
    return str(q if q.exists() else d / f"{name}.onnx")


def main() -> None:
    md, data, golos, raw = (
        Path(sys.argv[1]),
        Path(sys.argv[2]),
        sys.argv[3],
        Path(sys.argv[4]),
    )
    boost = float(sys.argv[5]) if len(sys.argv) > 5 else 1.5
    thr = float(sys.argv[6]) if len(sys.argv) > 6 else 0.25
    (md / "kw.txt").write_text(VARIANTS[0] + " @HEY_MIKA\n")
    kws = sherpa_onnx.KeywordSpotter(
        tokens=str(md / "tokens.txt"),
        encoder=pick(md, "encoder"),
        decoder=pick(md, "decoder"),
        joiner=pick(md, "joiner"),
        keywords_file=str(md / "kw.txt"),
        num_threads=4,
        max_active_paths=4,
    )
    spec = "/".join(f"{v} :{boost} #{thr} @HEY_MIKA" for v in VARIANTS)

    def hits(x: np.ndarray, sr: int = 16000) -> int:
        s = kws.create_stream(spec)
        n, last = 0, -9.0
        step = sr // 10
        x = np.concatenate([x, np.zeros(sr // 2, np.float32)])
        for i in range(0, len(x), step):
            s.accept_waveform(sr, x[i : i + step])
            while kws.is_ready(s):
                kws.decode_stream(s)
                if kws.get_result(s):
                    if i / sr - last > 2:
                        n += 1
                        last = i / sr
                    kws.reset_stream(s)
        return n

    rows = [
        json.loads(line)
        for line in (data / "manifest.jsonl").read_text(encoding="utf-8").splitlines()
    ]
    test = [
        sf.read(data / r["path"], dtype="float32")[0]
        for r in rows
        if r["split"] == "test" and r["kind"] == "real"
    ]
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    import prep_noise as pn

    rng = random.Random(99)
    babble = [sf.read(p, dtype="float32")[0] for p in sorted(raw.glob("neg-*.wav"))]
    noisy = [pn.noisy(x, babble, rng, snr) for x in test for snr in (15, 10, 5)]
    res = {
        "recall_clean": f"{sum(hits(x) > 0 for x in test)}/{len(test)}",
        "recall_noisy": f"{sum(hits(x) > 0 for x in noisy)}/{len(noisy)}",
    }
    t = pq.read_table(golos)
    fa, dur = 0, 0.0
    for a in t.column("audio").to_pylist():
        x, sr = sf.read(io.BytesIO(a["bytes"]), dtype="float32")
        dur += len(x) / sr
        fa += hits(x, sr)
    res["fa_golos"] = f"{fa} за {dur / 3600:.2f} ч"
    for f in sorted(raw.glob("*.wav")):
        x, _ = sf.read(f, dtype="float32")
        res[f.stem] = hits(x)
    print(
        json.dumps(
            {"model": md.name, "boost": boost, "thr": thr, **res}, ensure_ascii=False
        )
    )


if __name__ == "__main__":
    main()
