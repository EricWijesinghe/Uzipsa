"""Checks every docs/store/listing-*.md against the App Store and Google Play limits.

  python -I docs/store/check_listings.py        (exit 1 on any violation)

Each listing has, per app section (## ...), a table with rows in this fixed order:
  1. app name (30)  2. iOS subtitle (30)  3. Google short description (80)
  4. iOS keywords (100, comma separated, no spaces)  5. iOS promotional text (170)  6. category (no limit)
  7. optional: Google Play app name (30), when Play's title differs from the App Store name (Play has no subtitle or
     keyword field, so its title carries more search words).
followed by exactly two fenced blocks: the full description (4000) and "what's new" (500: Google Play's release notes
limit; the App Store allows 4000). The release-notes/*.md templates are held to the same 500.
The limit column must state the same number the store enforces, and the text must fit it.
An iOS keyword must not repeat another keyword or a word of the app name or subtitle: Apple already searches those.
Lengths are counted in characters (Unicode code points), which is what the consoles count for Korean and Japanese.
Uzipsa listings (listing-uzipsa-*.md) are consultation first: they must not promise a final price before the
consultation or a one-minute booking, and filler keywords (앱, 무료, app, free) are refused: they waste the field.
"""

import pathlib
import re
import sys

HERE = pathlib.Path(__file__).resolve().parent
LIMITS = [30, 30, 80, 100, 170]
BLOCK_LIMIT = 4000
WHATS_NEW_LIMIT = 500
ROW_COUNTS = (6, 7)
PLAY_NAME_LIMIT = 30
CONSULT_FIRST_GLOB = "listing-uzipsa-*.md"
# The Toss-era promises the consultation flow never makes (same list as the website and SEO page tests).
FORBIDDEN = ("추가 금액이 발생하지 않", "1분 만에 예약", "1분 예약", "book in a minute", "one minute to book")
FILLER_KEYWORDS = {"앱", "무료", "어플", "app", "free", "best"}
TABLE_ROW = re.compile(r"^\|(.+)\|\s*$")
WORD_SPLIT = re.compile(r"[\s·,\-:&/]+")


def wasted_keywords(name, subtitle, keywords):
    """Keywords that repeat an earlier keyword or a word of the name or subtitle (case-insensitive)."""
    seen = {w.lower() for w in WORD_SPLIT.split(f"{name} {subtitle}") if w}
    wasted = []
    for k in keywords.split(","):
        if k.lower() in seen:
            wasted.append(k)
        seen.add(k.lower())
    return wasted


def consult_first_problems(name, text, keywords):
    """What a consultation-first listing must not say or waste: Toss-era promises and filler keywords."""
    lower = text.lower()
    problems = [f"{name}: says '{f}', which the consultation flow never promises" for f in FORBIDDEN if f.lower() in lower]
    filler = [k for k in keywords if k.lower() in FILLER_KEYWORDS]
    if filler:
        problems.append(f"{name}: filler keywords waste the field: {','.join(filler)}")
    return problems


def parse(path):
    """Returns {section title: {"rows": [(limit_text, value)], "blocks": [text]}}."""
    sections = {}
    current = None
    in_block = False
    block = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.rstrip()
        if line.startswith("```"):
            if in_block:
                if current is not None:
                    sections[current]["blocks"].append("\n".join(block).strip())
                block = []
            in_block = not in_block
            continue
        if in_block:
            block.append(line)
            continue
        if line.startswith("## "):
            current = line[3:].strip()
            sections[current] = {"rows": [], "blocks": []}
            continue
        match = TABLE_ROW.match(line)
        if current is None or not match:
            continue
        cells = [c.strip() for c in match.group(1).split("|")]
        # Header and separator rows have a non-numeric limit cell; field rows have a number or nothing.
        if len(cells) != 3 or (cells[1] and not cells[1].isdigit()):
            continue
        sections[current]["rows"].append((cells[1], cells[2]))
    return sections


