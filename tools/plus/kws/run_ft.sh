#!/usr/bin/env bash
# Дообучение русского стримингового zipformer (vosk small-streaming-ru) под «Эй, Мика».
# Запуск на GPU-хосте из каталога job/: bash run_ft.sh [smoke]
set -euo pipefail
SMOKE=${1:-}
ROOT=$(pwd)
W=$ROOT/work
mkdir -p $W
ICEFALL_COMMIT=6e15e85cd0792f89d64907dc31226f3d54ccecea
PY=${PY:-python3}

if [ ! -d $W/icefall ]; then
  git clone -q https://github.com/k2-fsa/icefall.git $W/icefall
  git -C $W/icefall checkout -q $ICEFALL_COMMIT
  $PY $ROOT/patch_finetune.py $W/icefall/egs/gigaspeech/KWS/zipformer/finetune.py
fi
export PYTHONPATH=$W/icefall:${PYTHONPATH:-}

HF=https://huggingface.co/alphacep/vosk-model-small-streaming-ru/resolve/main
mkdir -p $W/base/lang
[ -s $W/base/epoch-32-avg-2.pt ] || curl -sSL -o $W/base/epoch-32-avg-2.pt $HF/am/epoch-32-avg-2.pt
[ -s $W/base/lang/bpe.model ] || curl -sSL -o $W/base/lang/bpe.model $HF/lang/bpe.model
[ -s $W/base/lang/tokens.txt ] || curl -sSL -o $W/base/lang/tokens.txt $HF/lang/tokens.txt

GOLOS=https://huggingface.co/datasets/bond005/sberdevices_golos_10h_crowd/resolve/main/data
mkdir -p $W/golos
if [ -n "$SMOKE" ]; then GLOB="$ROOT/golos-local/*.parquet"; MAXG=300; MAXT=120; else
  for f in train-00000-of-00003-85be0fb4b3de87ab train-00001-of-00003-fcf1367484d8316d; do
    [ -s $W/golos/$f.parquet ] || curl -sSL -o $W/golos/$f.parquet $GOLOS/$f.parquet
  done
  GLOB="$W/golos/*.parquet"; MAXG=6000; MAXT=0
fi
[ -s $W/cuts/train_cuts.jsonl.gz ] || $PY $ROOT/make_cuts.py $ROOT/data "$GLOB" $W/cuts $MAXG $MAXT
export MIKA_CUTS=$W/cuts

MODEL_ARGS="--num-encoder-layers 2,2,2,2,2,2 --downsampling-factor 1,2,4,8,4,2 --feedforward-dim 512,768,768,768,768,768
  --num-heads 4,4,4,8,4,4 --encoder-dim 192,256,256,256,256,256 --query-head-dim 32 --value-head-dim 12 --pos-head-dim 4
  --pos-dim 48 --encoder-unmasked-dim 192,192,192,192,192,192 --cnn-module-kernel 31,31,15,15,15,31 --decoder-dim 512
  --joiner-dim 512 --causal 1 --chunk-size 16,32,64,-1 --left-context-frames 64,128,256,-1 --use-transducer 1 --use-ctc 1"
EXP=${AIWS_CKPT_DIR:-$W/exp}
EPOCHS=${EPOCHS:-4}; MAXDUR=400
if [ -n "$SMOKE" ]; then EPOCHS=1; MAXDUR=60; fi

cd $W/icefall/egs/gigaspeech/KWS
$PY ./zipformer/finetune.py --world-size 1 --num-epochs $EPOCHS --start-epoch 1 --exp-dir $EXP \
  --bpe-model $W/base/lang/bpe.model --use-fp16 $([ -n "$SMOKE" ] && echo 0 || echo 1) --use-mux 0 $MODEL_ARGS \
  --base-lr 0.0005 --lr-epochs 100 --lr-batches 100000 --ctc-loss-scale 0.2 \
  --finetune-ckpt $W/base/epoch-32-avg-2.pt --max-duration $MAXDUR --on-the-fly-feats 1 --enable-musan 0 \
  --num-workers 4 --save-every-n 400 --average-period 50 --keep-last-k 5 --tensorboard 0 \
  $([ -n "$SMOKE" ] && echo "--scan-for-oom-batches 0 --num-buckets 2 --drop-last 0 --num-workers 2" || true)

# экспорт как у модели в приложении. В приложение идут encoder.int8 + decoder/joiner в fp32: int8-квантование
# decoder/joiner этим скриптом ломает распознавание (WER 93% против 8% у fp32 на Golos), encoder.int8 — исправен.: chunk 32 (decode_chunk_len 64), left context 128; avg последних эпох
AVG=$([ $EPOCHS -ge 2 ] && echo 2 || echo 1)
$PY ./zipformer/export-onnx-streaming.py --exp-dir $EXP --tokens $W/base/lang/tokens.txt --epoch $EPOCHS --avg $AVG \
  --use-averaged-model $([ $EPOCHS -ge 2 ] && echo 1 || echo 0) $MODEL_ARGS --chunk-size 32 --left-context-frames 128
mkdir -p $EXP/onnx && for f in $EXP/*.onnx; do b=$(basename $f); mv $f $EXP/onnx/${b%%-epoch*}$([[ $b == *int8* ]] && echo .int8).onnx; done && cp $W/base/lang/tokens.txt $W/base/lang/bpe.model $EXP/onnx/
ls -la $EXP/onnx
