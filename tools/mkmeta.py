# Copyright 2026 MTs0ra, GPL-3.0-or-later
"""Build R&R's model.onnx: kokoro-v1.0.onnx (thewh1teagle/kokoro-onnx) with the
metadata of sherpa-onnx's kokoro-multi-lang-v1_0/model.onnx copied into it.

usage: python mkmeta.py DESKTOP_MODEL SHERPA_MODEL OUTPUT
needs: pip install onnx
"""
import hashlib
import os
import sys

import onnx


def sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


if len(sys.argv) != 4:
    sys.exit(__doc__)
D, S, OUT = sys.argv[1:]
if os.path.abspath(OUT) in (os.path.abspath(D), os.path.abspath(S)):
    sys.exit("OUTPUT must be a new file, not one of the inputs")

print("onnx", onnx.__version__)
print("desktop sha256 before", sha256(D))
s = onnx.load(S)
d = onnx.load(D)
print("desktop existing metadata keys:", [p.key for p in d.metadata_props])
del d.metadata_props[:]
for p in s.metadata_props:
    e = d.metadata_props.add()
    e.key = p.key
    e.value = p.value
    print("copied %-20s len=%-6d %s" % (p.key, len(p.value), p.value[:70].replace("\n", " ")))
print("count", len(s.metadata_props))
onnx.save(d, OUT)
print("saved", OUT, os.path.getsize(OUT), "bytes sha256", sha256(OUT))
print("desktop sha256 after", sha256(D))
