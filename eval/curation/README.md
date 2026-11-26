# Curation evaluation harness

Scores the **real system** (API end to end: upload → analysis → draft) against human labels.
Nothing here depends on the developer's or Claude's opinion.

## Dataset format
```
<dataset>/
  <album_name>/
    photos/            # the album, as guests uploaded it (JPEG/PNG/HEIC)
    labels.json
```
`labels.json`:
```json
{
  "photographers": { "A": ["IMG_01.jpg", "..."], "B": ["IMG_07.jpg", "..."] },
  "duplicates": [["IMG_03.jpg", "IMG_04.jpg"]],
  "rejects": { "blurry": ["IMG_09.jpg"], "eyes_closed": ["IMG_11.jpg"] }
}
```
Photographers pick independently, without seeing each other's picks or the system's.
`duplicates` and `rejects` are optional.

## Metrics and pass thresholds (fixed in PLAN.md before any results)
| Metric | Definition | Pass |
|---|---|---|
| Pick overlap | mean over photographers of \|system ∩ photographer\| / min(\|system\|, \|photographer\|) | ≥ 70 % of the photographers' own pairwise overlap (the human ceiling) |
| Duplicate precision / recall | labelled pairs found as `duplicate` | P ≥ 0.95 at R ≥ 0.85 |
| Blur false rejects | photos any photographer picked, set aside as `blurry` | ≤ 3 % |
| Eyes-closed recall | labelled eyes-closed photos set aside as `eyes_closed` | reported (no threshold yet) |

## Run
```bash
BASE=http://localhost:3000 TOKEN=<owner session token> python3 run.py <dataset> --out report.json
python3 synth.py <seed images dir> /tmp/smoke   # SMOKE ONLY: synthetic degradations, not a quality measurement
```
