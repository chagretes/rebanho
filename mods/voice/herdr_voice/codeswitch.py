"""English words inside a Portuguese answer ("fiz o deploy da branch"): Kokoro reads its text with one
language's rules, so those words came out Portuguese-sounding ("release" heard as "Heliazzi"). The text
is cut into runs of Portuguese and English words, each run is phonemized with its own language, and the
phonemes go to Kokoro in the same Portuguese voice."""

from __future__ import annotations

import re

# Words an agent says in English while speaking Portuguese. Portuguese homographs are left out
# ("a", "de", "no", "pop"...). Lower case.
ENGLISH = set("""
api app apps backend bot bots branch branches browser bug bugs build builds cache callback changelog
check checkout ci cluster commit commits config container crash crashes dashboard database deadline debug
deploy deploys diff docker endpoint endpoints feature features feedback fix fixes flag flags framework
frontend gateway github gitlab hotfix issue issues job jobs key keys label labels layout lint log login
logs logout main master merge merged mock mocks namespace node offline online pipeline pipelines player
players plugin pod pods prompt prompts pull push pushed query queue rebase release releases repo request
requests review reviews rollback rollout runner runtime script scripts server servers setup sprint staging
stash store stream switch tag tags task tasks test tests thread ticket tickets timeout token tokens update
updates upload user users view webhook workflow workflows worktree
""".split())

_TOKEN = re.compile(r"\w+|[^\w\s]+|\s+")
_ENGLISH_LOOK = re.compile(r"[wky]|th|sh|ing$|tion$", re.IGNORECASE)  # rare in Portuguese words


def is_english(word: str) -> bool:
    w = word.lower()
    if w in ENGLISH:
        return True
    return word.isascii() and len(w) > 2 and not w.isdigit() and bool(_ENGLISH_LOOK.search(w))


def runs(text: str) -> list[tuple[str, str]]:
    """[(lang, text)]: consecutive words of one language together, spaces and punctuation kept in place."""
    out: list[tuple[str, str]] = []
    gap = ""  # spaces and punctuation since the last word: they go with the next word's run
    for token in _TOKEN.findall(text):
        if not token[0].isalnum():
            gap += token
            continue
        lang = "en" if is_english(token) else "pt"
        if out and out[-1][0] == lang:
            out[-1] = (lang, out[-1][1] + gap + token)
        elif out and out[-1][0] == "pt" and lang == "en":
            out[-1] = ("pt", out[-1][1] + gap)
            out.append((lang, token))
        else:
            out.append((lang, gap + token))
        gap = ""
    if gap:
        out.append(("pt", gap))
    return out


def has_english(text: str) -> bool:
    return any(lang == "en" for lang, _ in runs(text))
