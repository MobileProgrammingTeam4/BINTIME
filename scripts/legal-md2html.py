"""처리방침·이용약관 마크다운을 Hosting 공개 페이지(HTML)로 만든다.

사용법 (인자 없이, 어느 폴더에서 실행해도 저장소 기준 경로를 쓴다):
    python scripts/legal-md2html.py

만드는 파일:
    docs/PRIVACY-POLICY-DRAFT.md -> hosting/privacy/index.html  (https://bintime-mobile.web.app/privacy)
    docs/TERMS-OF-SERVICE.md     -> hosting/terms/index.html    (https://bintime-mobile.web.app/terms)

- 마크다운의 첫 `---` 줄 앞(제목 + 「게시 전 확인 목록」 상자)에서는 제목만 쓰고, 확인 목록 상자는 빼고 만든다.
  `---` 아래 본문에 인용(>)이나 HTML 주석이 남아 있으면 멈춘다.
- 본문 글자는 마크다운과 같게 옮긴다. `[방침 게시일]` 같은 자리 표시도 그대로 둔다.
- bintime-mobile.web.app/privacy·/terms 주소는 상대 링크(/privacy, /terms)로 바꾸고, 두 페이지가 서로 링크한다.
- 지원하는 마크다운: ##/### 제목, 표, - 목록(들여쓰기 중첩), 문단, **굵게**, `코드`, [링크](주소).
- 외부 스크립트·폰트·추적 코드는 넣지 않는다(functions/test/legalPages.test.ts 가 검사).
- 본문을 고친 뒤 이 스크립트로 다시 만들고, 마크다운과 HTML 을 함께 커밋한다.
"""
import html, io, os, re

CSS = """
:root { color-scheme: light dark; --fg:#1b1b1f; --bg:#ffffff; --muted:#5b5b66; --line:#d6d6de; --head:#f2f2f6; --link:#1a56c4; }
@media (prefers-color-scheme: dark) { :root { --fg:#e8e8ee; --bg:#141418; --muted:#a8a8b4; --line:#3a3a44; --head:#22222a; --link:#8fb4ff; } }
* { box-sizing: border-box; }
html { -webkit-text-size-adjust: 100%; }
body { margin: 0; background: var(--bg); color: var(--fg); font-family: system-ui, -apple-system, "Segoe UI", Roboto, "Noto Sans KR", "Apple SD Gothic Neo", "Malgun Gothic", sans-serif; font-size: 16px; line-height: 1.65; word-break: keep-all; overflow-wrap: anywhere; }
main { max-width: 760px; margin: 0 auto; padding: 24px 16px 48px; }
h1 { font-size: 1.5rem; line-height: 1.3; margin: 0 0 16px; }
h2 { font-size: 1.15rem; margin: 32px 0 8px; padding-top: 8px; border-top: 1px solid var(--line); }
nav { font-size: .95rem; color: var(--muted); margin-bottom: 16px; }
a { color: var(--link); }
ul { padding-left: 1.3em; }
li { margin: 4px 0; }
.table { overflow-x: auto; -webkit-overflow-scrolling: touch; margin: 12px 0; border: 1px solid var(--line); border-radius: 6px; }
table { border-collapse: collapse; min-width: 560px; width: 100%; font-size: .93rem; }
th, td { border-bottom: 1px solid var(--line); padding: 8px 10px; text-align: left; vertical-align: top; }
th { background: var(--head); white-space: nowrap; }
tr:last-child td { border-bottom: 0; }
code { font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: .9em; background: var(--head); padding: 1px 4px; border-radius: 4px; }
"""

def inline(t, other):
    t = html.escape(t, quote=False)
    t = re.sub(r"`([^`]+)`", r"<code>\1</code>", t)
    t = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", t)
    t = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", lambda m: '<a href="%s">%s</a>' % (local(m.group(2)), m.group(1)), t)
    # bare public links of the two pages -> relative links
    t = re.sub(r'(?<!href=")https://bintime-mobile\.web\.app/(privacy|terms)(#s\d+)?', lambda m: '<a href="/%s%s">https://bintime-mobile.web.app/%s</a>' % (m.group(1), m.group(2) or "", m.group(1)), t)
    return t

