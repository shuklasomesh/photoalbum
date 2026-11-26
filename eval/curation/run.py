#!/usr/bin/env python3
"""End-to-end curation evaluation against labelled albums. Stdlib only."""
import argparse, itertools, json, os, sys, time, urllib.error, urllib.request, uuid

BASE = os.environ.get("BASE", "http://localhost:3000").rstrip("/")
TOKEN = os.environ.get("TOKEN", "")
THRESHOLDS = {"overlap_vs_ceiling": 0.70, "dup_precision": 0.95, "dup_recall": 0.85, "blur_false_reject": 0.03}


def call(method, path, body=None, files=None):
    url = f"{BASE}/api/v1{path}"
    headers = {"Authorization": f"Bearer {TOKEN}"}
    data = None
    if files:
        b = "----eval" + uuid.uuid4().hex
        parts = []
        for name, (fname, content) in files.items():
            parts.append(f"--{b}\r\nContent-Disposition: form-data; name=\"{name}\"; filename=\"{fname}\"\r\nContent-Type: application/octet-stream\r\n\r\n".encode() + content + b"\r\n")
        data = b"".join(parts) + f"--{b}--\r\n".encode()
        headers["Content-Type"] = f"multipart/form-data; boundary={b}"
    elif body is not None:
        data = json.dumps(body).encode(); headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=300) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"null")


def overlap(a, b):
    a, b = set(a), set(b)
    return len(a & b) / max(1, min(len(a), len(b)))


def evaluate_album(path, name):
    labels = json.load(open(os.path.join(path, "labels.json")))
    status, album = call("POST", "/albums", {"title": f"eval {name}", "eventType": "other"})
    assert status == 201, album
    aid, by_file = album["id"], {}
    photos = sorted(os.listdir(os.path.join(path, "photos")))
    for f in photos:
        s, a = call("POST", f"/albums/{aid}/assets", files={"file": (f, open(os.path.join(path, "photos", f), "rb").read())})
        assert s in (200, 201), (f, a)
        by_file[f] = a["id"]
    by_id = {v: k for k, v in by_file.items()}
    t0 = time.time()
    while True:
        s, st = call("GET", f"/albums/{aid}/draft")
        p = st["progress"]
        if p["analyzed"] + p["failed"] >= p["total"] == len(set(by_file.values())):
            break
        if time.time() - t0 > 1800:
            raise TimeoutError(f"analysis stuck: {p}")
        time.sleep(2)
    analysis_s = time.time() - t0
    s, st = call("POST", f"/albums/{aid}/draft")
    assert s == 200, st
    d = st["draft"]
    picked = [by_id[pk["assetId"]] for c in d["chapters"] for pk in c["picks"]]
    aside = {by_id[x["assetId"]]: x for x in d["setAside"]}

    res = {"album": name, "photos": len(photos), "picked": len(picked), "set_aside": len(aside), "analysis_seconds": round(analysis_s, 1),
           "chapters": [c["title"] for c in d["chapters"]]}
    ph = labels.get("photographers", {})
    if ph:
        res["overlap_per_photographer"] = {k: round(overlap(picked, v), 3) for k, v in ph.items()}
        res["overlap"] = round(sum(res["overlap_per_photographer"].values()) / len(ph), 3)
        pairs = list(itertools.combinations(ph.values(), 2))
        res["human_ceiling"] = round(sum(overlap(a, b) for a, b in pairs) / len(pairs), 3) if pairs else None
        if res["human_ceiling"]:
            res["overlap_vs_ceiling"] = round(res["overlap"] / res["human_ceiling"], 3)
        good = set(itertools.chain.from_iterable(ph.values()))
        res["blur_false_reject"] = round(sum(1 for f in good if aside.get(f, {}).get("reason") == "blurry") / max(1, len(good)), 3)
    dups = labels.get("duplicates", [])
    if dups:
        # The system links each set-aside duplicate to the photo it kept ("duplicateOf").
        link = {f: by_id.get(x.get("duplicateOf")) for f, x in aside.items() if x["reason"] == "duplicate"}
        def linked(a, b):
            return link.get(a) == b or link.get(b) == a or (a in link and link.get(a) == link.get(b))
        res["dup_recall"] = round(sum(1 for a, b in dups if linked(a, b)) / len(dups), 3)
        pairs = {frozenset(p) for p in dups}
        res["dup_precision"] = round(sum(1 for f, k in link.items() if frozenset((f, k)) in pairs) / len(link), 3) if link else None
    rej = labels.get("rejects", {})
    for reason in ("blurry", "eyes_closed", "too_dark"):
        if rej.get(reason):
            res[f"{reason}_recall"] = round(sum(1 for f in rej[reason] if aside.get(f, {}).get("reason") == reason) / len(rej[reason]), 3)
    return res


def verdict(results):
    v = {}
    def agg(k):
        vals = [r[k] for r in results if r.get(k) is not None]
        return round(sum(vals) / len(vals), 3) if vals else None
    for k in ("overlap", "human_ceiling", "overlap_vs_ceiling", "dup_precision", "dup_recall", "blur_false_reject", "blurry_recall", "too_dark_recall", "eyes_closed_recall"):
        v[k] = agg(k)
    checks = {
        "pick_overlap": None if v["overlap_vs_ceiling"] is None else v["overlap_vs_ceiling"] >= THRESHOLDS["overlap_vs_ceiling"],
        "duplicates": None if v["dup_recall"] is None else (v["dup_recall"] >= THRESHOLDS["dup_recall"] and (v["dup_precision"] or 0) >= THRESHOLDS["dup_precision"]),
        "blur_false_rejects": None if v["blur_false_reject"] is None else v["blur_false_reject"] <= THRESHOLDS["blur_false_reject"],
    }
    return v, checks


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("dataset"); ap.add_argument("--out", default="report.json")
    a = ap.parse_args()
    if not TOKEN:
        sys.exit("TOKEN env var (owner session) is required")
    albums = sorted(d for d in os.listdir(a.dataset) if os.path.isdir(os.path.join(a.dataset, d)))
    results = [evaluate_album(os.path.join(a.dataset, d), d) for d in albums]
    summary, checks = verdict(results)
    report = {"dataset": os.path.abspath(a.dataset), "synthetic": os.path.exists(os.path.join(a.dataset, "SYNTHETIC")),
              "albums": results, "summary": summary, "thresholds": THRESHOLDS, "pass": checks}
    json.dump(report, open(a.out, "w"), indent=2, ensure_ascii=False)
    print(json.dumps({"summary": summary, "pass": checks, "synthetic": report["synthetic"]}, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