def check_file(path):
    problems = []
    sections = parse(path)
    consult_first = path.match(CONSULT_FIRST_GLOB)
    if not sections:
        return [f"{path.name}: no '## ' app sections found"]
    for title, sec in sections.items():
        where = f"{path.name} [{title}]"
        rows = sec["rows"]
        if not rows:  # free-text sections such as review notes have no field table
            continue
        if len(rows) not in ROW_COUNTS:
            problems.append(f"{where}: expected {' or '.join(map(str, ROW_COUNTS))} table rows, found {len(rows)}")
            continue
        if len(rows) == 7:
            limit_text, value = rows[6]
            if limit_text != str(PLAY_NAME_LIMIT):
                problems.append(f"{where}: row 7 (Google Play name) limit column says '{limit_text}', limit is {PLAY_NAME_LIMIT}")
            if not value or len(value) > PLAY_NAME_LIMIT:
                problems.append(f"{where}: row 7 (Google Play name) is {len(value)} chars, limit {PLAY_NAME_LIMIT}: {value}")
        for i, limit in enumerate(LIMITS):
            limit_text, value = rows[i]
            if limit_text != str(limit):
                problems.append(f"{where}: row {i + 1} limit column says '{limit_text}', store limit is {limit}")
            if not value:
                problems.append(f"{where}: row {i + 1} is empty")
            elif len(value) > limit:
                problems.append(f"{where}: row {i + 1} is {len(value)} chars, limit {limit}: {value}")
        keywords = rows[3][1]
        if ", " in keywords or " ," in keywords:
            problems.append(f"{where}: keywords must be comma separated with no spaces")
        wasted = wasted_keywords(rows[0][1], rows[1][1], keywords)
        if wasted:
            problems.append(f"{where}: keywords repeat the name, subtitle or another keyword: {','.join(wasted)}")
        if consult_first:
            text = "\n".join([v for _, v in rows] + sec["blocks"])
            problems += consult_first_problems(where, text, keywords.split(","))
        if rows[5][1] == "":
            problems.append(f"{where}: category is empty")
        if len(sec["blocks"]) != 2:
            problems.append(f"{where}: expected 2 fenced blocks (description, what's new), found {len(sec['blocks'])}")
        else:
            for name, text, limit in zip(("description", "what's new"), sec["blocks"], (BLOCK_LIMIT, WHATS_NEW_LIMIT)):
                if not text:
                    problems.append(f"{where}: {name} is empty")
                elif len(text) > limit:
                    problems.append(f"{where}: {name} is {len(text)} chars, limit {limit}")
    return problems


def check_release_notes(path):
    text = path.read_text(encoding="utf-8").strip()
    if len(text) > WHATS_NEW_LIMIT:
        return [f"{path.name}: release notes are {len(text)} chars, Google Play's limit is {WHATS_NEW_LIMIT}"]
    return []


def self_check():
    """The rules on known inputs, so a broken rule cannot pass every listing silently."""
    assert wasted_keywords("우집사 - 입주청소", "에어컨·소파 청소", "청소,입주청소,에어컨청소,에어컨청소") == ["청소", "입주청소", "에어컨청소"]
    assert consult_first_problems("x", "상담 후 결제", ["청소업체"]) == []
    assert len(consult_first_problems("x", "결제 후 추가 금액이 발생하지 않습니다", ["앱", "청소"])) == 2


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    self_check()
    files = sorted(HERE.glob("listing-*.md"))
    if not files:
        print("no listing-*.md files found", file=sys.stderr)
        return 1
    problems = []
    for f in files:
        problems += check_file(f)
    for f in sorted((HERE / "release-notes").glob("*.md")):
        problems += check_release_notes(f)
    for p in problems:
        print(p)
    print(f"checked {len(files)} listing files: {'OK' if not problems else f'{len(problems)} problem(s)'}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
