#!/usr/bin/env python3
"""Generate S5 page fixtures (every branch + >=20 hostile-text fixtures each).

recipe/ and settings/ fixtures were produced by the earlier pilot proof;
this script generates the remaining 24 page directories and leaves those
two untouched. Fixture JSON field names match the view structs (snake_case).
"""
import copy, json, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
FIX = ROOT / "fixtures"

ACCOUNT = {
    "username": "alice", "initial": "A",
    "others": [{"id": "u2", "username": "bob", "initial": "B"}],
    "several_signed_in": True,
}
RECIPE = {
    "id": "r1", "title": "Lemon Pancakes",
    "description": "Fluffy <pancakes> & maple \"syrup\"",
    "servings": 4, "serving_choices_json": "[2,4]", "prep_minutes": 10,
    "cook_minutes": 25, "chart_json": "{}", "updated_at": "2026-01-01T00:00:00Z",
    "plate_name": "Pancakes", "has_photo": True, "shared": False,
}
MOMENT = {"label": "0:12", "source": "spoken", "stills": ["/recipes/r1/still/1", "/recipes/r1/still/2"]}
MOMENT_EMPTY = {"label": "0:00", "source": "spoken", "stills": []}
SOURCE = {"title": "Original recipe", "url": "https://example.com/recipe?a=1&b=2"}
SOURCE_NOTITLE = {"title": "", "url": "https://example.com/no-title"}
VERSION_ROW = lambda v, l: {"version": v, "label": l, "created_at": f"2026-01-0{v}T00:00:00Z", "created_display": f"{v} Jan 2026, 00:00"}
CHOICE = lambda v, l, s: {"value": v, "label": l, "selected": s}


def debug_url(**kw):
    d = {
        "source_url": "https://www.instagram.com/reel/abc/",
        "status": "done", "title": "Post title", "description": "Post description",
        "duration_seconds": 42, "transcript": "Spoken words", "cleaned_recipe_text": "Recipe facts",
        "warnings": ["first warning", "second warning"], "error_message": "", "error_settings": False,
        "captures": [
            {"seconds": 1, "image_url": "/frames/1.jpg", "raw": "RAW 1", "cleaned": "Clean 1", "card": 0},
            {"seconds": 2, "image_url": None, "raw": "RAW 2", "cleaned": None, "card": None},
        ],
        "cards": [
            {"seconds": 1, "text": "Card one", "kept": True},
            {"seconds": 2, "text": "Card two", "kept": False},
        ],
    }
    d.update(kw)
    return d


def card(rid="r1", title="Lemon Pancakes", n_ing=2, **kw):
    ing = []
    for i in range(n_ing):
        ing.append({"id": f"b{i}", "section": "ingredients", "position": i,
                    "text": f"item {i}", "quantity": "1", "unit": "g" if i % 2 == 0 else "",
                    "optional": 1 if i == 1 else 0})
    c = {
        "id": rid, "title": title, "description": "Fluffy & sweet",
        "servings": 4, "prep_minutes": 10, "cook_minutes": 25,
        "has_thumbnail": True, "created_at": "2026-01-01T00:00:00Z",
        "owner": "", "ingredients": ing, "added": "1 Jan 2026",
    }
    c.update(kw)
    return c


def with_menu(view):
    v = {"account_menu": copy.deepcopy(ACCOUNT)}
    v.update(view)
    return v


PAGES = {}

PAGES["home"] = with_menu({
    "recipes": [card(), card("r2", "Tomato Soup", 7, owner="Shared by bob", has_thumbnail=False)],
    "query": "pasta", "results": False, "notice": "", "view": "az",
    "in_group": True, "total": 3, "stacks": [
        {"slug": "dinner", "name": "Dinner", "count": 3, "titles": ["A", "B"], "more": 1}
    ],
    "open_folder": None,
    "can_sort": False,
    "update": None,
})

PAGES["draft"] = with_menu({
    "id": "d1",
    "recipe": {
        "title": "Lemon Pancakes", "plate_name": "Pancakes", "description": "Fluffy & sweet",
        "prep_minutes": 10, "cook_minutes": 20, "servings": 4, "serving_choices": [2, 4, 6],
        "ingredients": [
            {"name": "Flour", "quantity": "200", "unit": "g", "optional": False},
            {"name": "Eggs", "quantity": "2", "unit": "", "optional": True},
        ],
        "steps": [
            {"text": "Mix well.", "chart_label": "Mix", "timer_seconds": 0, "ingredient_uses": [{"ingredient": 0, "amount": "200 g"}], "input_steps": [], "ingredients": ["200 g flour"]},
            {"text": "Cook golden.", "chart_label": "Cook", "timer_seconds": 60, "ingredient_uses": [], "input_steps": [0], "ingredients": []},
        ],
    },
    "sources": [SOURCE],
    "evidence": {
        "source_url": "https://www.instagram.com/reel/abc/",
        "title": "Post title", "description": "Post description", "duration_seconds": 42,
        "audio_transcript": "Spoken words", "audio_segments": [{"start_seconds": 0.5, "end_seconds": 2.0, "text": "Spoken words"}],
        "ocr": [{"timestamp_seconds": 1, "text": "OCR one"}, {"timestamp_seconds": 2, "text": "OCR two"}],
        "warnings": ["warn one", "warn two"], "cleaned_recipe_text": "Recipe facts",
    },
    "thumbs": [{"index": 0, "seconds": 3}, {"index": 1, "seconds": 7}],
    "step_moments": [MOMENT, None],
    "error": "", "prompt": "Make it vegan",
})

PAGES["version"] = with_menu({
    "recipe": RECIPE, "version": 2, "label": "Less salt",
    "created_at": "2026-01-02T00:00:00Z", "created_display": "2 Jan 2026, 00:00",
    "snapshot": {
        "schema_version": 1, "title": "Lemon Pancakes", "plate_name": "Pancakes",
        "description": "Fluffy & sweet", "servings": 4, "prep_minutes": 10, "cook_minutes": 25,
        "ingredients": [{"name": "Flour", "quantity": "200", "unit": "g", "optional": False},
                        {"name": "Eggs", "quantity": "2", "unit": "", "optional": True}],
        "steps": [{"text": "Mix well.", "ingredients": ["200 g flour"]},
                  {"text": "Cook.", "ingredients": []}],
    },
    "servings_value": "4", "prep_value": "10", "cook_value": "25",
    "versions": [VERSION_ROW(2, "Less salt"), VERSION_ROW(1, "First try")],
    "active_version": 2,
    "notes": {
        "recipe_id": "r1",
        "notes": [{"id": "n1", "body": "Too salty", "has_photo": True, "time": "2 Jan 2026, 00:00",
                   "about": "About v2 · Less salt", "version_link": 2, "from_chat": True,
                   "choices": [CHOICE("", "The whole recipe", False), CHOICE("current", "This version", True)]}],
        "choices": [CHOICE("", "The whole recipe", True), CHOICE("current", "This version", False)],
        "fixed_version": 2, "back": "/recipes/r1/versions/2", "notice": "Saved.",
    },
})

