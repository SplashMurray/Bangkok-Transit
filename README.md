# Bangkok Transit

An Android route planner for Bangkok covering BTS, MRT, trains, buses, vans, boats, soi minibuses and songthaews. Routing and place search work offline.

**Install:** download [BangkokTransit.apk](https://github.com/SplashMurray/Bangkok-Transit/raw/apk/BangkokTransit.apk). Needs Android 8 or later.

## What it does

- Compares routes by speed, number of changes, walking and avoiding traffic
- Gives turn-by-turn walking directions
- Guides you by voice, with the screen on or off: turns, when to get off, and a new route if you go the wrong way or miss your stop
- Finds places, stops, streets and sois in English or Thai
- Accepts plus codes (`PGXR+4Q Bangkok` or the full code) and coordinates, typed or shared from another app
- Shows and shares the plus code of any point: press and hold the map
- Lets you add songthaew routes that aren't in the official data, and share them as text

## Limits

- Times are estimates. Most services are published as "every N minutes", so the app assumes you wait half of that. There are no live positions and no traffic data.
- Walking follows OpenStreetMap streets, paths, footbridges and station exits. It can miss a locked gate, a blocked pavement or something newly built.
- The feed's soi minibus and suburban routes are often run by songthaews, but the feed doesn't say which vehicle is used.
- Guidance needs a location signal, so it goes quiet underground until you surface. Voice needs an English text-to-speech voice on the phone.
- The background map needs a connection. Fares aren't included.

## How it's put together

| Path | What it is |
| --- | --- |
| `app/src/main/java/.../core` | Routing (RAPTOR adapted for frequencies), plus codes and search. Plain Kotlin, no Android |
| `app/src/main/java/.../*.kt` | The app: Jetpack Compose and MapLibre |
| `tools/build_network.py` | Turns the Namtang GTFS feed into `network.bin` |
| `tools/build_walk.py` | Turns OpenStreetMap into `walk.bin` (every walkable street) |
| `tools/transfers.sh` | Works out walks between stops: `transfers.bin`. Run after either file changes |
| `tools/build_places.py` | Turns an OpenStreetMap basemap into `places.bin` (places, streets, the river) |

GitHub Actions:

- **Update transit data** rebuilds the routes from the official feed on the 1st of each month, or when you run it
- **Update walking map** rebuilds the streets every three months, or when you run it
- **Build APK** tests and builds the app on each push, and puts the APK on the `apk` branch
- **Try on emulator** runs the app and puts screenshots on the `screenshots` branch

`app/testing.keystore` is public on purpose, so test builds install over each other. Use a private key for any wider release.

## Data and credits

- Routes, stops and frequencies: [Namtang](https://namtang.otp.go.th), Office of Transport and Traffic Policy and Planning (OTP), CC BY 4.0. Adapted: trimmed to Bangkok, impossible speeds corrected, unnamed stops labelled by their nearest neighbour.
- Walking map (`walk.bin`, `transfers.bin`): © OpenStreetMap contributors, ODbL, from the Geofabrik Thailand extract.
- Places, streets and river (`places.bin`): © OpenStreetMap contributors, [ODbL](https://opendatacommons.org/licenses/odbl/), by way of the Protomaps basemap in [Thai Open Transit](https://github.com/Nukaze/thai-open-transit).
- Map tiles: [OpenFreeMap](https://openfreemap.org), © OpenMapTiles, © OpenStreetMap contributors.

Not connected with OTP, BTS, MRT, BMTA or Google.
