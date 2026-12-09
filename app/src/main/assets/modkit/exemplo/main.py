#!/usr/bin/env python3
"""Mod de exemplo do Rebanho: o computador e os agentes dele, no celular.

Mostra cada parte do formato (ver ../AGENTS.md): abas, seções, badges, toque, ações, uma ação
que pede texto, confirmação, toast, imagem e cache. Só biblioteca padrão do Python.
"""
import json, os, platform, shutil, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
CACHE = os.path.join(HERE, ".cache.json")
IMAGES = (".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic")
TONE = {"working": "working", "blocked": "blocked", "done": "done", "idle": "muted"}


def sh(*cmd, timeout=10):
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
        return r.stdout.strip() if r.returncode == 0 else ""
    except Exception:
        return ""


def terminals():
    try:
        return json.loads(sh("hc", "ls", "--json")).get("terminals", [])
    except Exception:
        return []


def machine(fresh):
    """Fatos do computador, guardados 60 s num arquivo (refresh refaz)."""
    if not fresh:
        try:
            c = json.load(open(CACHE))
            if time.time() - c["at"] < 60:
                return c["facts"]
        except Exception:
            pass
    disk = shutil.disk_usage(os.path.expanduser("~"))
    facts = {
        "host": platform.node().split(".")[0],
        "system": f"{platform.system()} {platform.release()}",
        "load": " / ".join(f"{x:.1f}" for x in os.getloadavg()),
        "disk_free": round(disk.free / 1e9), "disk_total": round(disk.total / 1e9),
        "battery": sh("pmset", "-g", "batt").splitlines()[-1].split("\t")[-1].split(";")[0:2] if sys.platform == "darwin" else None,
    }
    json.dump({"at": time.time(), "facts": facts}, open(CACHE, "w"))
    return facts


def machine_items(f):
    free = f["disk_free"] / max(1, f["disk_total"])
    items = [
        {"icon": "💻", "title": f["host"], "subtitle": f["system"], "detail": f"carga {f['load']}"},
        {"icon": "💾", "title": f"{f['disk_free']} GB livres", "subtitle": f"de {f['disk_total']} GB",
         "badge": {"text": f"{round(free * 100)}%", "tone": "error" if free < 0.1 else "blocked" if free < 0.2 else "done"}},
    ]
    if f.get("battery"):
        pct = f["battery"][0].strip()
        items.append({"icon": "🔋", "title": f"Bateria {pct}", "subtitle": f["battery"][1].strip() if len(f["battery"]) > 1 else ""})
    return items


def download_items():
    folder = os.path.expanduser("~/Downloads")
    try:
        files = sorted((os.path.join(folder, n) for n in os.listdir(folder) if not n.startswith(".")), key=os.path.getmtime, reverse=True)[:8]
    except Exception:
        return []
    out = []
    for p in files:
        image = p.lower().endswith(IMAGES)
        out.append({
            "icon": "🖼" if image else "📄", "title": os.path.basename(p),
            "subtitle": time.strftime("%d/%m %H:%M", time.localtime(os.path.getmtime(p))),
            # Imagens abrem no celular; outros arquivos copiam o caminho.
            "tap": {"image": p} if image else {"copy": p},
        })
    return out


def agent_items():
    out = []
    for t in terminals():
        if t.get("state") != "live" or not t.get("agent"):
            continue
        status = t.get("status") or "idle"
        out.append({
            "icon": "🤖" if t["agent"] in ("claude-code", "codex", "gemini") else "⌨️", "title": t.get("name") or t.get("where") or t["address"],
            "subtitle": f"{t['agent']} · {t['address']}", "detail": t.get("cwd", "").replace(os.path.expanduser("~"), "~"),
            "badge": {"text": status, "tone": TONE.get(status, "muted")},
            "tap": {"terminal": t["address"]},
            "actions": [
                {"title": "Abrir", "tone": "primary", "action": {"terminal": t["address"]}},
                {"title": "Mandar texto", "action": {"run": "send", "args": {"terminal": t["address"]},
                                                     "input": {"title": f"Mandar para {t['address']}", "placeholder": "texto (vai com Enter)"}}},
                {"title": "Interromper", "action": {"run": "interrupt", "args": {"terminal": t["address"]},
                                                    "confirm": f"Mandar Ctrl+C para {t['address']}?"}},
            ],
        })
    return out


def main():
    req = json.load(sys.stdin) if not sys.stdin.isatty() else {}
    action = req.get("action") or {}
    name, args = action.get("name"), action.get("args") or {}
    reply = {}

    if name == "send" and action.get("text"):
        ok = subprocess.run(["hc", "send", args["terminal"], action["text"]], capture_output=True).returncode == 0
        reply["toast"] = "Enviado" if ok else "Não deu para enviar"
    elif name == "interrupt":
        ok = subprocess.run(["hc", "interrupt", args["terminal"]], capture_output=True).returncode == 0
        reply["toast"] = "Ctrl+C enviado" if ok else "Não deu"

    tab = req.get("tab") or "mac"
    if tab == "agents":
        items = agent_items()
        sections = [{"title": "Terminais vivos", "items": items, "empty": "Nenhum terminal rodando."}]
        subtitle = f"{len(items)} terminais"
    else:
        tab = "mac"
        facts = machine(fresh=name == "refresh")
        sections = [
            {"title": "Este computador", "items": machine_items(facts)},
            {"title": "Downloads recentes", "items": download_items(), "empty": "Pasta vazia."},
        ]
        subtitle = facts["host"]

    reply.update({
        "title": "Meu Mac", "subtitle": subtitle, "tab": tab,
        "tabs": [{"id": "mac", "title": "Computador"}, {"id": "agents", "title": "Terminais"}],
        "note": "Mod de exemplo: veja exemplo/main.py e AGENTS.md para fazer o seu." if tab == "mac" else None,
        "sections": sections,
    })
    print(json.dumps({k: v for k, v in reply.items() if v is not None}))


if __name__ == "__main__":
    main()
