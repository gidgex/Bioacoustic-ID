#!/usr/bin/env python3
"""
Download Wikipedia summaries for every BirdNET label, in BATCHES via the
MediaWiki Action API, and write the result to
app/src/main/assets/species_summaries.json so the Android app can serve detail
screens for any of the 6,522 species — fully offline at runtime.

Why batched: the REST summary endpoint rate-limits to roughly one request per
minute under load, which makes a 6,522-species sweep impractical. The Action
API accepts up to 50 titles per request, so the whole catalogue fits in ~327
requests and finishes in ~15–25 minutes at the polite default throttle.

Usage (one-time, with internet):

    python analysis/fetch_species_details.py

The script is RESUMABLE — every successful page is cached to
analysis/.species_cache.json. Re-run after a network blip and it skips
everything already fetched.

After it finishes, rebuild the APK and the detail screen will show real
descriptions for every detection.
"""

from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
LABELS_FILE = REPO_ROOT / "app" / "app" / "src" / "main" / "assets" / "birdnet_labels.txt"
OUT_FILE = REPO_ROOT / "app" / "app" / "src" / "main" / "assets" / "species_summaries.json"
CACHE_FILE = REPO_ROOT / "analysis" / ".species_cache.json"

WIKI_API_URL = "https://en.wikipedia.org/w/api.php"
USER_AGENT = "BioacousticID/1.0 (offline-species-details build script)"

BATCH_SIZE = 20  # MediaWiki accepts up to 50, but smaller = fewer 414/429 risks.


def load_labels() -> list[tuple[str, str]]:
    pairs: list[tuple[str, str]] = []
    with LABELS_FILE.open(encoding="utf-8") as f:
        for raw in f:
            line = raw.strip()
            if not line or "_" not in line:
                continue
            sci, _, common = line.partition("_")
            pairs.append((sci.strip(), common.strip()))
    return pairs


def load_cache() -> dict:
    if CACHE_FILE.exists():
        try:
            return json.loads(CACHE_FILE.read_text(encoding="utf-8"))
        except Exception:
            print(f"warning: could not parse {CACHE_FILE}, starting fresh", file=sys.stderr)
    return {}


def save_cache(cache: dict) -> None:
    CACHE_FILE.write_text(json.dumps(cache, ensure_ascii=False, indent=0), encoding="utf-8")


