# CVDrive

An optional companion to [CVapp](https://github.com/hariolu/cvapp) for Coyotes Vision houses. It records your drives on your phone and hands them to your house's Car Trips.

- **It wakes by itself.** You pair the car's OBD dongle once, through Android's own companion-device sheet. Android then wakes CVDrive whenever the dongle comes into reach.
- **It records only while the car is on.** A trip opens only when the engine computer answers. A Bluetooth OBD dongle stays awake with the key off, so seeing it nearby proves nothing. The trip keeps:
  - every PID the car offers, both decoded and as raw bytes;
  - trouble codes;
  - the battery voltage;
  - the phone's GPS route, recorded only while a trip is open.

  A stop under 10 minutes counts as the same trip.
- **It only ever reads.** The OBD code refuses any request that would clear codes, run tests or write to the dongle.
- **It syncs at home only.** When the phone is on Wi-Fi and finds your house on the local network, sealed trips go to the house and are marked delivered. Pairing with the house uses a code from CV Panel. The key you get can only upload trips: it is not a Home Assistant token. A trip is deleted from the phone 30 days after the house confirmed it, and never before.

- **It shows the drive.** Live numbers while you drive, then every trip with its route, charts by group, and what the engine did: warm-up, battery at the start, charging, a fill-up.
- **The map is offline.** Settings → Maps downloads the states you pick over Wi-Fi, from OpenStreetMap data by Protomaps. With no map, the route is drawn as a line. Nothing is fetched while you look at a trip.

- **It updates itself.** CVDrive is not in any store. It asks this repository's releases for a new version a few times a day and offers it; Settings → Updates checks at once. Nothing is offered or installed while a trip is being recorded.

Without the location permission a trip is recorded with no route.

No Google services, no analytics, no telemetry. The libraries are `kotlinx-coroutines` and MapLibre, which draws the map.

## Install

Download the APK from the [latest release](https://github.com/hariolu/cvdrive/releases/latest) and open it on the phone (Android 12 or later, arm64). Later versions come through the app.

## The dongle

CVDrive was developed with an ELM327-compatible Bluetooth LE dongle, the Veepeak OBDCheck BLE. It works with any dongle that offers a serial-like GATT service, such as `FFF0`, `FFE0` or `18F0`.

## Build

JDK 17 and the Android SDK (platform 35):

```
./gradlew testDebugUnitTest assembleDebug
```

The unit tests run the OBD side against a fake dongle. That fake answers with bytes recorded from a real 2018 Nissan Frontier, with the VIN's serial masked.

Release builds are signed with the same key as CVapp. The key never enters this repository; without it, `assembleRelease` produces an unsigned APK.

## Layout

- `obd/`: the ELM327 protocol, the PID table, the read-only guard and the polling session. These are plain Kotlin and are tested on the JVM.
- `trip/`: one SQLite file per trip (`meta`, `channels`, `samples`, `raw`, `gps`, `events`), the trip's life (open, hold, seal) and the GPS.
- `house/`: pairing with the house and the upload job.
- `map/`: choosing, downloading and serving the offline maps.
- `update/`: finding, downloading and installing a new version from GitHub Releases ([how to release](docs/RELEASING.md)).
- `ui/`: the pages, the charts and the map.
- `design/`: what the icons and the map style are generated from. `design/icon/icon.py` draws the launcher icon from the mascot.
- `DriveService`, `DongleWatch`, `HomeActivity`: the foreground service, the companion-device wake-up and the screen.

