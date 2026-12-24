#!/usr/bin/env python3
"""Builds app/src/main/assets/codes.json from a Flipper-IRDB checkout (CC0).

    git clone --depth 1 https://github.com/Lucaslhm/Flipper-IRDB
    python3 tools/build_codes.py Flipper-IRDB app/src/main/assets/codes.json

A code is a string: "<PROTOCOL>,<address hex>,<command hex>" or
"raw,<carrier Hz>,<space separated microseconds, mark first>".
"""
import json, re, sys
from pathlib import Path

# Button -> names seen in the database, best match first (compared lowercase, [ _-] removed).
ALIASES = {
    "power": "power pwr poweronoff onoff powertoggle on/off open standby tvpower power1 poweron poweroff off",
    "mute": "mute muting volmute", "vol_up": "volup vol+ volumeup volume+ volu v+ volmore vma",
    "vol_down": "voldn voldown vol- volumedown volume- volumedn vold v- volless vme",
    "ch_up": "chnext chup ch+ chanup channelup channel+ channext chnlup programup p+ prog+",
    "ch_down": "chprev chdown chdn ch- chandown channeldown channel- chanprev chandn p- prog-",
    "up": "up uparrow arrowup navup cursorup high", "down": "down downarrow arrowdown dwn dn navdown cursordown",
    "left": "left leftarrow arrowleft navleft cursorleft", "right": "right rightarrow arrowright navright cursorright",
    "ok": "ok select center enter ent okselect ok/select op okay",
    "home": "home homee smarthub smart homemenu netcast smarttv", "back": "back return backreturn return/back retur",
    "menu": "menu more hamberg hamburger option options tools", "exit": "exit",
    "input": "source input sources tv/av av/tv inputselect inputs sourceselect tvinput src av",
    "info": "info display i status", "guide": "guide epg tvguide",
    "settings": "settings setting setup qmenu quickmenu quicksettings",
    "prev_ch": "prech prevch last recall flashback previouschannel lastchannel jump",
    "red": "red", "green": "green", "yellow": "yellow", "blue": "blue",
    "play_pause": "playpause play/pause playpa playpaus pause/play", "play": "play", "pause": "pause",
    "stop": "stop", "rewind": "rewind rew fastba rwd fastbackward rev reverse fb fr",
    "forward": "fastforward forward fastfo fwd fastfwd ff fw ffwd fastfw",
    "netflix": "netflix", "youtube": "youtube yt",
    "prime": "prime primevideo amazon amazonprime primev amazonvideo", "disney": "disney+ disney disneyplus",
    "mouse": "mouse mousemode airmouse",
    "subtitle": "subtitle subtitles cc caption captions sttl closedcaption closedcaptions", "sleep": "sleep sleeptimer",
    **{f"num_{d}": f"{d} num{d} digit{d}" for d in range(10)},
}
# Display brand -> source folders. Folders not mentioned keep their own name.
MERGE = {
    "Android TV box (generic)": ["Android", "Mecool", "TV89", "Bqeel", "Formuler", "MAG"],
    "Xiaomi / Mi / Redmi": ["Xiaomi"], "iFFALCON": ["Ffalcon", "TCL"], "Fire TV / Amazon": ["Amazon", "AmazonBasics"],
    "onn": ["Onn", "onn"], "Finlux": ["FINLUX"], "Oky": ["Oky"], "Element": ["Element", "Elements"],
    "Essentiel B": ["EssentielB", "Boulanger"],
}
SKIP_DIRS = {"Gigabyte", "Kaleidescape", "Sweex", "Disney", "LodgeNet", "Hotels", "Enseo", "GuestTek", "Vitec", "Telekom", "GVA"}
SKIP_FILES = re.compile(r"service|factory|soundbridge|channels|royal_caribbean|hospitality|hotel|monitor", re.I)
# Tried first by "Auto-find"; everything else follows alphabetically.
FIRST = ["Sony", "TCL", "Xiaomi / Mi / Redmi", "Hisense", "Philips", "Android TV box (generic)", "Samsung", "LG",
         "Panasonic", "Sharp", "Toshiba", "Haier", "iFFALCON", "onn", "Fire TV / Amazon", "Roku", "Vizio", "Thomson",
         "Blaupunkt", "Grundig", "JVC", "Hitachi", "Telefunken", "Insignia", "Westinghouse", "Sanyo", "Akai"]