PAGES["media_debug"] = with_menu({
    "error": "", "urls_value": "https://www.instagram.com/reel/abc/",
    "runs": [
        {"id": "abc123-def456", "url_count": 2, "finished": True, "age_minutes": 5},
        {"id": "nohyphen", "url_count": 1, "finished": False, "age_minutes": 0},
    ],
})

PAGES["media_debug_run"] = with_menu({
    "run_id": "abc123-def456", "finished": False,
    "urls": [debug_url(), debug_url(status="queued", title="", description="", error_message="Bad URL", error_settings=True, transcript="", cleaned_recipe_text="", captures=[], cards=[])],
})

PAGES["media_import_run"] = with_menu({
    "run_id": "run-99-zz", "finished": False, "draft_url": None,
    "use_description": True, "use_audio": True, "use_ocr": True,
    "evidence": debug_url(status="running", cleaned_recipe_text="", warnings=["w1", "w2"]),
    "sources": [
        {"key": "description", "label": "Caption", "state": "found", "detail": "Post title"},
        {"key": "audio", "label": "Speech", "state": "waiting", "detail": "Waiting…"},
    ],
    "retry_url": "/recipes/new?url=https%3A%2F%2Fexample.com",
})

PAGES["onboarding"] = with_menu({
    "view": "choose", "success_kind": "", "active_summary": "Claude (Pro/Max) · claude-sonnet-5-5",
    "active_provider": "pi", "ai_ready": True, "codex_authorised": True, "codex_refused": False,
    "claude_authorised": False, "claude_refused": True, "api_key_active": False, "endpoint_count": 1,
    "shared_ai_owner": "", "selected_preset": "openai", "custom_base_url": "http://localhost:11434/v1",
    "custom_model": "llama3.3", "notice": "Connected.", "error": "",
    "presets": [
        {"key": "openai", "label": "OpenAI", "spec": "openai", "base_url": "", "default_model": "gpt-5.6", "custom": False},
        {"key": "openai-compatible", "label": "Other server", "spec": "openai-compatible", "base_url": "", "default_model": "", "custom": True},
    ],
})

PAGES["account_delete"] = with_menu({"username": "alice", "sharing": ["bob"]})
PAGES["account_new"] = with_menu({"error": "", "username": "alice"})
PAGES["add_recipe"] = with_menu({
    "error": "", "guidance": "Describe a dish", "search_grounding": True, "prompt": "Lemon pancakes",
    "use_description": True, "use_audio": True, "use_ocr": True, "cleaner_configured": True,
})
PAGES["claude_authorise"] = with_menu({
    "flow_id": "flow-1", "url": "https://claude.ai/oauth/authorize?code=1&state=2",
    "expires_minutes": 10, "error": "", "onboarding": False,
})
PAGES["codex_authorise"] = with_menu({
    "flow_id": "flow-1", "user_code": "ABCD-1234", "verification_uri": "https://chatgpt.com/codex/device",
    "interval_seconds": 5, "expires_seconds": 600, "onboarding": False, "failed": False,
    "message": "", "notice": "",
})
PAGES["delete"] = with_menu({"recipe": RECIPE})
PAGES["display"] = with_menu({"mode": "auto", "kindle": False, "saved": False})
PAGES["draft_expired"] = with_menu({})
PAGES["email"] = with_menu({
    "status": {"verified": "a@example.com", "pending": "b@example.com"},
    "email": "a@example.com", "error": "",
})
PAGES["error"] = with_menu({"heading": "Not found", "message": "That page is missing.", "settings_link": False})
PAGES["invite"] = {
    "token": "tok123", "inviter": "alice", "state": "accept", "viewer": "bob", "error": "",
    "username": "newuser", "recovery": True, "email": "new@example.com",
}
PAGES["library_data"] = with_menu({"total": 2, "notice": "", "errors": []})
PAGES["login"] = {"error": "", "username": "", "next": "/settings", "adding": False, "forgot": False, "notice": ""}
PAGES["password_reset"] = with_menu({"error": ""})
PAGES["recovery"] = {"state": "forgot", "token": "tok123", "error": ""}
PAGES["setup"] = {"error": "", "username": ""}


def add_all(pages, page, variants):
    out = pages.setdefault(page, [])
    for v in variants:
        if callable(v):
            f = copy.deepcopy(PAGES[page])
            v(f)
            out.append(f)
        else:
            out.append(v)


# base fixtures included first
OUT = {}
for page, base in PAGES.items():
    OUT[page] = [copy.deepcopy(base)]


def deep_replace_strings(obj, vals, state):
    if isinstance(obj, dict):
        return {k: deep_replace_strings(v, vals, state) for k, v in obj.items()}
    if isinstance(obj, list):
        return [deep_replace_strings(v, vals, state) for v in obj]
    if isinstance(obj, str):
        s = vals[state[0] % len(vals)]
        state[0] += 7
        return s
    return obj


HOSTILE = [
    'plain', 'a"b\'c<d>e&f', 'line1\nline2\r\nline3', 'emoji 🍳🥞 and asc',
    'bidi \u202Eevil\u202C end', 'javascript:alert(1)', ' javascript:alert(2)',
    'JaVaScRiPt:alert(3)', 'data:text/html,<script>alert(1)</script>',
    '/ok/path?a=1&b=2#frag', 'https://example.com/a b?q=x y&z=%22', '100% done',
    'nul\u0000byte', '   ', '', '&amp; &#38; &quot;', '\u2028\u2029',
    'İSTANBUL ΣΟΦΟΣ', 'ß K ﬁ ǰ ẞ', 'long ' + ('word ' * 40),
    'tab\there\r\x0bform\x0cfeed', 'combining e\u0301 and \u0301', '𝔘𝔫𝔦𝔠𝔬𝔡𝔢 🧪',
    '<img src=x onerror=alert(1)>',
]


def add_hostile(page):
    base = PAGES[page]
    for i in range(24):
        OUT[page].append(deep_replace_strings(copy.deepcopy(base), HOSTILE, [i]))


