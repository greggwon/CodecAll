# Positioned tokens per page of a PDF, from `mutool draw -F stext` + `mutool trace`
# (the trace glyph ids restore digits and ligatures the text layer drops).
import re, html
LIG = {11: 'ff', 12: 'fi', 13: 'fl', 14: 'ffi', 15: 'ffl'}
def load(stext, trace):
    pages = []; font = ''
    for line in open(trace, errors='ignore'):
        if '<page ' in line: pages.append([])
        m = re.search(r'<span font="([^"]*)"', line)
        if m: font = m.group(1)
        for g in re.finditer(r'<g unicode="([^"]*)" glyph="(\d+)"', line):
            pages[-1].append((font, int(g.group(2))))
    out = []; page = 0; gi = 0
    for line in open(stext, errors='ignore'):
        if '<page ' in line: out.append([]); page += 1; gi = 0
        if '<char ' not in line: continue
        fnt, gid = pages[page-1][gi] if gi < len(pages[page-1]) else ('', 0); gi += 1
        if 'alpha="#40"' in line: continue
        raw = re.search(r'c="((?:[^"]|&quot;)*)"', line).group(1); c = html.unescape(raw)
        if c.isspace() and 48 <= gid <= 57: c = chr(gid)
        elif raw.startswith('&#x') and raw != '&#x20;' or c in ('�', ''):
            c = chr(gid) if 48 <= gid <= 57 else LIG.get(gid, '?') if fnt.startswith('T') else '?'
        x = float(re.search(r' x="([^"]*)"', line).group(1)); y = float(re.search(r' y="([^"]*)"', line).group(1))
        q = list(map(float, re.search(r'quad="([^"]*)"', line).group(1).split()))
        out[-1].append((x, y, c, q[2]-q[0]))
    return out
def tokens(chars, ytol=2.5):
    """Rows of (x, text) tokens: chars clustered by baseline, split on gaps."""
    chars = sorted(chars, key=lambda t: t[1]); rows = []
    for ch in chars:
        if rows and abs(ch[1] - rows[-1][-1][1]) <= ytol and abs(ch[1] - rows[-1][0][1]) <= ytol: rows[-1].append(ch)
        else: rows.append([ch])
    res = []
    for r in rows:
        r.sort(); toks = []; cur = None
        for x, y, c, w in r:
            if c == ' ': cur = None; continue
            if cur and x - cur[2] < 1.2: cur[1] += c; cur[2] = x + w
            else: cur = [x, c, x + w]; toks.append(cur)
        res.append((sum(c[1] for c in r)/len(r), [(t[0], t[1]) for t in toks]))
    return res
