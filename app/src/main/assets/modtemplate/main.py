#!/usr/bin/env python3
"""{{TITLE}}: {{DESCRIPTION}}

Rebanho mod. Reads the app's request on stdin and prints the screen as JSON (format in ../AGENTS.md).
Test: echo '{}' | python3 -I main.py | python3 -m json.tool
"""
import json, sys


def main():
    req = json.load(sys.stdin) if not sys.stdin.isatty() else {}
    action = req.get("action") or {}
    reply = {}
    if action.get("name") == "hello":
        reply["toast"] = f"Hello, {action.get('text') or 'world'}!"

    reply.update({
        "title": "{{TITLE}}",
        "subtitle": "{{DESCRIPTION}}",
        "sections": [{
            "title": "Start here",
            "items": [{
                "icon": "👋", "title": "This mod is still blank",
                "subtitle": "Edit main.py (or tap ✎ in the app to ask an agent).",
                "actions": [{"title": "Try it", "tone": "primary",
                             "action": {"run": "hello", "input": {"title": "Your name", "placeholder": "name"}}}],
            }],
        }],
    })
    print(json.dumps(reply))


if __name__ == "__main__":
    main()
