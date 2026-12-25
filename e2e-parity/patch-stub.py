#!/usr/bin/env python3
"""Copy the parity AI stub and add one extra fixed chat answer mode, "offer",
so the browser suite can exercise the chat's offered-change button and Undo.
Every other answer is byte-for-byte the parity stub's own behaviour."""
import sys

src, dst = sys.argv[1], sys.argv[2]
text = open(src, encoding="utf-8").read()

def replace_once(old, new, label):
    global text
    if old not in text:
        raise SystemExit(f"parity stub block not found ({label}); update e2e-parity/patch-stub.py")
    text = text.replace(old, new, 1)

replace_once(
    'let mode: { chat: string; fail: Record<string, number> } = { chat: "plain", fail: {} };',
    'let mode: { chat: string; fail: Record<string, number> } = { chat: "plain", fail: {} };\nlet offerRequest = 0;',
    "mode declaration",
)
replace_once(
    '''  if (raw.includes("cooking assistant inside a recipe app")) {
    return JSON.stringify({ reply: "Stub answer: toast it.", label: "" });
  }''',
    '''  if (raw.includes("cooking assistant inside a recipe app")) {
    if (mode.chat === "offer") {
      return JSON.stringify({ reply: "A pinch of salt would help.", label: "Salted", offer: "Add a pinch of salt" });
    }
    return JSON.stringify({ reply: "Stub answer: toast it.", label: "" });
  }''',
    "chat answer",
)
replace_once(
    '''  const done = (body.messages ?? []).filter((m: any) => m.role === "tool").length;
  if (mode.chat === "proposal") {''',
    '''  const done = (body.messages ?? []).filter((m: any) => m.role === "tool").length;
  if (mode.chat === "offer") {
    offerRequest += 1;
    if (offerRequest === 1) return null;
    if (done === 0) return [{ name: "change_details", arguments: { title: "Salted Stub Toast" } }];
    if (done === 1) return [{ name: "add_ingredient", arguments: { name: "flaky salt", quantity: "1", unit: "pinch" } }];
    return [{ name: "answer", arguments: { reply: "I added a pinch of salt.", label: "Salted" } }];
  }
  if (mode.chat === "proposal") {''',
    "chat tools",
)
replace_once(
    'else if (action === "set") mode = { ...mode, ...value };',
    'else if (action === "set") { mode = { ...mode, ...value }; offerRequest = 0; }',
    "set control",
)
open(dst, "w", encoding="utf-8").write(text)
