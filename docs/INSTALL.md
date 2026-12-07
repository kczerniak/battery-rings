# Installing Battery Rings

**English** · [Polski](INSTALACJA.md)

A short guide to installing the app on your phone and watch, no building required.

You need **two files** from the [Releases](../../../releases/latest) page. Both must come from the same release, otherwise the phone and watch apps won't talk to each other:

| File | Install on |
|---|---|
| `battery-rings-phone-vX.apk` | your phone (Android 13 or newer) |
| `battery-rings-watch-vX.apk` | your watch: Galaxy Watch4 or newer, or any Wear OS 3+ watch |

It works with any Wear OS watch paired with the phone. Galaxy Buds are optional: without them, the widget shows just the watch.

The app follows your phone's language (English or Polish). You can also pick its language in **Settings → Apps → Battery Rings → Language**.

---

## 1. Phone

1. Open the `battery-rings-phone-…apk` file on your phone, e.g. straight from a messaging app or from Downloads.
2. Android asks whether to let that app install other apps. Allow it.
3. If Play Protect warns about an unknown app, choose **More details → Install anyway**. This is normal for apps from outside the Play Store.
4. Open **Battery Rings** and tap **Grant permissions**: Bluetooth (nearby devices) and notifications.
5. Add the widget: tap **Add widget to home screen** in the app and confirm. You can also do it manually: long-press an empty spot on the home screen → **Widgets** → **Battery Rings**.

Have Galaxy Buds? Also tap **Allow running in the background** in the app and confirm with **Allow**. This keeps the L/R/case levels updating in the background without opening the app. Then put the earbuds in the case once and leave the lid open for a few seconds. The earbuds only know the case level while they are inside it, and the app remembers it. Outside the case, the widget shows the last reading as `~X%`.

---

## 2. Watch

There's no Play Store route for a file like this on the watch, so the app is installed over **wireless debugging**. It's a one-time job of about 5 minutes.

### Turn on developer options on the watch

1. On the watch: **Settings → About watch → Software**.
2. Tap **Software version** 7 times until you see a message about developer mode.
3. Go back to **Settings**. **Developer options** now appears at the bottom. Turn on **ADB debugging** and **Wireless debugging** there.
4. The watch and the computer (or phone, see below) must be on **the same Wi-Fi network**.

### Option A: from a computer (most reliable)

