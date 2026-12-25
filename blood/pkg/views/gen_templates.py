#!/usr/bin/env python3
"""Regenerate templates_gen.blood from pkg/views/templates/*.html.

Usage: gen_templates.py [OUT]
"""
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
TPL = ROOT / "templates"
NAMES = {
    "base.html": "BASE_HTML",
    "recipe.html": "RECIPE_HTML",
    "settings.html": "SETTINGS_HTML",
    "brand_mark.html": "BRAND_MARK_HTML",
    "version_tabs.html": "VERSION_TABS_HTML",
    "recipe_sources.html": "RECIPE_SOURCES_HTML",
    "recipe_chat.html": "RECIPE_CHAT_HTML",
    "recipe_chat_change.html": "RECIPE_CHAT_CHANGE_HTML",
    "step_ingredients.html": "STEP_INGREDIENTS_HTML",
    "step_moment.html": "STEP_MOMENT_HTML",
    "recipe_notes.html": "RECIPE_NOTES_HTML",
    "ingredient_row.html": "INGREDIENT_ROW_HTML",
    "account_delete.html": "ACCOUNT_DELETE_HTML",
    "account_new.html": "ACCOUNT_NEW_HTML",
    "add_recipe.html": "ADD_RECIPE_HTML",
    "claude_authorise.html": "CLAUDE_AUTHORISE_HTML",
    "codex_authorise.html": "CODEX_AUTHORISE_HTML",
    "delete.html": "DELETE_HTML",
    "display.html": "DISPLAY_HTML",
    "draft.html": "DRAFT_HTML",
    "draft_expired.html": "DRAFT_EXPIRED_HTML",
    "email.html": "EMAIL_HTML",
    "error.html": "ERROR_HTML",
    "home.html": "HOME_HTML",
    "invite.html": "INVITE_HTML",
    "library_data.html": "LIBRARY_DATA_HTML",
    "login.html": "LOGIN_HTML",
    "media_debug.html": "MEDIA_DEBUG_HTML",
    "media_debug_run.html": "MEDIA_DEBUG_RUN_HTML",
    "media_import_run.html": "MEDIA_IMPORT_RUN_HTML",
    "onboarding.html": "ONBOARDING_HTML",
    "password_reset.html": "PASSWORD_RESET_HTML",
    "recipe_chat_fragment.html": "RECIPE_CHAT_FRAGMENT_HTML",
    "recovery.html": "RECOVERY_HTML",
    "setup.html": "SETUP_HTML",
    "version.html": "VERSION_HTML",
}

def main():
    lines = [
        "/// Translated Askama templates embedded in the binary; kept in sync with templates/*.html by gen_templates.py.",
        "namespace views",
        "",
    ]
    for fname, const in NAMES.items():
        text = (TPL / fname).read_text()
        assert '"##' not in text, fname
        lines.append(f"/// Translated {fname} (Askama source in templates/).")
        lines.append(f'pub const {const}: str = r##"{text}"##')
        lines.append("")
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "templates_gen.blood"
    out.write_text("\n".join(lines))

if __name__ == "__main__":
    main()
