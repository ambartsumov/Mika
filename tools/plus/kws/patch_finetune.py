"""Подменяет данные GigaSpeech в icefall egs/gigaspeech/KWS/zipformer/finetune.py на свои нарезки ($MIKA_CUTS)."""

import sys
from pathlib import Path

p = Path(sys.argv[1])
s = p.read_text()
load_train = 'load_manifest_lazy(Path(os.environ["MIKA_CUTS"]) / "train_cuts.jsonl.gz")'
load_valid = 'load_manifest_lazy(Path(os.environ["MIKA_CUTS"]) / "valid_cuts.jsonl.gz")'
for old, new in [
    ("gigaspeech.fsc_train_cuts()", load_train),
    ("gigaspeech.train_cuts()", load_train),
    ("gigaspeech.fsc_valid_cuts()", load_valid),
]:
    assert old in s, old
    s = s.replace(old, new)
s = (
    "import os\nfrom lhotse import load_manifest_lazy\n" + s
    if not s.startswith("#!")
    else s.replace("\n", "\nimport os\nfrom lhotse import load_manifest_lazy\n", 1)
)
# признаки считаются на лету, у нарезок нет num_frames — берём длительность (10 мс на кадр)
s = s.replace("T = ((c.num_frames - 7) // 2 + 1) // 2", "T = (((c.num_frames or int(c.duration * 100)) - 7) // 2 + 1) // 2")
# torch >= 2.9 падает, если пул потоков уже поднят импортами; это лишь оптимизация
s = s.replace("    torch.set_num_interop_threads(1)", "    try:\n        torch.set_num_interop_threads(1)\n    except RuntimeError:\n        pass")
p.write_text(s)
print("patched", p)
