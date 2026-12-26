# Tahoe Ski Tracker (Heavenly + Northstar)

Native Kotlin + Jetpack Compose Android app for skiing at **Heavenly Mountain Resort** and **Northstar California** (Lake Tahoe, CA/NV).

## Features
- **Multi-Resort Support + Auto-Detection**:
  - Supports both **Heavenly Mountain** (27 lifts, 113 official trails) and **Northstar California** (19 lifts, 105 official trails).
  - Automatically selects whichever resort your GPS is near (within 15 km), with manual switching anytime via the menu.
- **Dual Interactive Maps (1-Tap Toggle)**:
  - **Official Trail Maps**: High-res official trail maps for both Heavenly and Northstar, georeferenced with Thin-Plate Splines (51 GCPs for Heavenly, 34 GCPs for Northstar) with live Open / Groomed / Closed overlays.
  - **OpenStreetMap Ski Map**: OSMDroid with offline tile caching, 4 zero-key base layers (*Clean Topo*, *OSM Map*, *Contours*, *Satellite*), annotated ski runs, lifts, and lodges.
- **Live Terrain & Lift Status**: Pulls real-time Open / Groomed / Closed / Scheduled / Wait-Time feeds directly from `skiheavenly.com` and `northstarcalifornia.com` (`FR.TerrainStatusFeed`) with offline disk caching.
- **Per-Day Track Recording & Visibility Controls**:
  - Background foreground location service (`SkiTrackingService` + `SkiSessionManager`) saves GPS tracks automatically by day & resort (`YYYY-MM-DD`).
  - Toggle all tracks ON/OFF, show/hide individual ski days (color-coded on both maps), or delete individual days from the **Menu**.
- **Spoken Run Transitions**: Offline Android `TextToSpeech` with music-ducking audio focus announces run transitions (*"Starting Mombo, groomed"*, *"Starting Polaris"*, closed-run warnings) while staying silent on ski lifts.
- **Smart Demo Mode**: Automatically exits and hides when physically on Heavenly or Northstar, and can also be turned off completely when away from the mountains in the **Menu**.

## Build & Test
Requires JDK 17 and Android SDK 34 (`local.properties` with `sdk.dir=...`).

```bash
./gradlew testDebugUnitTest assembleDebug
```
