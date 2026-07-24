# BioArchive BirdID

A native Android app that listens to ambient audio and identifies Neotropical
forest birds, plus the Python analysis pipeline that produced the species
database from the reference recordings and analysed the field recordings.

The identification pipeline is hybrid:
- **BirdNET-GLOBAL-6K V2.4 TFLite** (the industry standard, trained on millions
  of recordings) runs on-device and produces a 6522-class score vector plus a
  1024-d penultimate embedding for every 3-second window.
- Class scores are **filtered to the 26 species** in your reference catalogue.
- The 1024-d embedding is **matched against per-species fingerprints** built
  from your 42 reference recordings (mean-pooled embeddings of windows where
  the catalogued species was in BirdNET's top 5).

The app shows both signals: BirdNET confidence (what the global model thinks)
and reference-library cosine similarity (how closely the live audio matches
your catalogue's recording of that species).

## What's in this folder

```
BioArchive/
├── audio files for playlist/    your 42 labelled reference recordings (xeno-canto)
├── wet_season_data/             97 field recordings (~6.6 h, 5.9 GB)
├── analysis/                    Python pipeline
│   ├── build_database.py        builds species fingerprints from references
│   ├── analyze_wet_season.py    runs BirdNET on the field recordings
│   └── prepare_android_model.py exposes the embedding tensor as a 2nd output
├── output/                      pipeline outputs
│   ├── species_fingerprints.json   26-species fingerprint database
│   ├── species_index.json          summary of fingerprint sample counts
│   ├── species_metadata.json       hand-curated species details
│   ├── wet_season_detections.csv   per-detection report (387 detections)
│   └── wet_season_summary.json     per-species and per-file totals
└── app/                         Android Studio project (Kotlin + Compose)
    └── app/src/main/assets/     bundled model + database (the modified
                                 TFLite, labels, fingerprints, metadata)
```

## Wet-season analysis result

Run across 97 files (6.6 h total, ~3 min on a laptop CPU), confidence ≥ 0.5
(post-sigmoid probability), restricted to the 26 catalogue species. Top species
by 3-second detection count:

| Detections | Species |
|-----------:|---------|
| 194 | Black-crowned Antshrike |
| 66  | Chestnut-backed Antbird |
| 49  | Brownish Twistwing |
| 36  | Black-faced Antthrush |
| 21  | Checker-throated Stipplethroat |
| 19  | Southern Bentbill |
| 18  | Bicolored Antbird |
| 12  | Fasciated Antshrike |
| 9   | Song Wren |
| 6   | Golden-crowned Spadebill |
| 2   | White-whiskered Puffbird |
| 2   | Spotted Antbird |
| 2   | Scaly-throated Leaftosser |
| 1   | Cocoa Woodcreeper |
| 1   | Plain Xenops |
| 1   | Streak-chested Antpitta |
| 1   | Olivaceous Flatbill |

Total: **440 detections across 17 species**. Full per-detection rows (filename,
start/end seconds, species, confidence) in `output/wet_season_detections.csv`.
Nine catalogue species produced no detections at this threshold: Buff-throated
Foliage-gleaner, White-breasted Wood Wren, Trilling Gnatwren, Grey-headed
Tanager, Plain-brown Woodcreeper, Northern Barred Woodcreeper, Spot-crowned
Antvireo, Tawny-faced Gnatwren, and White-flanked Antwren — they may be present
but vocalising too softly, distant, or below threshold; lowering to 0.3 in
`analyze_wet_season.py` will surface more candidates.

## Building the Android app

Requirements:
- Android Studio (Hedgehog / Iguana / Koala or newer)
- Android device or emulator running Android 8.0 (API 26) or later
- ~80 MB of free space on the device (the BirdNET model is 52 MB)

Steps:
1. In Android Studio, **File → Open** → select the `app/` folder.
2. Wait for Gradle to sync (it will download dependencies and generate the
   `gradlew` wrapper automatically).
3. Plug in an Android phone (USB debugging on) **or** start an emulator with
   microphone passthrough enabled.
4. **Run → Run 'app'**.
5. The first launch will ask for microphone permission. Grant it, then tap
   **Listen**.

The app loads the bundled model once at startup (~1–2 s) then runs inference
in the background as you hold the phone toward the forest. Detections above
0.5 BirdNET confidence are appended to the history list; tap any row for the
full species detail page.

## Re-running the Python analysis

The Python side has been run once already; outputs live in `output/`. If you
want to re-run it (e.g. after adding more reference recordings):

```powershell
# from C:\Users\YOUR_USERNAME\Desktop\BioArchive
"C:\Program Files\Python310\python.exe" -m pip install birdnetlib tensorflow

# 1. Build per-species fingerprints from the reference catalogue
"C:\Program Files\Python310\python.exe" analysis/build_database.py

# 2. Modify the BirdNET TFLite to expose the embedding tensor + copy to assets
"C:\Program Files\Python310\python.exe" analysis/prepare_android_model.py

# 3. Run BirdNET across the field recordings
"C:\Program Files\Python310\python.exe" analysis/analyze_wet_season.py
```

The Android app reads the bundled outputs directly from
`app/app/src/main/assets/`, so after step 2 (and step 1 if you re-copied the
fingerprint JSON) just rebuild the APK.

## How the app actually identifies a bird

For each 3-second window of mic audio (overlapping by 1.5 s, so new results
arrive every 1.5 s):

1. **Audio capture** (`AudioRecorder.kt`): 48 kHz mono PCM streamed from the
   mic into a ring buffer. Every 1.5 s, the latest 144 000-sample window is
   snapshotted.
2. **TFLite inference** (`BirdNetClassifier.kt`): the modified BirdNET model
   produces both the 6522-class score vector and the 1024-d penultimate
   embedding.
3. **Catalogue filtering**: only score entries whose label matches one of the
   26 catalogue species are considered. The top entry's confidence must
   exceed 0.5 to register a detection.
4. **Fingerprint match** (`FingerprintMatcher.kt`): the live embedding is
   L2-normalised and dot-producted against the 26 pre-normalised reference
   fingerprints to find the closest catalogue match.
5. **UI update** (`ListenViewModel.kt` → `MainActivity.kt`): top detection is
   pushed to the history list with both signals visible. Tap to see the full
   species detail page (voice, behaviour, habitat, range, conservation,
   "did you know" trivia).

## Confidence thresholds and tuning

`ListenViewModel.CONF_THRESHOLD = 0.5f` — only BirdNET detections above this
register. Lower it (0.3) to be more permissive in noisy field conditions; raise
it (0.7) for fewer false positives in quiet study sites.

`build_database.py` keeps embedding windows where the labelled species is in
BirdNET's top-5. To be stricter (purer fingerprints, fewer samples), require
top-1 instead by editing the `topN` slice in that script.

## Notes & caveats

- **Microphone quality matters.** Phone mics on a noisy street will pick up
  far less than a dedicated handheld field recorder. For research-grade
  monitoring continue to use your existing recorders and run the Python
  pipeline on the .wav files afterwards.
- **Species coverage is what's in your catalogue.** The app will not report
  any of the 6 500+ other species BirdNET knows about — by design, since you
  asked for "your database" of birds.
- **The reference catalogue is uneven.** Some species have only 4 valid sample
  windows (Brownish Twistwing, Golden-crowned Spadebill, Southern Bentbill);
  others have 60+ (Trilling Gnatwren, White-breasted Wood Wren, Northern
  Barred Woodcreeper). Fingerprints for low-sample species are less reliable.
  Adding more reference recordings for those species and re-running
  `build_database.py` will improve matches.