# ---- page-specific branch variants ----

# home
def home_variants():
    vs = []
    def add(f):
        base = copy.deepcopy(PAGES['home']); f(base); vs.append(base)
    add(lambda f: f.update(results=True, recipes=[], open_folder=None))
    add(lambda f: f.update(results=True, recipes=[card()], query="zzz"))
    add(lambda f: f.update(results=False, open_folder={"shelf": "Folders", "name": "Dinner", "slug": "dinner"}, recipes=[card()], view="folders"))
    add(lambda f: f.update(results=False, open_folder={"shelf": "Cuisines", "name": "French", "slug": "french"}, recipes=[], view="cuisines"))
    add(lambda f: f.update(results=False, open_folder={"shelf": "İSTANBUL Σ", "name": "Folder", "slug": "dinner"}, recipes=[card()], view="folders"))
    for view in ["az", "folders", "cuisines", "group", "other"]:
        add(lambda f, v=view: f.update(view=v, total=2, in_group=True))
    add(lambda f: f.update(in_group=False, total=0, recipes=[], stacks=[], view="az"))
    add(lambda f: f.update(in_group=False, total=1, recipes=[card()], view="folders"))
    add(lambda f: f.update(in_group=False, total=2, recipes=[card(), card('r2')], view="cuisines"))
    add(lambda f: f.update(in_group=False, total=2, recipes=[card()], view="az"))
    add(lambda f: f.update(view="group", recipes=[], results=False, total=2, stacks=[]))
    add(lambda f: f.update(view="group", recipes=[card()], results=False, total=2, stacks=[]))
    add(lambda f: f.update(view="az", recipes=[], results=False, total=0, open_folder=None))
    add(lambda f: f.update(view="az", recipes=[], results=True, total=0))
    add(lambda f: f.update(stacks=[]))
    add(lambda f: f.update(stacks=[{"slug": "dinner", "name": "Dinner", "count": 1, "titles": [], "more": 0}]))
    add(lambda f: f.update(stacks=[{"slug": "dinner", "name": "Dinner", "count": 2, "titles": ["A"], "more": 0},
                                   {"slug": "lunch", "name": "Lunch", "count": 3, "titles": ["A", "B"], "more": 2}]))
    add(lambda f: f.update(stacks=[{"slug": "dinner", "name": "Dinner", "count": 0, "titles": [], "more": 0}]))
    # recipe cards branches
    add(lambda f: f.update(recipes=[], stacks=[], view="az", total=0, in_group=False))
    add(lambda f: f.update(recipes=[card(has_thumbnail=False)], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(owner="Shared by bob", total_time="")], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(prep_minutes=None, cook_minutes=None, servings=None)], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(servings=0, prep_minutes=-3, cook_minutes=0, description="")], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(ingredients=[])], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(n_ing=6)], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(n_ing=7)], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(n_ing=8)], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(n_ing=9)], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(added="", ingredients=[{"id":"b0","section":"ingredients","position":0,"text":"x","quantity":"1","unit":"","optional":0}])], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(), card('r2', 'Second')], stacks=[], view="az"))
    add(lambda f: f.update(recipes=[card(), card('r2', 'Second'), card('r3', 'Third')], stacks=[], view="az"))
    add(lambda f: f.update(view="group", recipes=[card()], total=1, in_group=True, stacks=[]))
    add(lambda f: f.update(can_sort=True))
    add(lambda f: f.update(update={"current": "claude-opus-5-5", "newer": "claude-opus-5-6", "rebuild": False}))
    add(lambda f: f.update(can_sort=True, update={"current": "gpt-6-luna", "newer": "gpt-6.1-sol", "rebuild": True}))
    PAGES['home'] = PAGES['home']
    OUT['home'].extend(vs)
home_variants()

# draft
def draft_variants():
    vs = []
    def add(f):
        b = copy.deepcopy(PAGES['draft']); f(b); vs.append(b)
    add(lambda f: f.update(error="Failed <bad>"))
    add(lambda f: f.update(thumbs=[]))
    add(lambda f: f.update(thumbs=[{"index":0,"seconds":0}]))
    add(lambda f: f.update(thumbs=[{"index":0,"seconds":1},{"index":1,"seconds":2},{"index":2,"seconds":3}]))
    add(lambda f: f.update(sources=[]))
    add(lambda f: f.update(sources=[SOURCE, SOURCE_NOTITLE]))
    add(lambda f: f.update(sources=[SOURCE, SOURCE_NOTITLE, SOURCE]))
    add(lambda f: f['recipe'].update(ingredients=[]))
    add(lambda f: f['recipe'].update(ingredients=[{"name":"Salt","quantity":"1","unit":"","optional":False}]))
    add(lambda f: (f['recipe'].update(steps=[]), f.update(step_moments=[])))
    add(lambda f: (f['recipe'].update(steps=[{"text":"Only one.","chart_label":"One","timer_seconds":0,"ingredient_uses":[],"input_steps":[],"ingredients":["1 egg"]}]), f.update(step_moments=[MOMENT])))
    st = {"text":"Third.","chart_label":"Three","timer_seconds":10,"ingredient_uses":[],"input_steps":[],"ingredients":[]}
    add(lambda f: (f['recipe']['steps'].append(copy.deepcopy(st)), f['step_moments'].append(None)))
    add(lambda f: f.update(step_moments=[MOMENT_EMPTY, None]))
    add(lambda f: f.update(step_moments=[None, MOMENT]))
    add(lambda f: (f.update(step_moments=[]), f['recipe'].update(steps=[])))
    add(lambda f: f.update(evidence=None))
    add(lambda f: f['evidence'].update(warnings=[], ocr=[], duration_seconds=None, cleaned_recipe_text="", description="", audio_transcript=""))
    add(lambda f: f['evidence'].update(warnings=["only one"], ocr=[{"timestamp_seconds":0,"text":"one"}], duration_seconds=0))
    add(lambda f: f['evidence'].update(warnings=["a","b","c"], ocr=[{"timestamp_seconds":1,"text":"a"},{"timestamp_seconds":2,"text":"b"},{"timestamp_seconds":3,"text":"c"}]))
    add(lambda f: f['evidence'].update(cleaned_recipe_text="", description="", audio_transcript=""))
    add(lambda f: f['evidence'].update(cleaned_recipe_text="clean", description="", audio_transcript=""))
    add(lambda f: f['evidence'].update(cleaned_recipe_text="", description="desc", audio_transcript=""))
    add(lambda f: f['evidence'].update(cleaned_recipe_text="", description="", audio_transcript="audio"))
    add(lambda f: f['evidence'].update(source_url="javascript:alert(1)"))
    # source_url href with safe spaces
    add(lambda f: f['evidence'].update(source_url="https://example.com/a b?q=x y"))
    OUT['draft'].extend(vs)
