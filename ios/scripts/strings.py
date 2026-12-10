#!/usr/bin/env python3
"""Builds ios/Rebanho/Localizable.xcstrings from the Android app's strings (one source of truth).

Takes every key the Swift code uses as L("key") or L("key", ...), in the five languages, from
app/src/main/res/values*/strings_*.xml, plus the iOS-only strings below. Run from anywhere:
    python3 -I ios/scripts/strings.py
"""
import json
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
RES = ROOT / "app/src/main/res"
SWIFT = ROOT / "ios/Rebanho"
OUT = SWIFT / "Localizable.xcstrings"
LANGS = {"en": "values", "pt-BR": "values-pt", "es": "values-es", "fr": "values-fr", "de": "values-de"}

# Strings only the iOS app has: key -> en, pt-BR, es, fr, de.
IOS = {
    "ios_background_note": (
        "iOS closes the connection when the app is in the background; it reconnects when you come back.",
        "O iOS fecha a conexão com o app em segundo plano; ele reconecta quando você volta.",
        "iOS cierra la conexión con la app en segundo plano; se reconecta al volver.",
        "iOS ferme la connexion quand l'app est en arrière-plan ; elle se reconnecte à votre retour.",
        "iOS beendet die Verbindung, wenn die App im Hintergrund ist; sie verbindet sich wieder, wenn du zurückkommst.",
    ),
    "ios_terminal_keyboard": ("Keyboard", "Teclado", "Teclado", "Clavier", "Tastatur"),
    "ios_done": ("Done", "Pronto", "Listo", "Terminé", "Fertig"),
    "ios_retry_now": ("Try now", "Tentar agora", "Intentar ahora", "Réessayer", "Jetzt versuchen"),
}


def android_value(text):
    s = text or ""
    s = s.replace("\\'", "'").replace('\\"', '"').replace("\\n", "\n").replace("\\@", "@").replace("\\?", "?")
    # Android positional %1$s -> iOS %1$@ (numbers keep %d).
    return re.sub(r"%(\d+)\$s", r"%\1$@", s)


def load(folder):
    out = {}
    for f in sorted((RES / folder).glob("strings_*.xml")):
        for e in ET.parse(f).getroot().iter("string"):
            out[e.get("name")] = android_value("".join(e.itertext()))
    return out


def used_keys():
    keys = set()
    for f in SWIFT.rglob("*.swift"):
        keys.update(re.findall(r'\bL\("([a-z0-9_]+)"', f.read_text()))
    return keys


def main():
    tables = {lang: load(folder) for lang, folder in LANGS.items()}
    for key, values in IOS.items():
        for lang, v in zip(LANGS, values):
            tables[lang][key] = v
    keys = used_keys()
    missing = sorted(k for k in keys if k not in tables["en"])
    if missing:
        sys.exit("missing strings: " + ", ".join(missing))
    strings = {}
    for key in sorted(keys):
        locs = {}
        for lang in LANGS:
            value = tables[lang].get(key) or tables["en"][key]
            locs[lang] = {"stringUnit": {"state": "translated", "value": value}}
        strings[key] = {"extractionState": "manual", "localizations": locs}
    OUT.write_text(json.dumps({"sourceLanguage": "en", "strings": strings, "version": "1.0"}, ensure_ascii=False, indent=2) + "\n")
    print(f"{len(strings)} strings -> {OUT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
