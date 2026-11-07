#!/bin/sh
# Fetch the full text of the DVSI patents listed in docs/PATENTS.md from
# Google Patents and convert them to plain text in refs/patents/.
# Patent texts are public documents and an allowed clean-room source.
set -e
cd "$(dirname "$0")/.."
OUT=refs/patents
mkdir -p "$OUT"
for p in US5247579A US5630011A US5649050A US5701390A US5715365A US5754974A US5826222A \
         US6199037B1 US8315860B2 US8359197B2 US8595002B2; do
    [ -f "$OUT/$p.html" ] || curl -sfL -A "Mozilla/5.0" -o "$OUT/$p.html" \
        "https://patents.google.com/patent/$p/en"
    python3 -I tools/patent_text.py "$OUT/$p.html" "$OUT/$p.txt"
done