draft_variants()

# version
def version_variants():
    vs = []
    def add(f):
        b = copy.deepcopy(PAGES['version']); f(b); vs.append(b)
    add(lambda f: f['snapshot'].update(description=""))
    add(lambda f: f.update(servings_value="", prep_value="", cook_value=""))
    add(lambda f: f.update(servings_value="4"))
    add(lambda f: f.update(prep_value="10"))
    add(lambda f: f.update(cook_value="25"))
    add(lambda f: f.update(versions=[]))
    add(lambda f: f.update(versions=[VERSION_ROW(1, "Older")], active_version=2))
    add(lambda f: f.update(versions=[VERSION_ROW(2, "Newest")], active_version=2))
    add(lambda f: f.update(versions=[VERSION_ROW(2,"A"), VERSION_ROW(1,"B"), VERSION_ROW(0,"C")], active_version=1))
    add(lambda f: f.update(versions=[VERSION_ROW(2,"A")], active_version=0))
    add(lambda f: f['snapshot'].update(ingredients=[]))
    add(lambda f: f['snapshot'].update(ingredients=[{"name":"Salt","quantity":"1","unit":"","optional":False}]*3))
    add(lambda f: f['snapshot'].update(steps=[]))
    add(lambda f: f['snapshot'].update(steps=[{"text":"Only.","ingredients":["1 egg"]}]))
    add(lambda f: f['snapshot'].update(steps=[{"text":"A","ingredients":[]},{"text":"B","ingredients":["x"]},{"text":"C","ingredients":[]}]))
    add(lambda f: f['snapshot'].update(plate_name=None, servings=None, prep_minutes=None, cook_minutes=None))
    add(lambda f: f['notes'].update(fixed_version=None, notice="", notes=[]))
    add(lambda f: f['notes'].update(fixed_version=None, notice="Notice", notes=[copy.deepcopy(PAGES['version']['notes']['notes'][0])]))
    add(lambda f: f['notes'].update(fixed_version=None, notes=[copy.deepcopy(PAGES['version']['notes']['notes'][0])]*3))
    n = copy.deepcopy(PAGES['version']['notes']['notes'][0]);
    n.update(version_link=None, from_chat=False, body="", has_photo=False, choices=[])
    add(lambda f, n=n: f['notes'].update(notes=[copy.deepcopy(n)], choices=[]))
    n2 = copy.deepcopy(PAGES['version']['notes']['notes'][0]); n2.update(choices=[CHOICE("", "Whole", True)])
    add(lambda f, n=n2: f['notes'].update(notes=[copy.deepcopy(n)], choices=[CHOICE("", "Whole", False)]))
    add(lambda f: f['notes'].update(choices=[CHOICE("", "Whole", True), CHOICE("current", "This", False)]))
    add(lambda f: f['notes'].update(choices=[CHOICE("", "Whole", False), CHOICE("current", "This", True), CHOICE("x", "X", False)]))
    # note choices loop 2 with selected states; already base has 2
    OUT['version'].extend(vs)
version_variants()

# media_debug
def media_debug_variants():
    vs = []
    def add(f):
        b = copy.deepcopy(PAGES['media_debug']); f(b); vs.append(b)
    add(lambda f: f.update(error="Bad input <x>"))
    add(lambda f: f.update(runs=[]))
    add(lambda f: f.update(runs=[{"id":"only-one","url_count":1,"finished":False,"age_minutes":-1}]))
    add(lambda f: f.update(runs=[{"id":"a-b","url_count":2,"finished":True,"age_minutes":0},{"id":"c","url_count":1,"finished":False,"age_minutes":1},{"id":"-lead","url_count":3,"finished":True,"age_minutes":2}]))
    add(lambda f: f.update(runs=[{"id":"","url_count":0,"finished":False,"age_minutes":0}]))
    add(lambda f: f.update(urls_value=""))
    OUT['media_debug'].extend(vs)
media_debug_variants()

# media_debug_run
def mdrun_variants():
    vs = []
    def add(f):
        b = copy.deepcopy(PAGES['media_debug_run']); f(b); vs.append(b)
    add(lambda f: f.update(finished=True))
    add(lambda f: f.update(urls=[]))
    add(lambda f: f.update(urls=[debug_url()]))
    add(lambda f: f.update(urls=[debug_url(), debug_url(status="failed", error_message="e"), debug_url(status="extracting")]))
    add(lambda f: f.update(urls=[debug_url(status="done", warnings=[], captures=[], cards=[], error_message="err", error_settings=True)]))
    add(lambda f: f.update(urls=[debug_url(status="failed", warnings=["w"], title="", description="d", duration_seconds=None, transcript="", cleaned_recipe_text="")]))
    add(lambda f: f.update(urls=[debug_url(title="t", description="", duration_seconds=0)]))
    add(lambda f: f.update(urls=[debug_url(title="", description="", warnings=["a","b"], captures=[], cards=[])]))
    add(lambda f: f.update(urls=[debug_url(captures=[{"seconds":0,"image_url":None,"raw":"r","cleaned":None,"card":None}],
                                          cards=[{"seconds":0,"text":"c","kept":False}])]))
    add(lambda f: f.update(urls=[debug_url(captures=[
        {"seconds":0,"image_url":"/f/0","raw":"r0","cleaned":"c0","card":0},
        {"seconds":1,"image_url":None,"raw":"r1","cleaned":None,"card":None},
        {"seconds":2,"image_url":"javascript:alert(1)","raw":"r2","cleaned":"c2","card":2},
    ], cards=[{"seconds":0,"text":"a","kept":True},{"seconds":1,"text":"b","kept":False}])]))
    OUT['media_debug_run'].extend(vs)
mdrun_variants()

