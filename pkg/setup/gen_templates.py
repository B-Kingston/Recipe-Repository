#!/usr/bin/env python3
"""Regenerate templates_gen.blood from pkg/setup/templates/*.html."""
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
TPL = ROOT / "templates"

def main():
    out = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "templates_gen.blood")
    lines = [
        "/// Translated page templates for pkg/setup (API-key-only onboarding and settings).",
        "namespace setup",
        "",
    ]
    for fname, const in [("settings.html", "SETTINGS_HTML"), ("onboarding.html", "ONBOARDING_HTML")]:
        text = (TPL / fname).read_text()
        assert '"##' not in text, fname
        lines.append(f"/// Translated {fname} without subscription sign-in blocks.")
        lines.append(f'pub const {const}: str = r##"{text}"##')
        lines.append("")
    Path(out).write_text("\n".join(lines))
main()
