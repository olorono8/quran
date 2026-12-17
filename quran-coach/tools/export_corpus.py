#!/usr/bin/env python3
"""
Build app/src/main/assets/quran_hafs.tsv

  python tools/export_corpus.py quran-uthmani.txt app/src/main/assets/quran_hafs.tsv [symbols.json]

Input : Tanzil Uthmani text (https://tanzil.net/download/), lines "sura|aya|text"
Output: one line per ayah:  sura \t aya \t word|phonemes \t word|phonemes ...
Needs : pip install quran-transcript

Every ayah is phonetized as if the reciter stops at its end (waqf). If someone continues into the
next ayah (wasl) the last word's ending differs slightly; the app tolerates this, but it is a known
simplification.

THREE THINGS TO VERIFY against the quran-transcript version you install (I could not test them):
  1. MoshafAttributes field names / values (they differ between versions; copy the example from the
     quran-muaalem README and choose the Hafs variant your teacher follows).
  2. The attribute holding the phonetic string on quran_phonetizer's return value (.phonemes?).
  3. That quran_phonetizer(..., remove_spaces=False) keeps one space between words. Ayat where this
     fails are counted and fall back to a proportional split (coarser word highlighting).
"""
import json
import sys
from difflib import SequenceMatcher

from quran_transcript import MoshafAttributes, quran_phonetizer

# (1) ADAPT
MOSHAF = MoshafAttributes(
    rewaya="hafs",
    madd_monfasel_len=4,
    madd_mottasel_len=4,
    madd_mottasel_waqf=4,
    madd_aared_len=4,
)


def phonemes_of(text: str) -> str:
    out = quran_phonetizer(text, MOSHAF, remove_spaces=False)
    return out.phonemes  # (2) ADAPT


def split_per_word(words, ph):
    chunks = ph.split(" ")
    if len(chunks) == len(words):  # (3)
        return chunks, True
    # Words merged by tajweed: find each boundary by aligning with the words phonetized alone.
    flat = ph.replace(" ", "")
    alone = [phonemes_of(w).replace(" ", "") for w in words]
    ops = SequenceMatcher(None, "".join(alone), flat, autojunk=False).get_opcodes()
    cuts, pos = [0], 0
    for a in alone[:-1]:
        pos += len(a)
        j = next(min(j1 + pos - i1, j2) for _, i1, i2, j1, j2 in ops if i1 <= pos <= i2)
        while 0 < j < len(flat) and flat[j] == flat[j - 1]:
            j += 1  # never cut through a ghunnah or madd
        cuts.append(max(j, cuts[-1]))
    cuts.append(len(flat))
    return [flat[x:y] for x, y in zip(cuts, cuts[1:])], False


def main():
    src, dst = sys.argv[1], sys.argv[2]
    vocab = set(json.load(open(sys.argv[3], encoding="utf-8"))) if len(sys.argv) > 3 else None
    unknown, bad, n = set(), 0, 0
    with open(src, encoding="utf-8") as f, open(dst, "w", encoding="utf-8") as out:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            s, a, text = line.split("|", 2)
            text = text.replace("\u06DE", "").replace("\u06E9", "")  # rub el hizb / sajda marks
            words = text.split()
            ph = phonemes_of(" ".join(words))
            chunks, ok = split_per_word(words, ph)
            bad += 0 if ok else 1
            n += 1
            if vocab is not None:
                unknown |= {c for c in ph.replace(" ", "") if c not in vocab}
            out.write("\t".join([s, a] + [f"{w}|{c}" for w, c in zip(words, chunks)]) + "\n")
    print(f"{n} ayat written, {bad} used the proportional fallback")
    if unknown:
        print("WARNING: reference symbols not in the model vocabulary:", sorted(unknown))


if __name__ == "__main__":
    main()
