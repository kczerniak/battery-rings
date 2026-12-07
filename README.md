<p align="center">
  <img src="docs/icon.svg" width="112" alt="Battery Rings icon">
</p>

<h1 align="center">Battery Rings</h1>

<p align="center"><b>English</b> · <a href="README.pl.md">Polski</a></p>

<p align="center">
  An Android home screen widget that shows the battery of your Wear OS watch (e.g. Galaxy Watch) and your
  Galaxy Buds (left, right and case separately), only while they are connected to your phone.
</p>

---

## Download

Ready-to-install APKs (phone + watch) are on the [Releases](../../releases/latest) page.
A step-by-step install guide, including the watch: [docs/INSTALL.md](docs/INSTALL.md).

The app is available in English and Polish and follows your phone's language. You can also pick it per app in **Settings → Apps → Battery Rings → Language**.

## What it shows

<p align="center">
  <img src="docs/widget-light.png" width="200" alt="Widget in light theme">
  &nbsp;&nbsp;
  <img src="docs/widget-dark.png" width="200" alt="Widget in dark theme">
</p>

The design is inspired by the Pixel's built-in battery widget. Each device is a level ring with an icon in the middle and the percentage below it.

- **Watch**: battery level, plus a ⚡ badge on the ring while charging. The badge appears within a second of putting the watch on the charger.
- **Earbuds**: left (L), right (R) and case separately, each with its own ⚡. Read live over Samsung's private protocol. If that channel isn't available, the widget falls back to the single value Android itself knows.
- **Case out of reach**: a dimmed ring with the last known reading, `~45%`.
- **Connected devices only**: disconnected devices disappear from the widget and the remaining rings get bigger. If nothing is connected, the widget says so.
- **Layout fits the size**: a 2×2 grid, a single row or a column, whichever gives the biggest rings.
- Colours come from your wallpaper (Material You), in both light and dark themes. Tapping the widget forces a refresh.
- **Modes with the watch** (optional): the watch follows the phone's Bedtime, calendar Theater mode and Do Not Disturb, and the other way round. Setup in [docs/INSTALL.md](docs/INSTALL.md#3-modes-with-the-watch-optional).
- **Alarm on the watch** (optional): when an alarm rings on the phone, the watch rings too, and you can turn it off or snooze it from the watch. Works with any clock app. Setup in [docs/INSTALL.md](docs/INSTALL.md#4-alarm-on-the-watch-optional).
- **Updates**: the app checks this repo's releases once a day and installs new versions itself, on the phone and the watch. Setup in [docs/INSTALL.md](docs/INSTALL.md#5-updates).

## How it works

The project has two modules with the same `applicationId`, which the Wearable Data Layer requires.

| Module | Role |
|---|---|
| `app` | Phone app: the widget (Jetpack Glance), reading the Buds, receiving the watch battery, a status screen with an event log |
| `wear` | Watch app with no UI: publishes the battery level over the Data Layer |

**Galaxy Buds** ([`BudsProtocol.kt`](app/src/main/java/cloud/kanvos/battwidget/BudsProtocol.kt), [`BudsService.kt`](app/src/main/java/cloud/kanvos/battwidget/BudsService.kt))

- When the earbuds connect (`ACL_CONNECTED`), a `connectedDevice` foreground service starts. It opens an RFCOMM channel to Samsung's SPP service (`2e73a4ad-332d-41fc-90e2-16bef06523f2`).
- The earbuds send `EXTENDED_STATUS_UPDATED` (0x61) right after connecting and `STATUS_UPDATED` (0x60) on every change. These frames carry the L, R and case levels plus charging flags.
- State is saved and the widget redrawn only when a value actually changes.
- The service stops when the earbuds disconnect. Its notification uses the lowest priority.
- As a fallback, the app reads the system battery level (HFP) through the hidden `getBatteryLevel()` API and the `BATTERY_LEVEL_CHANGED` broadcast.
- With battery optimisation turned off (the **Allow running in the background** button), Android lets the app start the service from the background, without opening the app. A Companion Device Manager association would also allow this, but its search dialog no longer lists already paired earbuds.
- Out of the case, the earbuds report the case level as 0 ("unknown"). The app remembers the last real reading and shows it dimmed as `~45%`.

**Galaxy Watch** ([`Reporter.kt`](wear/src/main/java/cloud/kanvos/battwidget/Reporter.kt), [`WatchLink.kt`](app/src/main/java/cloud/kanvos/battwidget/WatchLink.kt))

- The watch publishes a `/battery` DataItem (level, charging, timestamp) every 15 minutes and whenever the phone asks. The phone asks on connect, when the widget is tapped, and every 15 minutes.
- A job with a "charging" constraint starts the moment the charger is plugged in and sends the rising percentage while charging. When the charger is unplugged, the system stops the job and the app sends the not-charging state. The watch is only kept awake while it is on the charger.

**Alarm on the watch** ([`Alarms.kt`](app/src/main/java/cloud/kanvos/battwidget/Alarms.kt), [`AlarmRing.kt`](wear/src/main/java/cloud/kanvos/battwidget/AlarmRing.kt))

- The phone's notification listener spots a ringing alarm from any clock app: a notification with category `alarm` and a full-screen intent. It sends `/alarm/ring` to the watch with a Data Layer message, and `/alarm/stop` when the notification goes away.
- The watch vibrates with alarm usage (it gets through Do Not Disturb) and opens its own alarm screen from the background, which needs the "display over other apps" app-op. Samsung's watch Alarm app can't be used for this: other apps can only schedule its alarms by the minute, not start or remove them.
- **Turn off** or **Snooze** on the watch comes back as `/alarm/action`, and the phone taps the matching button in the alarm notification. Clock apps don't label their buttons, so the app matches them by name, falling back to their usual order.
- Alarms that start a routine (e.g. the Bedtime wake-up alarm) turn off through a Clock activity, which Android blocks when a background app sends it. The app passes its background-start privilege explicitly (`ActivityOptions`, Android 14+): a companion-device association is enough; otherwise, with "display over other apps", it sends the button from a brief invisible activity of its own.

**Updates** ([`Updater.kt`](app/src/main/java/cloud/kanvos/battwidget/Updater.kt), [`WatchUpdater.kt`](wear/src/main/java/cloud/kanvos/battwidget/WatchUpdater.kt))

- Once a day (WorkManager) and on **Check for updates**, the phone asks the GitHub API for the latest release and downloads the phone APK.
- Before installing it checks the package name, a higher `versionCode` and the signing certificate against the installed app, then installs with `PackageInstaller`. With the "install unknown apps" permission and `USER_ACTION_NOT_REQUIRED`, an app updating itself doesn't need a confirmation (Android 12+).
- The watch always gets the phone's version: the phone downloads the watch APK of its own release and publishes it as an asset of the `/update/watch` DataItem. The Data Layer delivers it when the watch is in range. The watch checks it the same way and installs it itself, then reports the result on `/update/status`.

## Requirements

- An Android 13+ phone with Google Play services.
- A Wear OS 3+ watch paired with that phone.
- Galaxy Buds+ or newer (the protocol with the 0xFD/0xDD frame markers). The original Galaxy Buds (2019) are not supported.

Tested on a Pixel 11 Pro (Android 17), Pixel 10a, Galaxy Watch7 (Wear OS 6), Galaxy Watch4, Galaxy Buds2 and Galaxy Buds FE.

## Building

You need JDK 17+ and the Android SDK with platform 37.2. The command-line tools are enough, Android Studio is not required.

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleDebug
```

Output:
- `app/build/outputs/apk/debug/app-debug.apk` – phone
- `wear/build/outputs/apk/debug/wear-debug.apk` – watch

A release build (R8, ~3 MB instead of ~40 MB) needs a signing key. Its path and password go in
`~/.gradle/gradle.properties`, never in the repository:

```properties
BATTWIDGET_KEYSTORE=/path/to/key.jks
BATTWIDGET_KEYSTORE_PASSWORD=...
```

```bash
./gradlew assembleRelease
```

The phone and watch apps must be signed with the same key. Updating an installed app also requires
the same key as the previous version.

Unit tests (Buds frame parser, device names, version comparison):

```bash
./gradlew :app:testDebugUnitTest
```

## Installing

Both apps must be signed with **the same key**, otherwise the Data Layer won't connect them. Debug builds made on one computer meet this.

1. **Watch:** Settings → Developer options → Wireless debugging → "Pair new device". Then:
   ```bash
   adb pair <ip>:<pairing-port> <code>
   adb connect <ip>:<port>
   adb -s <ip>:<port> install wear/build/outputs/apk/debug/wear-debug.apk
   ```
   Wear OS turns Wi-Fi off when the screen goes dark, so keep the screen on during the install.
   `adb mdns services` shows the current port.
2. **Phone:** over USB, or over Wi-Fi the same way:
   ```bash
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```

## First launch

1. Open **Battery Rings** on the phone and grant the permissions (Bluetooth, notifications).
2. Tap **Allow running in the background** and confirm with **Allow**. Without this, Android won't let the app start reading the earbuds in the background.
3. Tap **Add widget to home screen**, or add it manually: long-press the home screen → Widgets → **Battery Rings**.
4. Optionally tap **Install updates automatically**. For the watch to update too, run once: `adb shell appops set cloud.kanvos.battwidget REQUEST_INSTALL_PACKAGES allow`.

The app screen shows the current state and an event log. The logcat tags are `BattWidget` (phone) and `BattWidgetWear` (watch).

## Known limitations

- **The Galaxy Buds plugin for Galaxy Wearable** may hold the same RFCOMM channel. The widget then shows a single value instead of L/R/case, and the log reports an RFCOMM error.
- **Case level**: the earbuds only know it while they sit in the open case. Outside the case, the widget shows the last known reading as `~X%`, and "—" before the first reading. Closing the case disconnects the earbuds from the phone.
- **Watch battery off the charger** refreshes about every 15 minutes, or when you tap the widget.
- The system-level earbud battery reading uses a hidden Android API and may stop working in future Android versions. The L/R/case reading doesn't depend on it.

## Acknowledgements

The frame format and status message layout of the Galaxy Buds come from the reverse engineering done in
[GalaxyBudsClient](https://github.com/timschneeb/GalaxyBudsClient) (Tim Schneeberger, GPL-3.0).
The code in this repository is written from scratch; only the protocol description was taken from that project.

## Trademarks

Battery Rings is an independent hobby project. It is not affiliated with, sponsored or endorsed by Samsung Electronics or Google.
Galaxy, Galaxy Buds and Galaxy Watch are trademarks of Samsung Electronics Co., Ltd.
Android, Wear OS and Pixel are trademarks of Google LLC. These names are used only to indicate which devices the app works with.

## License

[Apache License 2.0](LICENSE). The software is provided "as is", without warranty of any kind.
