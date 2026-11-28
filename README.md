# Fog Explorer

An Android app that hides the map under fog and clears it as you walk,
and tracks what share of a city's streets you've covered.
The first version covers **Singapore**; more cities, and eventually the whole world, are planned.
Everything is stored on your phone. There are no accounts and no running costs.

## Install on your phone

1. On your Android phone, open this repo's **Releases** page (signed in to GitHub) and tap the newest release.
2. Download **fog-explorer.apk** and open it.
3. If Android asks, allow your browser to "install unknown apps". Then tap **Install**.
4. Later updates install the same way, on top of the old version. Your history is kept.

## First run

1. Tap **Download Singapore streets (one time)**. It fetches the street data from OpenStreetMap and takes 3–6 minutes on Wi-Fi (most of it is the server preparing the data).
2. Tap **Start exploring** and allow **precise location** and notifications.
3. Put the phone in your pocket. A notification stays up while tracking, and **Stop** is in that notification and in the app.
4. Tap any street to see its name and how much of it you've walked.

## What the numbers mean

- **Streets % walked**: the length of named streets you've been within 20 m of, divided by the total length of Singapore's named walkable streets. Streets are split into points every 10 m, so this is measured by length, not by number of streets. Expressways, footpaths and private roads aren't counted.
- **Area % explored**: Singapore is split into 25 m × 25 m blocks. This is the share of blocks that contain a street which you've uncovered. Sea, forest and restricted land are left out, so 100% is actually reachable.
- **Fog**: everything within 30 m of where you've been is cleared. GPS fixes less accurate than ±30 m, and jumps faster than 180 km/h, are ignored.

## Tips

- Some phone brands (Xiaomi, Samsung, OnePlus and others) stop background apps to save battery. If tracking stops when the screen is off, set this app's battery setting to **Unrestricted**: long-press the app icon → App info → Battery.
- Walks you did before downloading the streets are still counted. They're matched to streets as soon as the download finishes.

## How it's built

- Kotlin, MapLibre Native Android, OpenFreeMap tiles (free, no API key)
- Street data: OpenStreetMap via the Overpass API (© OpenStreetMap contributors, ODbL)
- Storage: SQLite on the phone (`explore.db` is your history and gets backed up by Android; `streets.db` is re-downloadable)
- GitHub Actions builds `fog-explorer.apk` on every push to `main` and publishes it as a release

The signing key in `keystore/` is only used so updates install over each other. Keep this repo private.
