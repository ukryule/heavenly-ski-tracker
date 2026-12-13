# Heavenly Ski Tracker (Android)

Native Kotlin + Jetpack Compose Android app for skiing at **Heavenly Mountain Resort** (Lake Tahoe, CA/NV).

## Features
- **Dual Interactive Maps (1-Tap Toggle)**:
  - **Official 2026–2027 Trail Map**: High-res James Niehues panorama georeferenced with a 51-point Thin-Plate Spline (TPS) mapping GPS ↔ official trail map coordinates, complete with toggleable live Open / Groomed / Closed overlays.
  - **OpenStreetMap Ski Map**: OSMDroid map with offline tile caching, 4 zero-key base layers (*Clean Topo*, *OSM Map*, *Contours*, *Satellite*), all 157 OSM ski trail segments, 27 lifts, and 10 Heavenly lodges.
- **Live Terrain & Lift Status**: Pulls real-time Open / Groomed / Closed / Scheduled / Wait-Time status directly from `skiheavenly.com` (`FR.TerrainStatusFeed`) with offline disk caching.
- **Background GPS Tracking & Recording**: Foreground location service (`SkiTrackingService` + `SkiSessionManager`) tracks elevation, speed, vertical drop, and distance, draws your breadcrumb trail on both maps, and persists your ski day to disk.
- **Spoken Run Transitions**: Offline Android `TextToSpeech` with transient music-ducking audio focus announces run changes (*"Starting Mombo, groomed"*, *"Starting Lower California Trail"*, closed-run warnings) while automatically suppressing announcements when riding a ski lift.
- **Smart Demo Mode**: Simulates a realistic lap down Sky Express → Skyline Trail → Big Dipper → Dipper Express when testing away from Tahoe, and automatically exits and hides itself once your real GPS is at Heavenly.

## Build & Test
Requires JDK 17 and Android SDK 34 (`local.properties` with `sdk.dir=...`).

```bash
./gradlew testDebugUnitTest assembleDebug
```

Install the debug APK:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