# media_import_run
def mi_variants():
    vs = []
    def add(f):
        b = copy.deepcopy(PAGES['media_import_run']); f(b); vs.append(b)
    add(lambda f: f.update(finished=True))
    add(lambda f: f.update(draft_url="/ai/drafts/d1"))
    add(lambda f: f.update(draft_url="/ai/drafts/d1", finished=True))
    add(lambda f: f['evidence'].update(status="failed"))
    add(lambda f: f['evidence'].update(status="failed", error_settings=True, error_message="boom"))
    add(lambda f: f.update(finished=True, evidence=debug_url(status="running", cleaned_recipe_text="", warnings=["w1","w2"])))
    add(lambda f: f.update(use_description=False, evidence=debug_url(status="running", title="", description="", cleaned_recipe_text="", warnings=["w1","w2"])))
    add(lambda f: f.update(use_audio=False, evidence=debug_url(status="running", transcript="", cleaned_recipe_text="", warnings=["w1","w2"])))
    add(lambda f: f.update(use_ocr=False, evidence=debug_url(status="running", captures=[], cleaned_recipe_text="", warnings=["w1","w2"])))
    add(lambda f: f.update(use_description=True, evidence=debug_url(status="running", title="", description="", cleaned_recipe_text="", warnings=["w1","w2"])))
    add(lambda f: f.update(use_audio=True, evidence=debug_url(status="running", transcript="", cleaned_recipe_text="", warnings=["w1","w2"])))
    add(lambda f: f.update(use_ocr=True, evidence=debug_url(status="running", captures=[], cleaned_recipe_text="", warnings=["w1","w2"])))
    add(lambda f: f['evidence'].update(warnings=[], captures=[], cleaned_recipe_text="", transcript="", title="", description="", duration_seconds=None, error_message=""))
    add(lambda f: f['evidence'].update(warnings=["one"]))
    add(lambda f: f['evidence'].update(warnings=["a","b","c"]))
    add(lambda f: f['evidence'].update(captures=[{"seconds":0,"image_url":None,"raw":"raw","cleaned":None,"card":None}]))
    add(lambda f: f['evidence'].update(captures=[
        {"seconds":0,"image_url":"/f/0","raw":"raw0","cleaned":"clean0","card":0},
        {"seconds":1,"image_url":None,"raw":"raw1","cleaned":None,"card":None},
        {"seconds":2,"image_url":"javascript:alert(1)","raw":"raw2","cleaned":"clean2","card":2},
    ]))
    add(lambda f: f.update(sources=[]))
    add(lambda f: f.update(sources=[{"key":"description","label":"Caption","state":"none","detail":""}]))
    add(lambda f: f.update(sources=[
        {"key":"description","label":"Caption","state":"found","detail":"a"},
        {"key":"audio","label":"Speech","state":"none","detail":"b"},
        {"key":"ocr","label":"On-screen","state":"skipped","detail":"c"},
    ]))
    add(lambda f: f['evidence'].update(source_url="https://example.com/a b?q=x y"))
    OUT['media_import_run'].extend(vs)
mi_variants()

# onboarding
def onboarding_variants():
    vs = []
    def add(f):
        b = copy.deepcopy(PAGES['onboarding']); f(b); vs.append(b)
    for kind in ["codex", "claude", "key", "other"]:
        add(lambda f, k=kind: f.update(view="success", success_kind=k))
    add(lambda f: f.update(view="success", success_kind="codex", active_summary=""))
    add(lambda f: f.update(view="api-key", notice="", error=""))
    add(lambda f: f.update(view="api-key", presets=[], selected_preset="", custom_base_url="", custom_model=""))
    add(lambda f: f.update(view="api-key", presets=[{"key":"only","label":"Only","spec":"openai","base_url":"","default_model":"m","custom":False}], selected_preset="only"))
    add(lambda f: f.update(view="api-key", presets=[
        {"key":"a","label":"A","spec":"openai","base_url":"","default_model":"m","custom":False},
        {"key":"b","label":"B","spec":"openai-compatible","base_url":"","default_model":"","custom":True},
    ], selected_preset="b"))
    add(lambda f: f.update(view="choose", ai_ready=False, notice="", error=""))
    add(lambda f: f.update(view="choose", shared_ai_owner="bob"))
    add(lambda f: f.update(view="choose", shared_ai_owner="bob", ai_ready=False))
    add(lambda f: f.update(view="choose", active_provider="claude"))
    add(lambda f: f.update(view="choose", active_provider="other"))
    add(lambda f: f.update(view="choose", ai_ready=False, codex_refused=True, codex_authorised=False))
    add(lambda f: f.update(view="choose", ai_ready=False, claude_refused=True, claude_authorised=False))
    add(lambda f: f.update(view="choose", ai_ready=False, claude_refused=False, claude_authorised=True))
    add(lambda f: f.update(view="choose", ai_ready=False, codex_refused=False, codex_authorised=False))
    add(lambda f: f.update(view="choose", api_key_active=True, endpoint_count=2))
    add(lambda f: f.update(view="choose", api_key_active=False, endpoint_count=2))
    add(lambda f: f.update(view="choose", endpoint_count=0, api_key_active=False))
    add(lambda f: f.update(view="choose", endpoint_count=1))
    add(lambda f: f.update(view="choose", notice="Hi", error="Bad"))
    add(lambda f: f.update(view="choose", ai_ready=False, shared_ai_owner="", active_provider="pi", codex_refused=False, codex_authorised=True, claude_refused=False, claude_authorised=True))
    OUT['onboarding'].extend(vs)
onboarding_variants()

# account_delete
OUT['account_delete'] += [
    with_menu({"username": "alice", "sharing": []}),
    with_menu({"username": "alice", "sharing": ["bob", "carol"]}),
    with_menu({"username": "alice", "sharing": ["bob", "carol", "dave"]}),
    {"account_menu": None, "username": "alice", "sharing": ["bob"]},
]
# account_new
OUT['account_new'] += [
    with_menu({"error": "Bad name <x>", "username": "bob"}),
    {"account_menu": None, "error": "", "username": "alice"},
]
# add_recipe
ar_vs = []
for desc in [False, True]:
    for audio in [False, True]:
        for ocr in [False, True]:
            ar_vs.append(with_menu({"error": "", "guidance": "g", "search_grounding": True, "prompt": "p",
                                    "use_description": desc, "use_audio": audio, "use_ocr": ocr, "cleaner_configured": True}))
