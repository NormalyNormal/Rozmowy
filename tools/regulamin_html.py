#!/usr/bin/env python3
"""Zamienia docs/regulamin.md na stronę ota-site/regulamin.html (ten sam wygląd co reszta strony).

Użycie:  python3 tools/regulamin_html.py "Imię Nazwisko" "kontakt@example.com"
"""
import html
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "docs" / "regulamin.md"
TARGET = ROOT / "ota-site" / "regulamin.html"


def inline(text: str) -> str:
    text = html.escape(text, quote=False)
    return re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", text)


def convert(markdown: str) -> str:
    out, para, list_tag, table = [], [], None, []

    def flush():
        nonlocal para, list_tag, table
        if para:
            out.append(f"<p>{inline(' '.join(para))}</p>")
            para = []
        if list_tag:
            out.append(f"</{list_tag}>")
            list_tag = None
        if table:
            rows = [r for r in table if not re.fullmatch(r"\|[-| ]+\|", r)]
            cells = [[c.strip() for c in r.strip("|").split("|")] for r in rows]
            out.append("<div class=\"table\"><table><thead><tr>" + "".join(f"<th>{inline(c)}</th>" for c in cells[0]) + "</tr></thead><tbody>")
            out.extend("<tr>" + "".join(f"<td>{inline(c)}</td>" for c in row) + "</tr>" for row in cells[1:])
            out.append("</tbody></table></div>")
            table = []

    for line in markdown.splitlines():
        if line.startswith("|"):
            if para or list_tag:
                flush()
            table.append(line)
            continue
        if table:
            flush()
        if not line.strip():
            flush()
        elif line.startswith("# "):
            flush(); out.append(f"<h1>{inline(line[2:])}</h1>")
        elif line.startswith("## "):
            flush(); out.append(f"<h2>{inline(line[3:])}</h2>")
        elif re.match(r"\d+\. ", line):
            if list_tag != "ol":
                flush(); out.append("<ol>"); list_tag = "ol"
            item = re.sub(r"^\d+\. ", "", line)
            out.append(f"<li>{inline(item)}</li>")
        else:
            para.append(line.strip())
    flush()
    return "\n".join(out)


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    admin, email = sys.argv[1], sys.argv[2]
    body = convert(SOURCE.read_text(encoding="utf-8").replace("{{ADMINISTRATOR}}", admin).replace("{{EMAIL}}", email))
    TARGET.write_text(f"""<!doctype html>
<html lang="pl">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="theme-color" content="#10130f">
  <title>Regulamin i polityka prywatności – Rozmowy</title>
  <style>
    :root{{color-scheme:dark;--ink:#10130f;--line:#2c332a;--lime:#b7ee9d;--soft:#e7eae3;--muted:#a3aa9e}}
    *{{box-sizing:border-box}}body{{margin:0;padding:22px;background:var(--ink);color:var(--soft);font:16px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif}}
    main{{max-width:760px;margin:0 auto;padding:28px;border:1px solid var(--line);border-radius:24px;background:#171b16}}
    .mark{{width:48px;height:48px;display:grid;place-items:center;border-radius:14px;background:var(--lime);color:var(--ink);font-size:26px;font-weight:900}}
    h1{{font-size:26px;line-height:1.25;margin:20px 0 6px}}h2{{font-size:19px;margin:30px 0 8px;color:var(--lime)}}p,li{{color:var(--soft)}}ol{{padding-left:22px}}li{{padding:3px 0}}
    .table{{overflow-x:auto}}table{{border-collapse:collapse;width:100%;font-size:14px}}th,td{{border:1px solid var(--line);padding:8px;vertical-align:top;text-align:left}}th{{background:#20251f}}
  </style>
</head>
<body>
  <main>
    <div class="mark">r.</div>
{body}
  </main>
</body>
</html>
""", encoding="utf-8")
    print(f"Zapisano {TARGET.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
