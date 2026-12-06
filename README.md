<p align="center"><img src="docs/icon/gt-coffee.svg" alt="GT Coffee" width="140"></p>

<h1 align="center">GT Coffee</h1>

A small, fast Android app that drives a **Wendougee Lita** espresso machine directly over Bluetooth, with live
pressure, flow and weight charts, shot profiles, a shot history, **stop-by-weight with a Bookoo scale**, and grind
settings pulled from **Home Assistant**. No account, no cloud, no ads: the tablet talks to the machine and the scale
itself, and everything is stored on the tablet.

> **Unofficial.** GT Coffee is a personal project, not affiliated with or endorsed by Wendougee or Bookoo. The machine's
> Bluetooth protocol was worked out from the traffic of Wendougee's official E-Bar app (see [docs/protocol.md](docs/protocol.md)). Use it
> at your own risk: it starts and stops a machine that makes hot water and steam under pressure.

![Main screen](docs/screenshots/main.png)

## Tested on

- **A 10-inch Amazon Fire tablet (Fire OS 8, Android 11), in landscape**, mounted next to the machine. That is the
  layout it was designed for and the only device it has been used on.
- It has **not been tested on any other device**. It should install on Android 10 and later, and there is a stacked
  layout for narrow screens, but phones, portrait mode and other tablets are untested.
- Machine: Wendougee Lita. Scale: Bookoo Themis Mini.

## Features

