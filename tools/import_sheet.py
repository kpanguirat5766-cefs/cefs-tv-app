"""Espace d'ajout de vidéos de CEFS TV (sans compte GitHub) :
1) le tableau Google « CEFS TV — Ajouter des vidéos » : une ligne = une vidéo (lien YouTube ou Google Drive) ;
2) le dossier Google Drive « CEFS TV — Vidéos de la galerie » : chaque vidéo déposée est ajoutée à la vidéothèque.
Les vidéos Drive sont réduites et hébergées sur la chaîne ; les liens YouTube sont lus depuis YouTube."""
import csv, io, json, os, re, subprocess, time, urllib.request, urllib.parse

DATA, LOG = "docs/data/tv.json", "tools/import-sheet.txt"
d = json.load(open(DATA, encoding="utf-8"))
cfg = d.get("addSpace") or {}
SHEET, FOLDER = cfg.get("sheet"), cfg.get("folder")
done = set(cfg.get("done", []))
UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0 Safari/537.36"}
log, changed, status = [], False, []

def get(url, binary=False):
    r = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60).read()
    return r if binary else r.decode("utf-8", "ignore")

def yt_id(s):
    m = re.search(r"(?:youtu\.be/|v=|/shorts/|/live/|/embed/)([\w-]{11})", s or "")
    return m.group(1) if m else None

def drive_id(s):
    m = re.search(r"(?:/file/d/|[?&]id=)([\w-]{20,})", s or "")
    return m.group(1) if m else None

def cat_of(s):
    s = (s or "").lower()
    if "film" in s: return "Film"
    if "doc" in s: return "Documentaire"
    if "enseign" in s or "prédic" in s or "predic" in s: return "Enseignement"
    return "CEFS TV"

def new_id(prefix):
    n = 1
    while any(v["id"] == f"{prefix}{n}" for v in d["videos"]): n += 1
    return f"{prefix}{n}"

def add_to_loop(vid, title, cat):
    for day in d["days"]:
        ids = [int(i["id"][2:]) for i in day["items"] if i["id"].startswith("aj") and i["id"][2:].isdigit()]
        day["items"].append({"id": "aj%d" % ((max(ids) if ids else 0) + 1 + len(d["days"]) * 1000), "title": title, "cat": cat, "host": "", "dur": 1800, "video": vid})

def fetch_drive(fid, name_hint):
    """Télécharge une vidéo Drive publique, la réduit et la place dans docs/media. Renvoie (chemin, durée) ou lève une erreur."""
    os.makedirs("work", exist_ok=True); os.makedirs("docs/media", exist_ok=True)
    src = "work/in"
    subprocess.run(["gdown", "--fuzzy", "-q", "-O", src, f"https://drive.google.com/file/d/{fid}/view"], check=True, timeout=1800)
    dur = float(subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", src],
                               capture_output=True, text=True, check=True).stdout.strip() or 0)
    out = f"docs/media/drive-{fid[:16]}.mp4"
    for scale, crf in (("1280", "27"), ("960", "29"), ("854", "31"), ("640", "33")):
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", src, "-vf", f"scale='min({scale},iw)':-2", "-c:v", "libx264",
                        "-preset", "medium", "-crf", crf, "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "96k",
                        "-movflags", "+faststart", out], check=True, timeout=3600)
        if os.path.getsize(out) < 95_000_000: break
    else:
        os.remove(out); raise RuntimeError("vidéo trop longue pour l'hébergement gratuit (plus de 95 Mo même réduite) : mettez-la sur YouTube")
    os.remove(src)
    return out, int(dur)

def add_video(link, title, cat, on_air):
    global changed
    y, f = yt_id(link), drive_id(link)
    if y:
        if any(v.get("yt") == y for v in d["videos"]): return "déjà présente"
        if not title:
            try: title = json.loads(get("https://www.youtube.com/oembed?format=json&url=" + urllib.parse.quote("https://www.youtube.com/watch?v=" + y)))["title"]
            except Exception: title = "Vidéo CEFS TV"
        v = {"id": new_id("a"), "title": title.strip(), "desc": "", "cat": cat, "src": "youtube", "yt": y, "dur": 0,
             "added": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
    elif f:
        if any(v.get("drive") == f for v in d["videos"]): return "déjà présente"
        path, dur = fetch_drive(f, title)
        v = {"id": new_id("a"), "title": (title or "Vidéo CEFS TV").strip(), "desc": "", "cat": cat, "src": "url",
             "url": path.replace("docs/", ""), "drive": f, "dur": dur, "added": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
    else:
        return "lien non reconnu (YouTube ou Google Drive attendu)"
    if cat == "Film": v["film"] = True
    d["videos"].append(v)
    if on_air: add_to_loop(v["id"], v["title"], cat)
    changed = True
    return "ajoutée" + (" et mise à l'antenne" if on_air else " à la vidéothèque")

# 1) Le tableau
if SHEET:
    try:
        rows = list(csv.reader(io.StringIO(get(f"https://docs.google.com/spreadsheets/d/{SHEET}/export?format=csv"))))
        status = [f"Tableau lu : {max(0, len(rows)-1)} ligne(s)"]
        for r in rows[1:]:
            r = (r + ["", "", "", ""])[:4]
            link = r[0].strip()
            if not link or link in done: continue
            try: res = add_video(link, r[1].strip(), cat_of(r[2]), r[3].strip().lower().startswith("o"))
            except Exception as e: res = "erreur : " + str(e)[:120]
            if not res.startswith("erreur"): done.add(link)
            log.append(f"Tableau — {r[1].strip() or link} : {res}")
    except Exception as e:
        log.append("Tableau illisible : " + str(e)[:120])

# 2) Le dossier Drive (vidéos déposées depuis la galerie)
if FOLDER:
    try:
        html = get(f"https://drive.google.com/embeddedfolderview?id={FOLDER}")
        status.append(f"Dossier lu : {html.count('flip-entry-title')} fichier(s)")
        for fid, name in re.findall(r'href="https://drive\.google\.com/file/d/([\w-]+)/view[^"]*"[^>]*>.*?<div class="flip-entry-title">([^<]+)</div>', html, re.S):
            key = "drive:" + fid
            if key in done: continue
            title = re.sub(r"\.(mp4|mov|3gp|mkv|webm|avi|m4v)$", "", name.strip(), flags=re.I).replace("_", " ")
            try: res = add_video(f"https://drive.google.com/file/d/{fid}/view", title, "CEFS TV", False)
            except Exception as e: res = "erreur : " + str(e)[:120]
            if not res.startswith("erreur"): done.add(key)
            log.append(f"Dossier — {title} : {res}")
    except Exception as e:
        log.append("Dossier illisible : " + str(e)[:120])

if changed or sorted(done) != sorted(cfg.get("done", [])):
    cfg["done"] = sorted(done); d["addSpace"] = cfg; d["rev"] = int(time.time() * 1000)
    json.dump(d, open(DATA, "w", encoding="utf-8"), ensure_ascii=False)
open("tools/import-sheet-etat.txt", "w", encoding="utf-8").write(" · ".join(status) + "\n")
if log:
    open(LOG, "w", encoding="utf-8").write(time.strftime("%d/%m/%Y %H:%M UTC\n", time.gmtime()) + "\n".join(log) + "\n")
print("\n".join(log) or "rien de nouveau")
