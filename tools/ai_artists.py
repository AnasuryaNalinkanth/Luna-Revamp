"""Rebuilds app/src/main/res/raw/ai_artists.txt. Run: python tools/ai_artists.py"""
import json, re, urllib.request

AMMIT = "https://raw.githubusercontent.com/CappyT/ammit/HEAD/"
# Left out: aislist (non-commercial licence) and surasshu (no licence stated).
FREE = {"soul-over-ai", "cennoxx", "zoundhub", "loved.music", "cevval", "eyewave", "mankidev"}
HEADER = """\
# YouTube channel ids of artists whose music is made with AI, one a line. Rebuild with tools/ai_artists.py.
# Taken from Ammit (https://github.com/CappyT/ammit), GPL-3.0: only ids it calls confirmed. Its sources used here are
# Soul Over AI (https://souloverai.com) and loved.music (https://loved.music), both CC BY 4.0
# (https://creativecommons.org/licenses/by/4.0/); CennoxX/spotify-ai-blocker, zoundhub and mankidev/aimusic-blocklist,
# MIT; eye-wave/spotify-ai-blocklist, GPL-3.0; and cevvalkoala/CevvalYoutubeAIBlocklist, Unlicense. Changed: ids only.
# Some ids were found by exact name. One-word names are left out of those, but a real artist can still share a name.
"""

def get(path): return json.load(urllib.request.urlopen(AMMIT + path))

by_name = {i for i in get("sources/resolved.json")["yt"].values() if i}
ids = {
    a["channelId"] for a in get("extension/data/blocklist-bundle.json")["artists"]
    if a["confidence"] == "confirmed" and a["channelId"] and FREE & set(a["source"].split(","))
    and not (a["channelId"] in by_name and len((a["name"] or "").split()) < 2)
}
# Artists who say AI only mixed, mastered or helped with words are not AI artists.
helped = {
    a["youtube"] for a in get("sources/souloverai.json")
    if a["disclosure"] == "partial" and a["disclosureTypes"] and not {"vocals", "instrumentation"} & set(a["disclosureTypes"])
}
ids = sorted(i for i in ids - helped if re.fullmatch(r"UC[\w-]{22}", i))
with open("app/src/main/res/raw/ai_artists.txt", "w", encoding="utf8", newline="\n") as out:
    out.write(HEADER + "\n".join(ids) + "\n")
print(len(ids), "artists")
