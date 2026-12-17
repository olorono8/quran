#!/usr/bin/env python3
"""
Extract the CTC symbol list (indices 1..42; 0 is the blank) from the model's config.json into
app/src/main/assets/tajweed/symbols.json.

  python tools/export_symbols.py config.json app/src/main/assets/tajweed/symbols.json

I did not inspect config.json's exact layout, so this searches for a list of 42/43 strings or a
{symbol: id} mapping. PRINT AND EYEBALL THE RESULT: order matters.
"""
import json
import sys


def find(o):
    if isinstance(o, list) and o and all(isinstance(x, str) for x in o) and len(o) in (42, 43):
        return o
    if isinstance(o, dict):
        if o and all(isinstance(v, int) for v in o.values()) and len(o) in (42, 43):
            return [k for k, _ in sorted(o.items(), key=lambda kv: kv[1])]
        for v in o.values():
            r = find(v)
            if r:
                return r
    if isinstance(o, list):
        for v in o:
            r = find(v)
            if r:
                return r
    return None


cfg = json.load(open(sys.argv[1], encoding="utf-8"))
syms = find(cfg)
if not syms:
    sys.exit("No 42/43-entry symbol list found: open config.json and extract it by hand.")
if len(syms) == 43:  # blank included at index 0
    syms = syms[1:]
json.dump(syms, open(sys.argv[2], "w", encoding="utf-8"), ensure_ascii=False)
print(len(syms), "symbols:", "".join(syms))
