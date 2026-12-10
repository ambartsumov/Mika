"""lhotse-нарезки для дообучения: «Эй, Мика» (data/manifest.jsonl) + обычная русская речь Golos (против ложных срабатываний).

python make_cuts.py <mika-data-dir> <golos-parquet-glob> <out-dir> [golos-max-utts]
"""

import glob
import io
import json
import random
import sys
from pathlib import Path

import numpy as np
import pyarrow.parquet as pq
import soundfile as sf
from lhotse import CutSet, Recording, SupervisionSegment
from lhotse.cut import MonoCut


def cut(path: Path, text: str, cid: str) -> MonoCut:
    rec = Recording.from_file(path, recording_id=cid)
    sup = SupervisionSegment(
        id=cid,
        recording_id=cid,
        start=0,
        duration=rec.duration,
        channel=0,
        text=text,
        language="ru",
    )
    return MonoCut(
        id=cid,
        start=0,
        duration=rec.duration,
        channel=0,
        recording=rec,
        supervisions=[sup],
    )


def norm(t: str) -> str:
    t = t.lower().replace("ё", "е")
    return " ".join("".join(c if c.isalpha() or c == " " else " " for c in t).split())


def main() -> None:
    mika, golos_glob, out = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
    max_golos = int(sys.argv[4]) if len(sys.argv) > 4 else 4000
    out.mkdir(parents=True, exist_ok=True)
    rng = random.Random(7)
    train, valid = [], []
    for line in (mika / "manifest.jsonl").read_text(encoding="utf-8").splitlines():
        r = json.loads(line)
        c = cut(mika / r["path"], r["text"], Path(r["path"]).stem)
        (train if r["split"] == "train" else valid).append(c)
    n_mika = len(train)
    gdir = out / "golos"
    gdir.mkdir(exist_ok=True)
    golos = []
    for f in sorted(glob.glob(golos_glob)):
        t = pq.read_table(f)
        for i, (a, txt) in enumerate(
            zip(t.column("audio").to_pylist(), t.column("transcription").to_pylist())
        ):
            text = norm(txt or "")
            if not text:
                continue
            x, sr = sf.read(io.BytesIO(a["bytes"]), dtype="float32")
            if x.ndim > 1:
                x = x.mean(1)
            if sr != 16000:
                x = np.interp(
                    np.arange(int(len(x) * 16000 / sr)) * sr / 16000,
                    np.arange(len(x)),
                    x,
                ).astype(np.float32)
            p = gdir / f"{Path(f).stem[:12]}-{i:05d}.wav"
            sf.write(p, x, 16000, subtype="PCM_16")
            golos.append(cut(p, text, p.stem))
            if len(golos) >= max_golos:
                break
        if len(golos) >= max_golos:
            break
    rng.shuffle(golos)
    valid += golos[:150]
    train += golos[150:]
    # чужая речь со слогами «ми/ни/ми́ш» — ×3: на них модель путала фразу («Миша», «мини», «Михалков»)
    hard = [
        c
        for c in golos[150:]
        if any(
            w.startswith(("ми", "ни", "мы", "вик", "эми"))
            for w in c.supervisions[0].text.split()
        )
    ]
    train += [c.with_id(f"{c.id}_h{k}") for c in hard for k in (2, 3)]
    print(f"hard golos negatives: {len(hard)}")
    # свои данные («Эй, Мика» и похожие чужие фразы) дважды за эпоху
    train += [c.with_id(c.id + "_r2") for c in train[:n_mika]]
    max_train = int(sys.argv[5]) if len(sys.argv) > 5 else 0
    rng.shuffle(train)
    if max_train:
        train = train[:max_train]
    CutSet.from_cuts(train).to_file(out / "train_cuts.jsonl.gz")
    CutSet.from_cuts(valid).to_file(out / "valid_cuts.jsonl.gz")
    hours = sum(c.duration for c in train) / 3600
    print(
        f"train {len(train)} cuts {hours:.2f} h (mika {n_mika}x2, golos {len(golos) - 150}); valid {len(valid)}"
    )


if __name__ == "__main__":
    main()
