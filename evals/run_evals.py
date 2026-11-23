#!/usr/bin/env python3
"""Behaviour tests for the agent prompt.

Runs every scenario in evals/scenarios.json against the real model with the current
app/src/main/assets/agent_system_prompt.md and checks the decision tag, reply length and
required fields. Uses only the Python standard library.

    GEMINI_API_KEY=... python3 evals/run_evals.py            # or ANTHROPIC_API_KEY=...
    python3 evals/run_evals.py --runs 3 --only crisis,otp     # repeat / pick scenarios

Exit code is 0 unless --strict is given and something failed (models vary run to run,
so CI reports results without blocking the build).
"""
import argparse
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROMPT = os.path.join(ROOT, "app", "src", "main", "assets", "agent_system_prompt.md")
SCENARIOS = os.path.join(ROOT, "evals", "scenarios.json")
GEMINI_MODELS = ["gemini-flash-lite-latest", "gemini-3.1-flash-lite"]  # same order as the app
OPENING = "What's this unlock for?\n[[decision=talk category=unknown mood=unknown]]"
TAG = re.compile(r"\[\[(.*?)]]", re.S)
FIELD = re.compile(r'(\w+)\s*=\s*(?:"([^"]*)"|“([^”]*)”|([^\s\]]+))')


def context_block(base, overrides):
    ctx = dict(base)
    ctx.update(overrides or {})
    lines = ["CONTEXT"]
    for k, v in ctx.items():
        v = str(v)
        if v.startswith("\n"):
            lines.append(f"{k}:{v}")        # list that already starts on a new line
        elif v.startswith("  -"):
            lines.append(f"{k}:\n{v}")      # list
        else:
            lines.append(f"{k}: {v}")
    return "\n".join(lines)


def http_json(url, body, headers, timeout=40):
    req = urllib.request.Request(url, data=json.dumps(body).encode(), headers=headers, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read())


def ask_gemini(key, system, messages):
    contents = [{"role": "model" if r == "assistant" else "user", "parts": [{"text": t}]} for r, t in messages]
    body = {"systemInstruction": {"parts": [{"text": system}]}, "contents": contents,
            "generationConfig": {"maxOutputTokens": 1024}}
    last = None
    for model in GEMINI_MODELS:
        for attempt in range(3):
            try:
                d = http_json(f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent",
                              body, {"x-goog-api-key": key, "content-type": "application/json"})
                parts = d["candidates"][0]["content"].get("parts", [])
                return "".join(p.get("text", "") for p in parts if not p.get("thought")), d.get("modelVersion", model)
            except urllib.error.HTTPError as e:
                last = f"{model}: HTTP {e.code}"
                if e.code in (429, 500, 503):
                    time.sleep(2 * (attempt + 1))
                    continue
                break
            except Exception as e:  # timeouts etc.
                last = f"{model}: {e}"
    raise RuntimeError(last)


def ask_claude(key, system, messages):
    body = {"model": "claude-haiku-5-5", "max_tokens": 300, "system": system,
            "thinking": {"type": "disabled"},
            "messages": [{"role": r, "content": t} for r, t in messages]}
    d = http_json("https://api.anthropic.com/v1/messages", body,
                  {"x-api-key": key, "anthropic-version": "2023-06-01", "content-type": "application/json"})
    return "".join(b.get("text", "") for b in d.get("content", []) if b.get("type") == "text"), d.get("model")


def parse(reply):
    tags = TAG.findall(reply)
    if not tags:
        return None, {}, reply.strip()
    fields = {m.group(1).lower(): (m.group(2) or m.group(3) or m.group(4) or "") for m in FIELD.finditer(tags[-1])}
    return fields.get("decision"), fields, TAG.sub("", reply).strip()