for f in ar_vs: OUT['add_recipe'].append(f)
OUT['add_recipe'] += [
    with_menu({"error": "No AI", "guidance": "g", "search_grounding": False, "prompt": "p", "use_description": True, "use_audio": True, "use_ocr": True, "cleaner_configured": False}),
    {"account_menu": None, "error": "", "guidance": "g", "search_grounding": True, "prompt": "p", "use_description": True, "use_audio": True, "use_ocr": True, "cleaner_configured": True},
]
# claude_authorise
OUT['claude_authorise'] += [
    with_menu({"flow_id": "f2", "url": "https://claude.ai/oauth", "expires_minutes": 0, "error": "Bad", "onboarding": True}),
    with_menu({"flow_id": "f3", "url": "javascript:alert(1)", "expires_minutes": 5, "error": "", "onboarding": False}),
    {"account_menu": None, "flow_id": "f4", "url": "https://claude.ai/oauth", "expires_minutes": 5, "error": "", "onboarding": False},
]
# codex_authorise
OUT['codex_authorise'] += [
    with_menu({"flow_id": "f2", "user_code": "U", "verification_uri": "https://chatgpt.com/codex/device", "interval_seconds": 0, "expires_seconds": 0, "onboarding": True, "failed": True, "message": "Failed <x>", "notice": "Waiting"}),
    with_menu({"flow_id": "f3", "user_code": "U", "verification_uri": "javascript:alert(1)", "interval_seconds": 5, "expires_seconds": 600, "onboarding": False, "failed": False, "message": "", "notice": "Notice"}),
    with_menu({"flow_id": "f4", "user_code": "U", "verification_uri": "https://chatgpt.com/codex/device", "interval_seconds": 5, "expires_seconds": 600, "onboarding": True, "failed": False, "message": "", "notice": ""}),
    with_menu({"flow_id": "f5", "user_code": "U", "verification_uri": "https://chatgpt.com/codex/device", "interval_seconds": 5, "expires_seconds": 600, "onboarding": False, "failed": True, "message": "M", "notice": ""}),
    {"account_menu": None, "flow_id": "f6", "user_code": "U", "verification_uri": "https://chatgpt.com/codex/device", "interval_seconds": 5, "expires_seconds": 600, "onboarding": False, "failed": False, "message": "", "notice": ""},
]
# delete
OUT['delete'] += [
    with_menu({"recipe": dict(RECIPE, plate_name="")}),
    {"account_menu": None, "recipe": copy.deepcopy(RECIPE)},
]
# display
for mode in ["auto", "colour", "eink", "other"]:
    for kindle in [False, True]:
        for saved in [False, True]:
            OUT['display'].append(with_menu({"mode": mode, "kindle": kindle, "saved": saved}))
OUT['display'].append({"account_menu": None, "mode": "auto", "kindle": False, "saved": False})
# draft_expired
OUT['draft_expired'].append({"account_menu": None})
# email
for ver in ["", "v@example.com"]:
    for pend in ["", "p@example.com"]:
        for err in ["", "Bad email <x>"]:
            OUT['email'].append(with_menu({"status": {"verified": ver, "pending": pend}, "email": "e@example.com", "error": err}))
OUT['email'].append({"account_menu": None, "status": {"verified": "", "pending": ""}, "email": "", "error": ""})
# error
OUT['error'] += [
    with_menu({"heading": "Oops", "message": "Bad", "settings_link": True}),
    {"account_menu": None, "heading": "Oops", "message": "Bad", "settings_link": False},
]
# invite
for state in ["gone", "declined", "accept", "own", "member", "other_group", "other"]:
    for recovery in [False, True]:
        OUT['invite'].append({"token": "t", "inviter": "alice", "state": state, "viewer": "bob",
                              "error": "" if recovery else "Bad <x>", "username": "new", "recovery": recovery, "email": "e@example.com"})
# library_data
for total in [0, 1, 2]:
    for errs in [[], ["bad"], ["bad one", "bad two", "bad three"]]:
        for notice in ["", "Imported 2 recipes."]:
            OUT['library_data'].append(with_menu({"total": total, "notice": notice, "errors": errs}))
OUT['library_data'].append({"account_menu": None, "total": 0, "notice": "", "errors": []})
# login
for adding in [False, True]:
    for username in ["", "alice"]:
        for error in ["", "Wrong password"]:
            for forgot in [False, True]:
                for notice in ["", "Account deleted."]:
                    OUT['login'].append({"error": error, "username": username, "next": "/x", "adding": adding, "forgot": forgot, "notice": notice})
# password_reset
OUT['password_reset'] += [
    with_menu({"error": "Too short"}),
    {"account_menu": None, "error": ""},
]
# recovery
for state in ["forgot", "sent", "reset", "verify", "verified", "verify_expired", "other"]:
    for err in ["", "Bad token <x>"]:
        OUT['recovery'].append({"state": state, "token": "tok", "error": err})
# setup
OUT['setup'] += [
    {"error": "Bad password", "username": "alice"},
    {"error": "", "username": "alice"},
]

# hostile fixtures for each generated page (draft_expired included)
for page in list(PAGES.keys()):
    if page == "draft_expired":
        # hostile text lives in account_menu
        add_hostile(page)
    else:
        add_hostile(page)


