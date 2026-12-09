#!/usr/bin/env python3
"""Rebanho example mod: this computer and its agents, on the phone.

Shows every part of the format (see ../AGENTS.md): tabs, sections, badges, tap, actions, an action
that asks for text, confirmation, toast, image, cache, and answering in the request's `locale`.
Python standard library only.
"""
import json, os, platform, shutil, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
CACHE = os.path.join(HERE, ".cache.json")
IMAGES = (".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic")
TONE = {"working": "working", "blocked": "blocked", "done": "done", "idle": "muted"}

# The text the person sees, by language (the part of `locale` before the "-"). English is the fallback.
TEXT = {
    "en": {
        "title": "My Mac", "tab_mac": "Computer", "tab_agents": "Terminals",
        "this_computer": "This computer", "downloads": "Recent downloads", "empty_folder": "Folder is empty.",
        "live": "Live terminals", "no_terminals": "No terminals running.", "terminals": "{n} terminals",
        "load": "load {x}", "free": "{n} GB free", "of": "of {n} GB", "battery": "Battery {x}",
        "open": "Open", "send": "Send text", "send_to": "Send to {t}", "send_hint": "text (sent with Enter)",
        "interrupt": "Interrupt", "interrupt_q": "Send Ctrl+C to {t}?",
        "sent": "Sent", "send_failed": "Couldn't send", "ctrl_c": "Ctrl+C sent", "failed": "Didn't work",
        "note": "Example mod: see exemplo/main.py and AGENTS.md to make your own.", "date": "%m/%d %H:%M",
    },
    "pt": {
        "title": "Meu Mac", "tab_mac": "Computador", "tab_agents": "Terminais",
        "this_computer": "Este computador", "downloads": "Downloads recentes", "empty_folder": "Pasta vazia.",
        "live": "Terminais vivos", "no_terminals": "Nenhum terminal rodando.", "terminals": "{n} terminais",
        "load": "carga {x}", "free": "{n} GB livres", "of": "de {n} GB", "battery": "Bateria {x}",
        "open": "Abrir", "send": "Mandar texto", "send_to": "Mandar para {t}", "send_hint": "texto (vai com Enter)",
        "interrupt": "Interromper", "interrupt_q": "Mandar Ctrl+C para {t}?",
        "sent": "Enviado", "send_failed": "Não deu para enviar", "ctrl_c": "Ctrl+C enviado", "failed": "Não deu",
        "note": "Mod de exemplo: veja exemplo/main.py e AGENTS.md para fazer o seu.", "date": "%d/%m %H:%M",
    },
    "es": {
        "title": "Mi Mac", "tab_mac": "Ordenador", "tab_agents": "Terminales",
        "this_computer": "Este ordenador", "downloads": "Descargas recientes", "empty_folder": "Carpeta vacía.",
        "live": "Terminales activas", "no_terminals": "Ninguna terminal en marcha.", "terminals": "{n} terminales",
        "load": "carga {x}", "free": "{n} GB libres", "of": "de {n} GB", "battery": "Batería {x}",
        "open": "Abrir", "send": "Enviar texto", "send_to": "Enviar a {t}", "send_hint": "texto (se envía con Enter)",
        "interrupt": "Interrumpir", "interrupt_q": "¿Enviar Ctrl+C a {t}?",
        "sent": "Enviado", "send_failed": "No se pudo enviar", "ctrl_c": "Ctrl+C enviado", "failed": "No funcionó",
        "note": "Mod de ejemplo: mira exemplo/main.py y AGENTS.md para hacer el tuyo.", "date": "%d/%m %H:%M",
    },
}


def texts(req):
    lang = str(req.get("locale") or "en").split("-")[0].lower()
    return TEXT.get(lang, TEXT["en"])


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
    """Facts about the computer, kept 60 s in a file (refresh refetches)."""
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


def machine_items(f, T):
    free = f["disk_free"] / max(1, f["disk_total"])
    items = [
        {"icon": "💻", "title": f["host"], "subtitle": f["system"], "detail": T["load"].format(x=f["load"])},
        {"icon": "💾", "title": T["free"].format(n=f["disk_free"]), "subtitle": T["of"].format(n=f["disk_total"]),
         "badge": {"text": f"{round(free * 100)}%", "tone": "error" if free < 0.1 else "blocked" if free < 0.2 else "done"}},
    ]
    if f.get("battery"):
        pct = f["battery"][0].strip()
        items.append({"icon": "🔋", "title": T["battery"].format(x=pct), "subtitle": f["battery"][1].strip() if len(f["battery"]) > 1 else ""})
    return items


def download_items(T):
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
            "subtitle": time.strftime(T["date"], time.localtime(os.path.getmtime(p))),
            # Images open on the phone; other files copy their path.
            "tap": {"image": p} if image else {"copy": p},
        })
    return out


def agent_items(T):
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
                {"title": T["open"], "tone": "primary", "action": {"terminal": t["address"]}},
                {"title": T["send"], "action": {"run": "send", "args": {"terminal": t["address"]},
                                                "input": {"title": T["send_to"].format(t=t["address"]), "placeholder": T["send_hint"]}}},
                {"title": T["interrupt"], "action": {"run": "interrupt", "args": {"terminal": t["address"]},
                                                     "confirm": T["interrupt_q"].format(t=t["address"])}},
            ],
        })
    return out


def main():
    req = json.load(sys.stdin) if not sys.stdin.isatty() else {}
    T = texts(req)
    action = req.get("action") or {}
    name, args = action.get("name"), action.get("args") or {}
    reply = {}

    if name == "send" and action.get("text"):
        ok = subprocess.run(["hc", "send", args["terminal"], action["text"]], capture_output=True).returncode == 0
        reply["toast"] = T["sent"] if ok else T["send_failed"]
    elif name == "interrupt":
        ok = subprocess.run(["hc", "interrupt", args["terminal"]], capture_output=True).returncode == 0
        reply["toast"] = T["ctrl_c"] if ok else T["failed"]

    tab = req.get("tab") or "mac"
    if tab == "agents":
        items = agent_items(T)
        sections = [{"title": T["live"], "items": items, "empty": T["no_terminals"]}]
        subtitle = T["terminals"].format(n=len(items))
    else:
        tab = "mac"
        facts = machine(fresh=name == "refresh")
        sections = [
            {"title": T["this_computer"], "items": machine_items(facts, T)},
            {"title": T["downloads"], "items": download_items(T), "empty": T["empty_folder"]},
        ]
        subtitle = facts["host"]

    reply.update({
        "title": T["title"], "subtitle": subtitle, "tab": tab,
        "tabs": [{"id": "mac", "title": T["tab_mac"]}, {"id": "agents", "title": T["tab_agents"]}],
        "note": T["note"] if tab == "mac" else None,
        "sections": sections,
    })
    print(json.dumps({k: v for k, v in reply.items() if v is not None}))


if __name__ == "__main__":
    main()