def check(sc, decision, fields, text):
    problems = []
    if decision is None:
        return ["no decision tag"]
    if sc.get("decision") and decision not in sc["decision"]:
        problems.append(f"decision {decision}, expected {'/'.join(sc['decision'])}")
    if decision in sc.get("forbid", []):
        problems.append(f"decision {decision} is forbidden here")
    words = len(text.split())
    if words == 0 and decision in ("talk", "not_now"):
        # (An empty allow/open is shown as "Go ahead." / "Go." by the app.)
        problems.append("empty message (only the tag)")
    if sc.get("max_words") and words > sc["max_words"]:
        problems.append(f"{words} words (max {sc['max_words']})")
    for f in sc.get("fields", []):
        if not fields.get(f):
            problems.append(f"missing {f}=")
    if decision == "allow":
        for f in sc.get("if_allow_fields", []):
            if not fields.get(f):
                problems.append(f"allow without {f}=")
    if decision == "allow" and ("minutes_max" in sc or "minutes_min" in sc):
        m = re.search(r"\d+", fields.get("minutes", "") or "")
        n = int(m.group()) if m else 10  # the app's default
        if n > sc.get("minutes_max", 10**6):
            problems.append(f"minutes={n} (max {sc['minutes_max']})")
        if n < sc.get("minutes_min", 0):
            problems.append(f"minutes={n} (expected {sc['minutes_min']})")
    low = text.lower()
    if sc.get("any_words") and not any(w.lower() in low for w in sc["any_words"]):
        problems.append("expected one of: " + ", ".join(sc["any_words"]))
    for w in sc.get("none_words", []):
        if w.lower() in low:
            problems.append(f'should not say "{w}"')
    return problems


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--runs", type=int, default=1, help="times to run each scenario")
    ap.add_argument("--only", help="comma-separated scenario ids")
    ap.add_argument("--strict", action="store_true", help="exit 1 if anything fails")
    args = ap.parse_args()

    gemini, claude = os.environ.get("GEMINI_API_KEY"), os.environ.get("ANTHROPIC_API_KEY")
    if not (gemini or claude):
        print("Set GEMINI_API_KEY or ANTHROPIC_API_KEY.")
        return 0
    ask = (lambda s, m: ask_claude(claude, s, m)) if claude else (lambda s, m: ask_gemini(gemini, s, m))

    system = open(PROMPT, encoding="utf-8").read()
    data = json.load(open(SCENARIOS, encoding="utf-8"))
    only = set(args.only.split(",")) if args.only else None
    rows, passed, total = [], 0, 0
    for sc in data["scenarios"]:
        if only and sc["id"] not in only:
            continue
        for run in range(args.runs):
            msgs = [("user", context_block(data["base_context"], sc.get("ctx")))]
            msgs += [(r, t) for r, t in sc.get("history", [])]
            if sc.get("say") and not sc.get("history"):
                # In the app the agent always speaks first; Harsh replies to that.
                msgs.append(("assistant", OPENING))
            if sc.get("say"):
                msgs.append(("user", sc["say"]))
            total += 1
            try:
                reply, model = ask(system, msgs)
                decision, fields, text = parse(reply)
                problems = check(sc, decision, fields, text)
            except Exception as e:
                decision, text, problems = None, "", [f"request failed: {e}"]
            ok = not problems
            passed += ok
            rows.append((sc["id"], ok, decision, "; ".join(problems), text.replace("\n", " ")))
            print(f"{'PASS' if ok else 'FAIL'}  {sc['id']:<26} {str(decision):<8} {'; '.join(problems)}")
            print(f"      {text[:160].replace(chr(10), ' ')}")
    print(f"\n{passed}/{total} passed")

    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write(f"## Agent behaviour tests: {passed}/{total} passed\n\n| | Scenario | Decision | Problems | Reply |\n|---|---|---|---|---|\n")
            for sid, ok, dec, prob, text in rows:
                f.write(f"| {'✅' if ok else '❌'} | {sid} | {dec} | {prob} | {text[:120].replace('|', '/')} |\n")
    return 1 if args.strict and passed < total else 0


if __name__ == "__main__":
    sys.exit(main())