### Machine control
- Connects straight to the machine over Bluetooth LE (Modbus RTU over the machine's serial characteristic) and polls it
  about five times a second. Reconnects on its own.
- **Three shot buttons** (Rinse, Normal, Decaf), each running the profile you assign to it. The button that started a
  shot turns into **STOP**; the others wait until it ends.
- **Rinse** is fixed: it runs its profile but is never saved to history and has no grind value. **Normal** and
  **Decaf** can be renamed (Profiles → *Edit*), and each can take its grind value from any Home Assistant helper, or none.
- **Brew and steam boiler temperatures**, live, and their targets can be read and changed in Settings.
- The machine doesn't reliably end a shot after the last segment, so the app ends it itself just after the profile's
  total time (it re-reads the brewing flag first, because the same button press would otherwise start a new shot).

### Shot profiles
- Any number of timed segments (up to 12), each holding a **pressure** (bar) or a **flow** (ml/s) target.
- The whole profile is written to the machine right before every shot, so profiles live in the app, not the machine.
- Optional **target weight** per profile (needs the scale, below).
- The profile's targets are drawn as dotted lines on the live charts.

### Live charts
- **Pressure** (0–10 bar).
- **Weight and flow** together: weight in the cup on the left axis (cream, filled), pump flow on the right axis (cyan,
  thin line), each axis labelled in its line's colour. The weight axis starts at 0–10 g and smoothly grows as the cup
  fills. The target weight is a dashed line.
- Lines are smoothed at draw time without lagging behind the newest reading.

### Bluetooth scale and stop-by-weight
- Settings → **Find scale** searches for Bookoo scales (Themis Mini, Themis Ultra); pick yours once and the app
  reconnects to it whenever it is switched on. The main screen shows the machine and the scale separately (green =
  connected, amber = connecting or asleep, grey = not set up), with the scale's battery.
- **Stop by weight**: the shot ends when the cup reaches the profile's target weight.
  - Coffee keeps landing after the stop (Bluetooth and command delays, the pump winding down, the puck dripping), so
    the stop is sent early by **`drip grams + lead seconds × flow`**: more grams early at a fast flow than at a slow one.
  - Both numbers are **learned**: after every shot stopped by weight, the app waits for the drips to settle, records
    the real overshoot at that flow, and fits the two numbers to your last 10 such shots. Settings shows what it has
    learned and can reset it.
- Handled on purpose:
  - The scale is tared when a shot starts, and the reading at the start counts as zero anyway, so a cup that wasn't
    tared (or a tare that arrives late) doesn't count as coffee.
  - A sudden jump of several grams (putting the cup down, lifting it, a hand on the scale) is not counted as coffee.
  - One noisy reading can't end a shot (two in a row are needed), and nothing is stopped in the first 2 seconds.
  - Scale not connected at the start, or lost during the shot: the shot simply runs for the profile's time, and the
    chart says so. A shot that never reaches its target is ended by the profile, and the chart says that too.
- After each shot the chart shows the final weight against the target, e.g. *Final 36.3 g · target 36.0 g (+0.3)*.

### Shot history
![Shot history](docs/screenshots/history.png)

- Every shot except Rinse is saved with its profile, grind setting, duration, peak pressure, brew temperature,
  final and target weight, and the full pressure, flow and weight curves.
- Tap a shot to see it in the same layout as the live screen, with the button that made it lit up. Swipe far left
  to delete one.

![A saved shot](docs/screenshots/shot.png)

### Grind settings from Home Assistant
- Normal and Decaf show the grinder setting to use, e.g. **Normal · 22**, read from two Home Assistant helpers:
  `input_number.coffee_grind` (Normal) and `input_number.decaf_grind` (Decaf) by default; each can be changed in
  Profiles → *Edit*. The value is saved with each shot.
- With no Home Assistant connection the buttons just show their names, and shots are saved without a grind value.
- The values update live (Home Assistant WebSocket), and the app reconnects by itself.
- Because the values live in Home Assistant, anything that can change a Home Assistant helper can change them. For
  example, with the helpers exposed to Google Assistant (through Home Assistant Cloud or the Google Assistant
  integration) you can say **"Hey Google, set the coffee to 25"** to a Google speaker, and the new value shows up on
  the button a moment later.

### Tablet niceties
- Full screen, keeps the screen on, clock and tablet battery in the corner.
- Optional **kiosk mode** (screen pinning) so the tablet stays on the app.

## Setting it up

### 1. Your machine's details (private, never committed)

```
cd ebar-lite
copy machine.properties.example machine.properties
```

Fill in `machine.properties`:
- `machine.address`: your Lita's Bluetooth address.
- `machine.bindCode`: the 10-character ID the official app sends when it connects. Leave it empty if you don't know
  it; [docs/protocol.md](docs/protocol.md) explains how to find it in a Bluetooth capture.
- `ha.defaultUrl`: the Home Assistant address the Settings screen starts with.

`machine.properties` is in `.gitignore`. Keep it that way.

### 2. Build and install

Needs JDK 17 and the Android SDK (platform 35); Android Studio has both. Then, in `ebar-lite/`:

```
gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Close the official app first: the machine accepts only one Bluetooth connection at a time.

### 3. Home Assistant (optional)

1. In Home Assistant, create two **Number** helpers: `input_number.coffee_grind` and `input_number.decaf_grind` (or
   use your own and enter them in Profiles → *Edit*).
2. Create a **long-lived access token** (your profile → Security).
3. In GT Coffee: Settings → *Grind values from Home Assistant*, enter the address and paste the token, then
   **Save & connect**.

The token is stored encrypted with a key kept in the Android Keystore, is never written to logs or backups, and is only
sent to the Home Assistant address you entered. The address is plain `http` on your local network, so only use it on a
network you trust.

### 4. Scale (optional)

Switch the scale on, then Settings → *Scale* → **Find scale** and tap it. On Android 11 and older, Android requires the
location permission and Location switched on to search for Bluetooth devices (only while searching). Then set a
**Stop at weight** in any profile.

## Project layout

| Path | What |
|---|---|
| `ebar-lite/` | The Android app (Kotlin, plain Android views, no other dependencies than OkHttp). |
| `docs/ebar-lite.md` | How the app works inside, and things learned the hard way. |
| `docs/protocol.md` | The Lita's Bluetooth protocol, as far as it is known. |
| `tools/` | Scripts used to decode Bluetooth captures of the official app. |

## Questions, ideas, problems

Please open an [issue](../../issues) on this repository.

## Licence

[MIT](LICENSE). Wendougee, Lita, E-Bar, Bookoo, Themis, Home Assistant and Google are trademarks of their respective owners
and are named here only to say what this app works with.
