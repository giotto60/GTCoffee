# GT Coffee (E-Bar Lite)

Shown on the tablet as **GT Coffee** with the Wendougee icon; the package is still `com.ebarlite` so the data carries over.

Native Android app (plain Android views, no accounts) that talks to the machine directly over Bluetooth. Source in `ebar-lite/`;
build with the Gradle wrapper (`gradlew assembleDebug` in `ebar-lite/`, see the README), install with `adb install -r`.
Protocol notes: `protocol.md`.

The machine's Bluetooth address (and the ID the app sends at connect) come from `ebar-lite/machine.properties`, which is
git-ignored; copy `machine.properties.example` to start. Close the original app first: the machine accepts one connection at a time.

## Things learned the hard way
- The "in cup" register is just the pump counter ÷ 3, so flow is computed from the pump counter (ml/s, what the machine's own display shows).
- `launchMode="singleTask"`: before it, starting the app from the launcher while an earlier copy was open made two windows, each with its own
  Bluetooth link and recorder (every shot saved twice, double polling). `Modbus.answers` also checks a reply's size, not just its function code.
- A child added to a vertical `LinearLayout` without explicit layout params is match-parent and does not count toward a wrap-content parent's
  width, which clips labels. Always pass `LayoutParams(-2, -2)` in blocks that size to their content.

## Screens
- **Main** (`shotLayout` in `Ui.kt`, shared with a saved shot): Reset / Profiles / History / Settings down the left edge; shot timer, brew and
  steam temperature and connection status down the right edge; the pressure and flow charts one above the other in the middle; three shot
  buttons underneath, each showing its grind value ("Normal · 25") while Home Assistant is connected. The button that started a shot turns into STOP; the others are disabled
  until it ends. When a shot starts from a button, its profile's targets are drawn as dotted lines on the charts. On a narrow screen the
  columns collapse into one stack. The app is full screen (system bars hidden; swipe from the edge to show them briefly).
- **Profiles**: choose which profile each button runs; rename Normal and Decaf and pick their grind helpers (`ButtonSettings` in
  `Profile.kt`; Rinse is fixed); create, edit and delete profiles. A profile is any number (up to 12) of timed
  segments, each a pressure (bar) or flow (ml/s) target.
- **History**: every shot except Rinse is saved when it ends (profile and its segments, grind value, duration, peak, brew temperature, and
  the pressure and pump curves). The list shows a small pressure graph (with a 0 to 10 bar axis) per shot. Tap one to see it in the same
  layout as the live screen. Swipe a row far to the left to delete it: the hint reads "Swipe left to delete", then "Delete", and only
  releasing while it reads "Delete" deletes (`SwipeDeleteRow.kt`; the row resists after the hint is fully shown).
- **Settings**: read and set the brew and steam target temperatures, with the actual temperatures shown live; the Home Assistant
  connection for the grind values; and kiosk mode.
- Every "− value +" control (`Stepper`) also lets you tap the number and type one.

## Kiosk mode
The Fire OS lock screen sits above apps (checked: even with `showWhenLocked` the app stays paused behind it), so an app alone cannot skip it.
Settings has an opt-in "kiosk mode" that pins the app (screen pinning, `startLockTask`): Android asks to confirm once, the system buttons stop
leaving the app, and with "ask for PIN before unpinning" off the tablet should wake straight into it. Untested on the machine's tablet.
The lock screen itself can be switched off with `adb shell locksettings set-disabled true` (undo with `false`); that is a system security
setting, so it was left for the owner to run.

## Charts
Samples are kept raw; at draw time each point is a triangular-weighted average of its neighbours (0.7 s for pressure, 0.5 s for flow)
drawn as curves through midpoints. Pressure is fixed at 0–10 bar (higher values are clipped); flow runs 0–3 ml/s and grows if exceeded.
Flow is the slope of the pump counter over a window that stretches from 1 s to 4 s until it spans 3 ml (`FlowRate.kt`).

## Grind values (Home Assistant)
`HaGrind` reads each button's helper (by default `input_number.coffee_grind` for Normal and `input_number.decaf_grind` for Decaf,
changeable in Profiles) over REST, keeps them current over the WebSocket `state_changed` feed, reconnects with backoff and re-reads them
after a reconnect or a change of helper. The long-lived token is typed into Settings and stored
encrypted with a key in the Android Keystore (`Secrets.kt`); it is never in the source or in backups. The value showing when a shot starts
is saved with it. While Home Assistant is unreachable the buttons show only their names, and shots are saved without a grind value.

## Database
`Store.kt` (SQLite, version 2). Version 2 moved profiles to segments, added the pump curve and the profile to each shot, and cleaned up the
shots that the two-window bug had saved twice and the Rinse shots.

## Scale (Bookoo Themis Mini / Ultra)
`Scale.kt`. Service 0x0FFE; weight notifications on 0xFF11 (`03 0B`, sign at byte 6, grams × 100 big-endian at 7..9,
battery % at 13); commands on 0xFF12 (tare `03 0A 01 00 00 08`). Chosen once in Settings → Find scale (a 10 s scan; on
Android 11 / Fire OS this needs the location permission and Location on, only while searching), then reconnected to
by address whenever it wakes. A connected link that sends nothing for 4 s is treated as asleep and reopened.
The main screen shows two status lines: Machine and Scale (green dot = connected, amber = connecting/away, grey = not set up).

## Stop by weight
A profile can have a target weight (`target_tenths`, 0 = off). `WeightStop.kt`:
- The scale is tared when a shot button starts a shot; on top of that the reading at the start of the shot is this
  shot's zero, so an untared cup or a late tare doesn't count.
- A jump of more than 4 g between two readings (~0.1 s) is a cup or hand, not coffee: the zero moves with it.
- The stop is sent when `weight + drip + lead × flow` reaches the target on two readings in a row, never in the
  first 2 s. `lead` (s) covers what scales with flow (Bluetooth delay, the stop reaching the machine, the pump winding
  down); `drip` (g) is what the puck drips whatever the flow. Starts at 0 g + 1.0 s. After each weight-stopped shot,
  (flow at the stop, real overshoot) joins the last 10 such shots and a line is fitted through them; while those
  shots' flows spread less than 0.3 g/s only `lead` is fitted (through zero). Settings shows it and can reset it.
- After the shot the app keeps following the weight until it is steady (0.2 g over 1.5 s, at least 2.5 s, at most 8 s)
  and saves that as the shot's final weight.
- No scale connected at the start: the shot runs on the profile's time and the chart says so. Scale lost during the
  shot: the same. The profile's own end still stops a shot that never reaches the target.

## Bottom chart
`WeightFlowChart.kt`: weight (left axis, cream, thick line with filled area) and flow (right axis, cyan, thin line);
the grid follows the weight axis. The weight axis starts at 0–10 g and eases up to the next round number as the
weight passes it. The pressure chart uses the same plot width so the time axes line up.
