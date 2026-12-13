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

No Google services, no analytics, no telemetry. The one library is `kotlinx-coroutines`.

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
- `DriveService`, `DongleWatch`, `MainActivity`: the foreground service, the companion-device wake-up and the one screen.

The trip format is the same one used by Blackbox, the earlier in-truck recorder.