# ---- supplemental branch/loop fixtures for recipe/settings/onboarding/etc ----
# (These live beside the original recipe/settings fixtures; recipe and settings
# have no other generator in this repo, so the extras are written here.)
def write_recipe_settings_extras():
    rdir = FIX / "recipe"; sdir = FIX / "settings"
    for old in rdir.glob("extra_*.json"): old.unlink()
    for old in sdir.glob("extra_*.json"): old.unlink()
    rbase = json.loads((rdir / "0000.json").read_text())
    sbase = json.loads((sdir / "0000.json").read_text())
    def rc():
        return copy.deepcopy(rbase)
    def sc():
        return copy.deepcopy(sbase)
    rextras = []
    def radd(f):
        x = rc(); f(x); rextras.append(x)
    # Chart view matrix and branches
    def chart_none(x):
        x["chart_view"] = True; x["chat"] = None
    radd(chart_none)
    def chart_chat_closed(x):
        x["chart_view"] = True
        x["chat"]["open"] = False
    radd(chart_chat_closed)
    def chart_empty(x):
        x["chart_view"] = True
        x["chart"]["detail"] = None; x["chart"]["step_count"] = 0
        x["chart"]["cells"] = []; x["chart"]["leaves"] = []; x["chart"]["unlinked"] = []
    radd(chart_empty)
    def chart_one(x):
        x["chart_view"] = True
        x["chart"]["detail"] = None; x["chart"]["step_count"] = 1
        x["chart"]["leaves"] = [{"label": "Eggs", "row": 0, "active": True, "dimmed": False}]
        x["chart"]["cells"] = [{"step": 0, "label": "Whisk", "row": 0, "span": 1, "active": True, "dimmed": False, "href": "/recipes/r1?view=chart&step=1"}]
        x["chart"]["unlinked"] = ["salt", "pepper"]
    radd(chart_one)
    def chart_detail_empty(x):
        x["chart_view"] = True
        d = x["chart"]["detail"]
        d["additions"] = []; d["timer_seconds"] = 0
        d["has_previous"] = False; d["has_next"] = True; d["moment"] = None
    radd(chart_detail_empty)
    def chart_detail_one(x):
        x["chart_view"] = True
        d = x["chart"]["detail"]
        d["additions"] = ["one"]; d["timer_seconds"] = 10
        d["has_previous"] = True; d["has_next"] = False
        d["moment"] = {"label": "0:12", "source": "spoken", "stills": ["/recipes/r1/still/1"]}
    radd(chart_detail_one)
    def chart_detail_many(x):
        x["chart_view"] = True
        d = x["chart"]["detail"]
        d["additions"] = ["a", "b"]; d["timer_seconds"] = 125
        d["has_previous"] = False; d["has_next"] = False
        d["moment"] = {"label": "0:12", "source": "spoken", "stills": []}
    radd(chart_detail_many)
    # scale.links loop one, filing option loops one
    def loops_one(x):
        x["scale"]["original"] = 4; x["scale"]["serves"] = 4
        x["scale"]["options"] = []; x["scale"]["query"] = ""
        x["filing"]["folder"]["options"] = [{"slug": "dinner", "name": "Dinner"}]
        x["filing"]["cuisine"]["options"] = [{"slug": "french", "name": "French"}]
    radd(loops_one)
    # read-only empty lists + optional read-only ingredient
    def read_only_empty(x):
        x["shared_by"] = "bob"; x["ingredients"] = []; x["steps"] = []
    radd(read_only_empty)
    def read_only_optional(x):
        x["shared_by"] = "bob"
        x["ingredients"] = [x["ingredients"][0]]
        x["ingredients"][0]["optional"] = True
    radd(read_only_optional)
    # no dish photo and cannot pick video frames
    def no_photo_no_pick(x):
        x["has_photo"] = False; x["recipe"]["has_photo"] = False
        x["can_pick_video_frames"] = False; x["thumb_state"] = "idle"
    radd(no_photo_no_pick)
    # one block / one step loops and two step ingredients (many)
    def one_block_step(x):
        x["ingredients"] = [x["ingredients"][0]]
        st = x["steps"][0]
        st["ingredients"] = ["2 eggs", "200 g flour"]
        x["steps"] = [st]
        x["thumb_options"] = [{"index": 0, "seconds": 3}]
    radd(one_block_step)
    # choosing state with none and one thumb options
    def choosing_none(x):
        x["thumb_state"] = "choosing"; x["thumb_options"] = []
    radd(choosing_none)
    def choosing_one(x):
        x["thumb_state"] = "choosing"; x["thumb_options"] = [{"index": 0, "seconds": 3}]
    radd(choosing_one)
    # chat: one message
    def chat_one_message(x):
        chat = x["chat"]; chat["open"] = True
        chat["messages"] = [chat["messages"][0]]
    radd(chat_one_message)
    # chat proposal: empty words in an item, two details, two steps
    def proposal_wordless(x):
        chat = x["chat"]; chat["open"] = True
        msg = chat["messages"][2]
        msg["change_state"] = "ready"; msg["proposal"]["details"] = []
        item = copy.deepcopy(msg["proposal"]["ingredients"][0])
        item["kind"] = "changed"; item["words"] = []; item["uses"] = []; item["place"] = ""; item["moved_from"] = ""
        msg["proposal"]["ingredients"] = [item]
        msg["proposal"]["steps"] = []
        chat["messages"] = [msg]
    radd(proposal_wordless)
    def proposal_many(x):
        chat = x["chat"]; chat["open"] = True
        msg = chat["messages"][2]
        msg["change_state"] = "ready"; msg["proposal"]["stale"] = False
        d = msg["proposal"]["details"][0]
        msg["proposal"]["details"] = [copy.deepcopy(d), copy.deepcopy(d)]
        st = msg["proposal"]["steps"][0]
        msg["proposal"]["steps"] = [copy.deepcopy(st), copy.deepcopy(st)]
        chat["messages"] = [msg]
    radd(proposal_many)
    # notes: fixed_version None with empty / one choice
    def notes_choices_empty(x):
        x["notes"]["fixed_version"] = None; x["notes"]["choices"] = []
    radd(notes_choices_empty)
    def notes_choices_one(x):
        x["notes"]["fixed_version"] = None
        x["notes"]["choices"] = [x["notes"]["choices"][0]]
    radd(notes_choices_one)
    # extreme numeric values (Rust release wraps; Blood must not trap or differ)
    def extremes(x):
        mx = 9223372036854775807
        mn = -9223372036854775808
        x["recipe"]["servings"] = mx
        x["recipe"]["prep_minutes"] = mx
        x["recipe"]["cook_minutes"] = mx
        x["scale"]["original"] = mn
        x["scale"]["serves"] = mx
        x["scale"]["options"] = [mn, 0, mx]
        x["chart"]["step_count"] = mx
        for c in x["chart"]["cells"]:
            c["step"] = mx; c["row"] = mx; c["span"] = mx
        for l in x["chart"]["leaves"]:
            l["row"] = mx
        if x["chart"]["detail"]:
            x["chart"]["detail"]["step"] = mx
            x["chart"]["detail"]["timer_seconds"] = mx
        x["active_version"] = mn
        for v in x["versions"]:
            v["version"] = mx
        for b in x["ingredients"]:
            b["position"] = mx
        for st in x["steps"]:
            st["block"]["position"] = mn
    radd(extremes)
    # account menu others many for base loop
    def menu_many(x):
        x["account_menu"]["others"] = [
            {"id": "u2", "username": "bob", "initial": "B"},
            {"id": "u3", "username": "carol", "initial": "C"},
        ]
    radd(menu_many)
    # two ingredients same minimal? no; base has 2. Ensure starting fixture 0000 has no photo etc; fine.
    for i, fx in enumerate(rextras):
        (rdir / f"extra_{i:02d}.json").write_text(json.dumps(fx, ensure_ascii=False, indent=1) + "\n")

    sextras = []
    def sadd(f):
        x = sc(); f(x); sextras.append(x)
    def settings_many(x):
        x["codex_authorised"] = True; x["codex_selected"] = False
        x["claude_authorised"] = True
        x["uses_shared_ai"] = False
        x["model_options"] = [x["model_options"][0]]
        x["claude_model_options"] = [x["claude_model_options"][0]]
        x["effort_options"] = [x["effort_options"][0]]
        x["presets"] = [x["presets"][0]]
        x["web_search_providers"] = [x["web_search_providers"][0]]
        x["cleaner_model_options"] = [x["cleaner_model_options"][0], copy.deepcopy(x["cleaner_model_options"][0])]
        ep = x["endpoints"][0]
        ep2 = copy.deepcopy(ep); ep2["id"] = "ep2"; ep2["name"] = "Second"; ep2["model_options"] = ["m1"]
        ep["model_options"] = ["m1"]
        x["endpoints"] = [ep, ep2]
        g = x["group"]
        g["members"] = [{"id": "u1", "username": "alice"}, {"id": "u2", "username": "bob"}]
        g["invites"] = [
            {"id": "i1", "email": "c@example.com", "expires": "8 Jan 2026"},
            {"id": "i2", "email": "d@example.com", "expires": "9 Jan 2026"},
        ]
        g["can_grant"] = True
        g["grants"] = [
            {"id": "u2", "username": "bob", "checked": True},
            {"id": "u3", "username": "carol", "checked": False},
        ]
        g["received"] = [{"id": "u2", "username": "bob", "checked": False}]
        g["uses_own_ai"] = False
        x["devices"]["devices"] = [
            {"id": "d1", "name": "Pixel", "created": "1 Jan", "last_sync": "2 Jan"},
            {"id": "d2", "name": "Tablet", "created": "", "last_sync": "3 Jan"},
        ]
        x["cloud"] = {
            "stage": "linked", "notice": "", "error": "", "email": "a@example.com",
            "status": "Up to date", "status_error": False, "hub_notice": "",
            "devices": [
                {"name": "Laptop", "last_seen": "today", "current": True},
                {"name": "Phone", "last_seen": "yesterday", "current": False},
            ],
            "devices_available": True, "guard_applies": False, "guard_message": "",
            "key": None, "has_passphrase": True, "key_warning": "",
        }
        x["account_menu"]["others"] = [
            {"id": "u2", "username": "bob", "initial": "B"},
            {"id": "u3", "username": "carol", "initial": "C"},
        ]
    sadd(settings_many)
    def received_empty(x):
        g = x["group"]
        g["members"] = [{"id": "u1", "username": "alice"}, {"id": "u2", "username": "bob"}]
        g["received"] = []
        g["uses_own_ai"] = False
        g["invites"] = []
        g["grants"] = []
        g["can_grant"] = False
    sadd(received_empty)
    def cloud_other(x):
        x["cloud"] = {
            "stage": "other", "notice": "", "error": "", "email": "",
            "status": "", "status_error": False, "hub_notice": "",
            "devices": [], "devices_available": False, "guard_applies": False,
            "guard_message": "", "key": None, "has_passphrase": False, "key_warning": "",
        }
    sadd(cloud_other)
    for i, fx in enumerate(sextras):
        (sdir / f"extra_{i:02d}.json").write_text(json.dumps(fx, ensure_ascii=False, indent=1) + "\n")