PROTOCOLS = {"NEC", "NECext", "NEC42", "Samsung32", "RC5", "RC5X", "RC6", "SIRC", "SIRC15", "SIRC20", "Kaseikyo", "RCA", "Pioneer"}
norm = lambda s: re.sub(r"[ _]", "", s.lower())


def signals(path):
    cur = {}
    for line in path.read_text(errors="replace").splitlines():
        k, sep, v = line.partition(":")
        if not sep or line.startswith("#"):
            continue
        k, v = k.strip(), v.strip()
        if k == "name":
            if cur: yield cur
            cur = {}
        cur[k] = v
    if cur: yield cur


def trim(data):
    """Captures repeat the frame for as long as the button was held: keep the first few."""
    frames, cur = [], []
    for i, v in enumerate(data):
        cur.append(v)
        if i % 2 and v >= 7000:
            frames.append(cur); cur = []
    if cur: frames.append(cur)
    if len(frames[0]) < 10: return None  # noise, not a frame
    out = sum(frames[:3 if sum(frames[0]) < 35000 else 2], [])
    return out if max(out) < 200000 and min(out) > 0 else None


raws = []
def encode(s):
    if s.get("type") == "raw":
        data = trim([int(x) for x in s["data"].split()])
        if not data: return None
        freq = int(s["frequency"])
        # Captures of one button differ by jitter: reuse the first so they compare equal. Keep the
        # tolerance under 12%, Xiaomi symbols are only 294 us apart (1177 vs 1471).
        for f, d, text in raws:
            if f == freq and len(d) == len(data) and all(abs(a - b) <= max(120, a * .08) for a, b in zip(d, data)):
                return text
        text = f"raw,{freq},{' '.join(map(str, data))}"
        raws.append((freq, data, text))
        return text
    if s.get("protocol") not in PROTOCOLS: return None
    le = lambda h: int.from_bytes(bytes.fromhex(h.replace(" ", "")), "little")
    return f"{s['protocol']},{le(s['address']):X},{le(s['command']):X}"


def load(path):
    found = {}
    for s in signals(path):
        if "name" in s and (code := encode(s)):
            found.setdefault(norm(s["name"]), code)
    keys = {}
    for key, names in ALIASES.items():
        code = next((found[n] for n in names.split() if n in found), None)
        if code: keys[key] = code
    if path.parent.name == "LG": keys.pop("mouse", None)  # is really the input button
    return keys


def merge(sets):
    """Fold a remote into a bigger one when they share power and agree on (almost) everything else."""
    out = []
    for name, keys in sorted(sets, key=lambda s: -len(s[1])):
        for _, big in out:
            shared = [k for k in keys if k in big]
            same = sum(keys[k] == big[k] for k in shared)
            if keys.get("power") == big.get("power") and shared and same >= .9 * len(shared):
                for k, v in keys.items(): big.setdefault(k, v)
                break
        else:
            out.append((name, dict(keys)))
    return sorted(out, key=lambda s: ("power" not in s[1], -len(s[1])))


def main(db, dest):
    folders = {}
    for root in ("TVs", "Streaming_Devices"):
        for d in sorted((Path(db) / root).iterdir()):
            if d.is_dir() and d.name not in SKIP_DIRS:
                for f in sorted(d.glob("*.ir")):
                    if not SKIP_FILES.search(f.name):
                        keys = load(f)
                        if "power" in keys or len(keys) >= 4:
                            label = re.sub(rf"^{re.escape(d.name)}[ _-]*", "", f.stem, flags=re.I).replace("_", " ").strip()
                            folders.setdefault(d.name, []).append((label or "Standard", keys))
    used = {f for fs in MERGE.values() for f in fs} - {"TCL"}
    brands = {k: [s for f in fs for s in folders.get(f, [])] for k, fs in MERGE.items()}
    brands.update({k: v for k, v in folders.items() if k not in used})
    order = sorted((b for b in brands if brands[b]), key=lambda b: (FIRST.index(b) if b in FIRST else 99, b.lower()))
    result = [{"name": b, "sets": [{"name": n, "keys": k} for n, k in merge(brands[b])]} for b in order]
    Path(dest).write_text(json.dumps({"brands": result}, separators=(",", ":")))
    sets = [s for b in result for s in b["sets"]]
    print(f"{len(result)} brands, {len(sets)} remotes, {sum(len(s['keys']) for s in sets)} codes, "
          f"{len({s['keys'].get('power') for s in sets})} distinct power codes")


if __name__ == "__main__":
    main(*sys.argv[1:])
