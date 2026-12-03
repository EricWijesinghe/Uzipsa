# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

"""Copies the website labels from the app ARB files into the website.

Run after gen_arb.py:  python -I app/tool/gen_web_strings.py
Service names and descriptions are not copied: the price cards read them from the console (services.content).
"""
import json
import pathlib

HERE = pathlib.Path(__file__).resolve().parent
ARB = HERE.parent / "packages" / "core" / "lib" / "l10n"
COPY_OUT = HERE.parent.parent / "website" / "assets" / "web_copy.json"


def main():
    copy = {}
    for path in sorted(ARB.glob("app_*.arb")):
        lang = path.stem[4:]
        arb = json.loads(path.read_text(encoding="utf-8"))
        # webBookNow -> bookNow: the website's data-web-t labels (strings_web.py).
        copy[lang] = {k[3].lower() + k[4:]: v for k, v in arb.items() if k.startswith("web") and k[3:4].isupper()}
    COPY_OUT.write_text(json.dumps(copy, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"wrote {COPY_OUT.name}: {len(copy)} languages")


if __name__ == "__main__":
    main()