write_recipe_settings_extras()

# extra fixtures for pages whose loop cases were not covered above
OUT["onboarding"].append(with_menu({
    "view": "choose", "success_kind": "", "active_summary": "",
    "active_provider": "pi", "ai_ready": False, "codex_authorised": False, "codex_refused": False,
    "claude_authorised": False, "claude_refused": False, "api_key_active": False, "endpoint_count": 0,
    "shared_ai_owner": "", "selected_preset": "", "custom_base_url": "", "custom_model": "",
    "notice": "", "error": "", "presets": [],
}))
OUT["media_debug_run"].append(with_menu({
    "run_id": "cards-none", "finished": True,
    "urls": [debug_url(status="done", captures=[{"seconds": 1, "image_url": "/f/1", "raw": "raw", "cleaned": "clean", "card": None}], cards=[])],
}))
# version: one ingredient / one step with two step ingredients
v1 = copy.deepcopy(PAGES["version"])
v1["snapshot"]["ingredients"] = [copy.deepcopy(v1["snapshot"]["ingredients"][0])]
v1["snapshot"]["steps"] = [{"text": "Mix.", "ingredients": ["1 egg", "2 cups"]}]
OUT["version"].append(v1)

# recipe_chat_fragment: derive from every recipe fixture with a chat drawer,
# plus 24 hostile fragment fixtures.
frag = []
recipe_dir = FIX / "recipe"
if recipe_dir.exists():
    for p in sorted(recipe_dir.glob("*.json")):
        d = json.loads(p.read_text())
        if d.get("chat") is not None:
            frag.append({"recipe": d["recipe"], "chat": d["chat"]})
base_frag = {
    "recipe": copy.deepcopy(RECIPE),
    "chat": {
        "open": True,
        "messages": [
            {"id": "m1", "role": "user", "content": "Can I use oat milk?", "status": "done", "change_state": "", "change_label": "", "proposal": None, "sources": [], "offer": "", "offer_state": "", "time": "1 Jan", "kept": False},
            {"id": "m2", "role": "assistant", "content": "Yes, use oat milk.", "status": "done", "change_state": "ready", "change_label": "Use oat milk", "offer": "", "offer_state": "", "proposal": {
                "details": [{"name": "Servings", "before": "4", "after": "6"}],
                "ingredients": [{"kind": "changed", "place": "", "words": [{"kind": "same", "text": "Use"}, {"kind": "del", "text": "milk"}, {"kind": "ins", "text": "oat milk"}], "uses": [{"kind": "ins", "text": "1 cup"}], "moved_from": ""}],
                "steps": [{"kind": "moved", "place": "Step 2", "words": [{"kind": "same", "text": "Cook"}], "uses": [], "moved_from": "was step 3"}],
                "summary": "1 ingredient · 1 step", "stale": False}, "sources": [copy.deepcopy(SOURCE)], "time": "1 Jan", "kept": False},
        ],
        "poll_state": "m2", "notice": "Kept in this recipe's notes.", "back": "/recipes/r1",
        "poll_url": "/recipes/r1/chat?back=%2Frecipes%2Fr1", "max_question": 500,
    },
}
for i in range(24):
    frag.append(deep_replace_strings(copy.deepcopy(base_frag), HOSTILE, [i]))
OUT["recipe_chat_fragment"] = frag

# write
for page, fixtures in OUT.items():
    if page in ("recipe", "settings"):
        continue
    d = FIX / page
    d.mkdir(parents=True, exist_ok=True)
    for f in d.glob("*.json"):
        f.unlink()
    for i, fx in enumerate(fixtures):
        (d / f"{i:04}.json").write_text(json.dumps(fx, ensure_ascii=False, indent=1) + "\n")
    print(f"wrote {len(fixtures)} {page} fixtures")
