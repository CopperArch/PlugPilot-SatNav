# Plug Pilot SatNav

Sat nav for electric cars (76 models) in the UK and Europe. It plans the route, the charging stations to stop at, how long to charge at each one, and the arrival time and battery. Also: live map, spoken turn-by-turn directions, speed limits and camera warnings, Tesla-style charging plans, Waze-style road reports, on the phone and on Android Auto.

## Install on the phone
1. It installs straight over version 1.0.1 (then called SealNav) and keeps your settings. Uninstall anything older first.
2. Copy `PlugPilotSatNav-1.1.0.apk` to the phone, open it and allow the install.
3. Allow precise location, then tap the battery at the top and set today's charge.

## Android Auto
Android Auto only shows navigation apps that came from a trusted source such as Google Play. Its "Unknown sources" developer setting does not cover this kind of app (developer.android.com/training/cars/testing). The proper way for a private app is a Google Play developer account with **Internal App Sharing** or an **internal test track**: upload the app, open the link on the phone, install it from there. Neither needs a public listing.
Without that, the phone app still works by itself in a holder.

Spoken requests come from the phone's assistant: "navigate to...", mute, end the trip, time to go, avoid tolls, report a crash. Android only offers them to apps that declare the `androidx.car.app.action.NAVIGATE` and `geo.action` intents.

The car's battery level is read through Android Auto when the car shares it and the driver allows it (`car/CarBattery.kt`). Not every make does.

## Chargers
- 6,276 UK rapid CCS sites are built in, so planning works from saved data. `chargers_eu.tsv` adds over 35,000 in 35 other European countries (no live status or prices there).
- The map shows chargers within 5 miles of the route, or 50 miles of the car without one. Settings can show all of them, which uses about twice the memory.
- Each charger says whether it can be paid for on the spot, with a button to the network's website (`networks.tsv`). The trip preview lists networks to join before setting off.
- Long trips are asked for in parts, because the public Valhalla server refuses more than 1,500 km at once (`Routing.valhalla`).
- Tapping a charger shows plugs, power, how many are free, the price, and the cost to charge this car. It is fetched again on every opening and every 3 minutes while open.
- 4,855 sites have live data. It comes from operators' open data (required by the Public Charge Point Regulations 2023), gathered by the volunteer project OEVM: status about hourly, prices daily. InstaVolt and Gridserve need an agreement or a key, so their sites show plug details only.

## Optional keys (Settings)
- National Highways (standard, free key from developer.data.nationalhighways.co.uk, "Road and Lane Closures"): live and planned closures on England's motorways and major A roads. Shown on the map, and full closures are routed around, before and during a trip. It has no traffic speeds.
- TomTom (optional, free key): live traffic delays. Without it, times ignore traffic.
- Open Charge Map: adds newest sites on a route, and details for chargers without live data.

## Road reports between phones
`server/` is a small report server (Python, no dependencies): `docker compose up -d` in that folder, behind an https tunnel or proxy that points at `server/run/reports.sock`. It has no network of its own, sees one data folder (`SEALNAV_DATA` in `server/.env`) and deletes every report within 12 hours. Put the address in Settings > Report server, or build with `-PreportsUrl=https://...`. Until then reports stay on the phone that made them. Waze does not share its reports, so only Plug Pilot drivers' reports appear.

## Where things are
- `app/src/main/java/uk/sealnav/`: `core` (cars, energy, charging plans), `data` (roads, closures, chargers, reports, settings), `nav` (the trip in progress, voice), `map`, `ui` (phone screens, one file each), `car` (Android Auto, battery level from the car).
- `server/` report server, `store/` Google Play listing, pictures and logo, `tools/` scripts that build the charger and map data.
- The app's internal ID is still `uk.sealnav`, so updates install over older versions.

## Build
JDK 17 and Android SDK 36. `./gradlew :app:assembleRelease` needs `keystore.properties` (kept outside the project; never commit it).
- Tests: `./gradlew :app:testDebugUnitTest`, add `-Plive` for real roads and chargers; `python3 server/test_reports.py`.
- `cartest` build type: runs the car screens on an Android Automotive emulator.
- Fresh charger data: `tools/build_data.py`, then `tools/add_details.py`, then `tools/build_europe.py`, then `tools/add_payment.py` (each file says how).

## Data credits
OpenStreetMap contributors (ODbL), OpenMapTiles, OpenFreeMap, Valhalla/FOSSGIS, Photon, postcodes.io, Open-Meteo, Open Charge Map (CC BY 4.0), charge point operators and National Chargepoint Registry (OGL v3.0), OEVM.

## Licence

Copyright (c) 2026 CopperArch. All rights reserved. The code is public to read, not to copy, and the names "Plug Pilot", "Plug Pilot SatNav" and "SealNav" and the logo may not be used by anyone else. See [LICENSE](LICENSE).
