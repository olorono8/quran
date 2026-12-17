# Quran Coach: Android (Kotlin) starter

On-device recitation follower: listens, finds the ayah, highlights word by word, and flags
word-level and tajweed differences. **Not compiled or run by me.** Treat it as a well-specified
skeleton and work through the checklist below.

## Pipeline

```
mic 16 kHz ──► PhraseSegmenter (pauses) ──► LogMel (Whisper-style, incremental)
                                              │  re-decode growing phrase every 500 ms
                                              ▼
                       PhonemeModel (HisnLabs tajweed-v2, ONNX int8, 23 MB)
                                              │  heard phoneme symbols + prob + time
              ┌───────────────────────────────┴──────────────────────────────┐
              ▼ auto mode                                                    ▼ always
   AyahIndex (trigram vote + edit-distance rerank           WordTracker: align heard vs expected
   over all 6236 ayat) → surah + start word                 symbols → per-word OK / REVIEW / WRONG
                                                            / MISSED + remarks → Compose UI
```

## Setup

1. **Model**: download `onnx/model-int8.onnx` and `config.json` from
   `huggingface.co/Hisnlabs/tajweed-v2` (Apache-2.0). Put the model in `app/src/main/assets/tajweed/`.
2. **Symbols**: `python tools/export_symbols.py config.json app/src/main/assets/tajweed/symbols.json`
   and check the printed list (42 symbols, order matters).
3. **Corpus**: download Tanzil Uthmani text, `pip install quran-transcript`, then
   `python tools/export_corpus.py quran-uthmani.txt app/src/main/assets/quran_hafs.tsv app/src/main/assets/tajweed/symbols.json`.
   Read the three "verify" notes at the top of that script first.
4. Fill in versions in `app/build.gradle.kts`, add the manifest entries, bundle an Uthmani font.

## Validate before trusting anything

- **Mel front end**: run the model's own `inference.py` on a WAV and log the heard symbol string
  from the app for the same WAV. If they differ, suspect `LogMel` first (check frame count, even
  frames, normalisation).
- **Symbol alignment**: the exporter reports reference characters missing from the model vocab.
- **Corpus word split**: the exporter reports how many ayat used the proportional fallback.
- Test with children's, women's and noisy recordings and several reciters, not only studio audio.

## Known limitations (by design in this starter)

- Madd above 4 counts: the model writes at most 4 symbols, so reference runs are capped at 4 and
  4-vs-6 is **not** checked. The reference rule engine times the madd against the reciter's pace.
- Each ayah is phonetized with waqf at its end; reciting straight through (wasl) changes endings.
- Identical ayat / refrains (e.g. Ar-Rahman) stay ambiguous in auto mode until the context disambiguates;
  guided mode avoids this.
- Remarks cover madd/ghunnah length, ikhfa', qalqalah, wrong letter/vowel, skipped word. Not covered:
  many sifat, idgham variants, waqf/ibtida' advice, other riwayat (the model supports Hafs and Warsh;
  this corpus is Hafs).
- Energy-based phrase splitting is a placeholder.
- The model's own documentation warns it can be wrong, about 4 to 9% of correct words may get a
  remark, and it must not be used to certify reciters. Keep the in-app disclaimer, and consider a
  "ask my teacher" flag for low-confidence remarks.
- Licences: model Apache-2.0; teacher model MIT; quran-transcript MIT; Tanzil text requires attribution
  and must not be altered. Check the terms of every dataset you add.
