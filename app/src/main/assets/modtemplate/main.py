#!/usr/bin/env python3
"""{{TITLE}}: {{DESCRIPTION}}

Mod do Rebanho. Lê o pedido do app no stdin e imprime a tela em JSON (formato em ../AGENTS.md).
Teste: echo '{}' | python3 -I main.py | python3 -m json.tool
"""
import json, sys


def main():
    req = json.load(sys.stdin) if not sys.stdin.isatty() else {}
    action = req.get("action") or {}
    reply = {}
    if action.get("name") == "hello":
        reply["toast"] = f"Olá, {action.get('text') or 'mundo'}!"

    reply.update({
        "title": "{{TITLE}}",
        "subtitle": "{{DESCRIPTION}}",
        "sections": [{
            "title": "Comece aqui",
            "items": [{
                "icon": "👋", "title": "Este mod ainda está em branco",
                "subtitle": "Edite main.py (ou toque em ✎ no app para pedir a um agente).",
                "actions": [{"title": "Testar", "tone": "primary",
                             "action": {"run": "hello", "input": {"title": "Seu nome", "placeholder": "nome"}}}],
            }],
        }],
    })
    print(json.dumps(reply))


if __name__ == "__main__":
    main()