def local(u):
    m = re.match(r"https://bintime-mobile\.web\.app(/(privacy|terms).*)$", u)
    return m.group(1) if m else u

def convert(md, title, nav):
    md = md.replace("\r\n", "\n")
    head, body = md.split("\n---\n", 1)
    h1 = head.splitlines()[0].lstrip("# ").strip()
    lines = body.strip("\n").split("\n")
    out, i = [], 0
    while i < len(lines):
        ln = lines[i]
        if not ln.strip():
            i += 1; continue
        if ln.startswith("<!--"):
            raise SystemExit("HTML comment left in source")
        if ln.startswith(">"):
            raise SystemExit("blockquote in body: " + ln)
        m = re.match(r"^(#{2,3}) (.*)$", ln)
        if m:
            lvl = len(m.group(1)); txt = m.group(2)
            n = re.match(r"^(\d+)\.", txt) or re.match(r"^제(\d+)조", txt)
            ident = ' id="s%s"' % n.group(1) if n else ""
            out.append("<h%d%s>%s</h%d>" % (lvl, ident, inline(txt, None), lvl)); i += 1; continue
        if ln.startswith("|"):
            rows = []
            while i < len(lines) and lines[i].startswith("|"):
                rows.append([c.strip() for c in lines[i].strip().strip("|").split("|")]); i += 1
            hdr, data = rows[0], rows[2:]
            t = ['<div class="table"><table><thead><tr>' + "".join("<th>%s</th>" % inline(c, None) for c in hdr) + "</tr></thead><tbody>"]
            for r in data:
                t.append("<tr>" + "".join("<td>%s</td>" % inline(c, None) for c in r) + "</tr>")
            t.append("</tbody></table></div>")
            out.append("\n".join(t)); continue
        if re.match(r"^\s*- ", ln):
            items = []
            while i < len(lines) and re.match(r"^\s*- ", lines[i]):
                ind = len(lines[i]) - len(lines[i].lstrip())
                items.append((ind, lines[i].strip()[2:])); i += 1
            out.append(render_list(items)); continue
        para = []
        while i < len(lines) and lines[i].strip() and not re.match(r"^(\s*- |\||#)", lines[i]):
            para.append(lines[i].strip()); i += 1
        out.append("<p>%s</p>" % inline(" ".join(para), None))
    return PAGE.format(title=html.escape(title), h1=inline(h1, None), nav=nav, body="\n".join(out), css=CSS.strip())

def render_list(items):
    s, i = ["<ul>"], 0
    while i < len(items):
        ind, txt = items[i]
        sub = []
        j = i + 1
        while j < len(items) and items[j][0] > ind:
            sub.append(items[j]); j += 1
        s.append("<li>%s%s</li>" % (inline(txt, None), render_list([(a - sub[0][0], b) for a, b in sub]) if sub else ""))
        i = j
    s.append("</ul>")
    return "".join(s)

PAGE = """<!DOCTYPE html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title}</title>
<style>
{css}
</style>
</head>
<body>
<main>
<nav>{nav}</nav>
<h1>{h1}</h1>
{body}
</main>
</body>
</html>
"""

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PAGES = [
    ("docs/PRIVACY-POLICY-DRAFT.md", "hosting/privacy/index.html", "BIN TIME 개인정보처리방침",
     '<a href="/terms">이용약관</a> · 개인정보처리방침'),
    ("docs/TERMS-OF-SERVICE.md", "hosting/terms/index.html", "BIN TIME 이용약관",
     '이용약관 · <a href="/privacy">개인정보처리방침</a>'),
]

if __name__ == "__main__":
    for src, dst, title, nav in PAGES:
        res = convert(io.open(os.path.join(ROOT, src), encoding="utf-8").read(), title, nav)
        io.open(os.path.join(ROOT, dst), "w", encoding="utf-8", newline="\n").write(res)
        print(src, "->", dst)