On a computer with [Android platform-tools](https://developer.android.com/tools/releases/platform-tools) (`adb`):

1. On the watch: **Wireless debugging → Pair new device**. The watch shows an IP:port and a 6-digit code.
2. On the computer:
   ```bash
   adb pair <IP>:<port from the pairing screen> <code>
   adb connect <IP>:<port from the Wireless debugging screen>
   adb install battery-rings-watch-…apk
   ```
3. Keep the watch screen on until the install finishes. Wear OS turns Wi-Fi off when the screen goes dark.

### Option B: from the phone only

Some Play Store apps do the same job as the computer, from your phone. For example [Wear APK Install](https://www.androidauthority.com/wear-apk-install-app-3621609/), [WearLoad](https://wearload.github.io/index_en.html) or [AnExplorer](https://anexplorer.io/features/apk-installer/watch-wear). Each one walks you through pairing with the code from the watch, as above, and then sends the `battery-rings-watch-…apk` file. We haven't tested them with this app.

### After installing

While the watch is still connected, run one more command. It lets the phone update the watch app later on its own (see [Updates](#5-updates)); the watch has no settings screen for this permission:

```bash
adb shell appops set cloud.kanvos.battwidget REQUEST_INSTALL_PACKAGES allow
```

There's nothing to launch on the watch, since the app has no screen. You can turn wireless debugging off again.

Open the app on your phone. After a few seconds it should show the watch battery, and the widget fills in.

---

## 3. Modes with the watch (optional)

The watch follows the modes you already have on the phone, and the other way round. The app doesn't add modes of its own: Android doesn't let apps start or even see modes created by someone else, so it recognises them by what they do.

**Phone:** in Battery Rings turn on **Modes with the watch**, then:
1. Tap **Allow Do Not Disturb access**.
2. Tap **Detect Pixel Bedtime mode** and allow notification access. The app reads only the Digital Wellbeing Bedtime notification. Android may call this a restricted setting for apps from outside the Play Store: **App info → ⋮ → Allow restricted settings**, then try again.
3. If your Theater mode turns on from calendar events, allow calendar access and pick that calendar under **Theater from the calendar**.

**Watch:** a watch has no screen for these permissions, so grant them once from the computer, with the same wireless debugging connection as during install:

```bash
adb shell pm grant cloud.kanvos.battwidget android.permission.WRITE_SECURE_SETTINGS
adb shell cmd notification allow_dnd cloud.kanvos.battwidget
adb shell appops set cloud.kanvos.battwidget SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener cloud.kanvos.battwidget/cloud.kanvos.battwidget.SleepCoverService
```

The last two let the app show its sleep screen (time and a **Turn off** button) every time you wake the watch while Sleep from the phone is on. **Turn off** ends Sleep on the watch and Bedtime on the phone. The app doesn't read the watch's notifications. The permissions stay until you uninstall the app, so updates keep them.

How it behaves:

| On the phone | On the watch |
|---|---|
| Bedtime (Digital Wellbeing) | Sleep (bedtime) mode |
| Silenced while an event from the chosen calendar is on | Theater |
| Any other silencing: DND or another mode | Do Not Disturb |

From the watch to the phone:
- Sleep, Theater or Do Not Disturb turned on on the watch silences the phone with Do Not Disturb. Android 15+ shows it as a mode named after the app.
- Turning Sleep off on the watch also turns Bedtime off on the phone.
- Theater from the calendar can't be turned off from the watch, since it isn't the app's mode. It ends with the event.

Tested on a Pixel with Android 17 and a Galaxy Watch7 with One UI Watch (Wear OS 6). On other watches Sleep and Theater may not switch.

---

## 4. Alarm on the watch (optional)

When an alarm rings on the phone, the watch rings with it: it vibrates and shows the time with **Turn off** and **Snooze**. What you tap on the watch happens on the phone too, and turning the alarm off on the phone silences the watch. It works with any clock app on the phone (Google Clock, Samsung Clock and others), because the app recognises a ringing alarm by its notification.

**Phone:** in Battery Rings turn on **Alarm on the watch**. If the app doesn't have notification access yet (the same access as Bedtime detection), tap **Allow notification access**. The app only looks at the notification of a ringing alarm. If the card shows **Allow display over other apps**, tap it too: alarms that start a routine, like the Bedtime wake-up alarm from Digital Wellbeing, turn off through Clock's own screen, and the app can open that screen from the watch only with this permission. **Try it on the watch** makes the watch ring right away, and the event log then shows which button you tapped.

**Watch:** to open its alarm screen over the watch face, the app needs the same permission as the sleep screen. If you didn't grant it in [Modes with the watch](#3-modes-with-the-watch-optional), run once:

```bash
adb shell appops set cloud.kanvos.battwidget SYSTEM_ALERT_WINDOW allow
```

Without it the watch only vibrates, and stops when the alarm stops on the phone.

- The watch rings only while it's connected to the phone. The phone alarm rings either way.
- Left alone, the watch stops when the phone alarm stops by itself, or after 10 minutes at the latest.

Tested on a Pixel with Android 17 and Google Clock, with a Galaxy Watch7.

---

## 5. Updates

From version 0.5.0 the app updates itself from the [Releases](../../../releases/latest) page, on the phone and on the watch.

- The phone checks for a new version once a day. **Check for updates** in the app checks right away and tells you either that a new version is available or that you have the latest one.
- Tap **Install updates automatically** once. Android asks whether Battery Rings may install apps; allow it. From then on new versions install on their own and the button disappears. Without this permission you only get a notification, and you install with **Update to X** in the app.
- The watch gets the same version as the phone, sent from the phone over the Bluetooth/Wi-Fi link they already share, and installs it itself. This needs the one-time `appops` command from [After installing](#after-installing). The phone shows the watch's version and update status in the **Updates** card.
- Before installing, the app checks that the file is Battery Rings, that it's newer, and that it's signed with the same key as the installed app. Android refuses anything else anyway.
- The only network access the app has is this check and download from GitHub.

Version 0.4.0 and older have no updater, so 0.5.0 has to be installed by hand once, on both the phone and the watch, the same way as above. The permissions you gave earlier stay.

---

## Troubleshooting

- **The widget says "No connected devices":** tap it to refresh. Check that the watch is connected to the phone in its companion app (e.g. Galaxy Wearable).
- **The watch never shows up:** the phone and watch apps must come from the same release, so their signatures match.
- **The watch battery doesn't change:** off the charger it refreshes about every 15 minutes, or when you tap the widget. On the charger it updates live and shows ⚡.
- **The watch doesn't ring with the phone alarm:** check that **Alarm on the watch** is on and has notification access, then tap **Try it on the watch**. If the watch only vibrates without a screen, it's missing the `appops` command from [Alarm on the watch](#4-alarm-on-the-watch-optional).
- **The watch doesn't update:** the **Updates** card on the phone says why. Usually it's the missing one-time `appops` command from [After installing](#after-installing), or the watch is out of range. The update waits on the phone and goes through when the watch is back.
- **Android refuses to install the app on the phone:** install it from a computer the same way as on the watch: `adb install battery-rings-phone-…apk`, with debugging turned on on the phone.

The app screen on your phone has an **Event log** that shows what's going on. It's useful when reporting a problem.
