#!/usr/bin/env python3
"""Packs AutoEq's recommended headphone corrections into one small asset.

    python tools/build_headphones.py <AutoEq checkout> <results/README.md> <output file>

Source: https://github.com/jaakkopasanen/AutoEq (MIT, Copyright (c) 2018-2022
Jaakko Pasanen). One line per model, tab separated, gzipped:

    name <TAB> preamp dB <TAB> L105,6.5,0.70;P125,-2.7,0.55;H10000,-3.1,0.70

L = low shelf, P = peak, H = high shelf, then frequency, gain in dB and Q. The
file must not be named .gz: the Android build unpacks those by itself.
"""
import gzip
import os
import re
import sys
from urllib.parse import unquote

ENTRY = re.compile(r"^- \[(.+)\]\(\./(.+)\)\s*$")
PREAMP = re.compile(r"Preamp:\s*(-?[\d.]+) dB")
FILTER = re.compile(r"Filter \d+: ON (LSC|PK|HSC) Fc ([\d.]+) Hz Gain (-?[\d.]+) dB Q ([\d.]+)")
KIND = {"LSC": "L", "PK": "P", "HSC": "H"}


def main(repo, index, out):
    rows, missing = {}, []
    for line in open(index, encoding="utf-8"):
        m = ENTRY.match(line.strip())
        if not m:
            continue
        name, path = m.group(1), unquote(m.group(2))
        file = os.path.join(repo, "results", path, os.path.basename(path) + " ParametricEQ.txt")
        if not os.path.isfile(file):
            missing.append(name)
            continue
        text = open(file, encoding="utf-8").read()
        filters = [f"{KIND[k]}{float(f):g},{float(g):g},{float(q):g}" for k, f, g, q in FILTER.findall(text)]
        preamp = PREAMP.search(text)
        if filters and preamp:
            rows[name] = f"{name}\t{float(preamp.group(1)):g}\t{';'.join(filters)}"
    body = "\n".join(rows[n] for n in sorted(rows, key=str.lower)) + "\n"
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with open(out, "wb") as f:
        # A fixed time keeps the file identical from one build to the next.
        f.write(gzip.compress(body.encode("utf-8"), 9, mtime=0))
    print(f"{len(rows)} models, {os.path.getsize(out)} bytes, {len(missing)} without a file: {missing[:5]}")


if __name__ == "__main__":
    main(*sys.argv[1:4])
