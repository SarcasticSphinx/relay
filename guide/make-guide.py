"""Makes "Relay Guide.pdf" from scenes.txt. Usage: python3 make-guide.py out.pdf."""
import html, os, re, subprocess, sys, tempfile
here = os.path.dirname(os.path.abspath(__file__))
C = dict(frame="#787a84", screen="#faf8fe", bar="#dfe3f2", ink="#1b1c22", soft="#b9bfd3", primary="#3f5fb0", onprimary="#ffffff", brand="#1f5eff", trail="#bccfff", trailend="#749bff", white="#ffffff", mark="#e8710a")
blocks, cur = {}, None
for l in open(here + "/scenes.txt", encoding="utf8"):
    w = l.strip().split(" ")
    if w[0] in ("", "#"): continue
    if w[0] in ("def", "scene"): cur = blocks.setdefault(w[1], [])
    else: cur.append(w)

def draw(name):
    out = []
    for w in blocks[name]:
        k = w[0]
        if k == "rect": out.append('<rect x="%s" y="%s" width="%s" height="%s" rx="%s" fill="%s"/>' % (*w[1:6], C[w[6]]))
        if k == "ring": out.append('<rect x="%s" y="%s" width="%s" height="%s" rx="%s" fill="none" stroke-width="%s" stroke="%s"/>' % (*w[1:7], C[w[7]]))
        if k == "dot": out.append('<circle cx="%s" cy="%s" r="%s" fill="%s"/>' % (*w[1:4], C[w[4]]))
        if k == "line": out.append('<polyline fill="none" stroke-linecap="round" stroke-linejoin="round" stroke-width="%s" stroke="%s" points="%s"/>' % (w[1], C[w[2]], " ".join(w[3:])))
        if k in ("text", "left"): out.append('<text x="%s" y="%s" font-size="%s" fill="%s" text-anchor="%s" dy=".35em" font-weight="600">%s</text>' % (*w[1:4], C[w[4]], "middle" if k == "text" else "start", html.escape(" ".join(w[5:]))))
        if k == "use": out.append('<g transform="translate(%s %s) scale(%s)">%s</g>' % (*w[2:5], draw(w[1])))
    return "".join(out)

def step(n, scene, title, body):
    return f'<div class="step"><svg viewBox="0 0 320 180">{draw(scene)}</svg><div><h3><b>{n}</b>{title}</h3>{body}</div></div>'

page = open(here + "/guide.html", encoding="utf8").read()
page = re.sub(r"\{\{step\|(.+?)\|(.+?)\|(.+?)\|(.+?)\}\}", lambda m: step(*m.groups()), page, flags=re.S)
page = page.replace("{{icon}}", f'<svg class="icon" viewBox="0 0 20 20">{draw("relay")}</svg>')
out = os.path.abspath(sys.argv[1])
if os.path.exists(out): os.remove(out)
with tempfile.TemporaryDirectory() as t:
    open(t + "/g.html", "w", encoding="utf8").write(page)
    subprocess.run(["swiftc", here + "/print.swift", "-o", t + "/print"], check=True, timeout=90)
    subprocess.run([t + "/print", t + "/g.html", out], check=True, timeout=40)