def fetch_batch(titles: list[str], max_retries: int = 5) -> dict[str, dict]:
    """
    Returns {input_title: {'extract': str, 'title': str}} for titles that
    resolved to a Wikipedia page with an intro paragraph. Missing titles are
    simply absent from the returned dict.
    """
    params = {
        "action": "query",
        "format": "json",
        "prop": "extracts",
        "exintro": "1",
        "explaintext": "1",
        "exlimit": "max",
        "redirects": "1",
        "titles": "|".join(titles),
    }
    url = WIKI_API_URL + "?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})

    for attempt in range(max_retries):
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            break
        except urllib.error.HTTPError as e:
            if e.code == 429 or 500 <= e.code < 600:
                retry_after = e.headers.get("Retry-After") if e.headers else None
                wait = float(retry_after) if retry_after and retry_after.isdigit() else 2.0 ** attempt
                print(f"  HTTP {e.code} on batch, sleeping {wait:.0f}s", file=sys.stderr)
                time.sleep(wait)
                continue
            return {}
        except (urllib.error.URLError, TimeoutError):
            time.sleep(2.0 ** attempt)
            continue
    else:
        return {}

    # Build a map: input title -> final title (after normalization + redirect).
    title_map: dict[str, str] = {t: t for t in titles}
    for norm in data.get("query", {}).get("normalized", []):
        title_map[norm["from"]] = norm["to"]
    # Redirects' "from" can be a normalized name; chase one step.
    for redir in data.get("query", {}).get("redirects", []):
        for orig, current in list(title_map.items()):
            if current == redir["from"]:
                title_map[orig] = redir["to"]

    # Build a map: final title -> page record.
    by_title: dict[str, dict] = {}
    for _page_id, page in data.get("query", {}).get("pages", {}).items():
        title = page.get("title")
        if title:
            by_title[title] = page

    result: dict[str, dict] = {}
    for orig in titles:
        final = title_map.get(orig, orig)
        page = by_title.get(final)
        if not page or page.get("missing") is not None:
            continue
        extract = (page.get("extract") or "").strip()
        if not extract:
            continue
        # Skip disambiguation pages — they tend to have very short extracts
        # like "X may refer to: ...". Heuristic: short + contains "may refer".
        if len(extract) < 80 and "may refer" in extract.lower():
            continue
        result[orig] = {"extract": extract, "title": page["title"]}
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sleep", type=float, default=0.5,
                        help="Seconds between batches (default 0.5; tiny because batched)")
    parser.add_argument("--limit", type=int, default=0,
                        help="If >0, only process the first N species (testing)")
    parser.add_argument("--batch-size", type=int, default=BATCH_SIZE,
                        help=f"Titles per request (default {BATCH_SIZE}, max 50)")
    args = parser.parse_args()

    if not LABELS_FILE.exists():
        print(f"error: labels file not found at {LABELS_FILE}", file=sys.stderr)
        return 1

    pairs = load_labels()
    if args.limit > 0:
        pairs = pairs[:args.limit]
    print(f"processing {len(pairs)} species in batches of {args.batch_size}")

    cache = load_cache()

    # Build the queue of species that aren't already cached (hit OR explicit
    # miss). We query by scientific name first; if that yields nothing for a
    # species we'll retry with the common name in a second pass.
    queue_sci: list[tuple[str, str]] = []
    for sci, common in pairs:
        if sci in cache:
            continue
        queue_sci.append((sci, common))

    pre_cached = len(pairs) - len(queue_sci)
    print(f"  {pre_cached} already cached, {len(queue_sci)} to fetch")

    batches_done = 0
    for batch_start in range(0, len(queue_sci), args.batch_size):
        batch = queue_sci[batch_start:batch_start + args.batch_size]
        titles = [sci for sci, _ in batch]
        hits = fetch_batch(titles)
        for sci, common in batch:
            page = hits.get(sci)
            if page:
                cache[sci] = {
                    "common_name": common,
                    "family": "",
                    "description": page["extract"],
                    "wikipedia_title": page["title"],
                }
            else:
                cache[sci] = None  # explicit miss → don't retry next time

        batches_done += 1
        if batches_done % 10 == 0 or batch_start + args.batch_size >= len(queue_sci):
            save_cache(cache)
            done = batch_start + len(batch)
            hits_count = sum(1 for v in cache.values() if v)
            print(f"  batch {batches_done} | {pre_cached + done}/{len(pairs)} | hits: {hits_count}")
        time.sleep(args.sleep)

    # Second pass: for species that missed by scientific name, try the common
    # name. (Many redirects work but some Wikipedia pages aren't titled with
    # the scientific name and have no scientific-name redirect.)
    retry_common: list[tuple[str, str]] = []
    for sci, common in pairs:
        if cache.get(sci) is None and common:
            retry_common.append((sci, common))

    if retry_common:
        print(f"second pass: {len(retry_common)} species via common name")
        for batch_start in range(0, len(retry_common), args.batch_size):
            batch = retry_common[batch_start:batch_start + args.batch_size]
            titles = [common for _, common in batch]
            hits = fetch_batch(titles)
            for sci, common in batch:
                page = hits.get(common)
                if page:
                    cache[sci] = {
                        "common_name": common,
                        "family": "",
                        "description": page["extract"],
                        "wikipedia_title": page["title"],
                    }
            save_cache(cache)
            time.sleep(args.sleep)

    save_cache(cache)

    out: dict[str, dict] = {}
    for sci, _ in pairs:
        rec = cache.get(sci)
        if rec is not None:
            out[sci] = rec

    OUT_FILE.parent.mkdir(parents=True, exist_ok=True)
    payload = {"species": out}
    OUT_FILE.write_text(json.dumps(payload, ensure_ascii=False, indent=1), encoding="utf-8")
    size_mb = OUT_FILE.stat().st_size / 1024 / 1024
    print(f"wrote {len(out)} / {len(pairs)} entries to {OUT_FILE} ({size_mb:.1f} MB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
