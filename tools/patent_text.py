"""Convert a Google Patents HTML page to plain text and print key dates.

usage: patent_text.py page.html out.txt
"""
import html
import re
import sys

src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
meta = {}
for k in ("priorityDate", "filingDate", "publicationDate"):
    m = re.search(r'<time itemprop="%s"[^>]*>([^<]*)' % k, src)
    meta[k] = m.group(1) if m else ""
m = re.search(r'itemprop="title"[^>]*>([^<]*)', src)
meta["title"] = m.group(1).strip() if m else ""
events = re.findall(
    r'<time itemprop="date"[^>]*>([^<]*)</time>\s*<span itemprop="title">([^<]*)', src)
status = [e for e in events if re.search("xpir|Status", e[1], re.I)]

txt = re.sub(r"<(script|style)[\s\S]*?</\1>", "", src)
txt = re.sub(r"</(p|div|tr|li|h\d|claim|td)>", "\n", txt)
txt = re.sub(r"<td[^>]*>", "\t", txt)
txt = re.sub(r"<[^>]+>", "", txt)
txt = html.unescape(txt)
txt = re.sub(r"\n\s*\n+", "\n", txt)
open(sys.argv[2], "w").write(txt)
print(sys.argv[1].rsplit("/", 1)[-1], meta, status)
