# Wendougee Lita BLE protocol (reverse-engineered)

As used by Wendougee's official app, E-Bar.

Source: HCI snoop capture `capture/btsnoop_hci.log`, 2026-10-10 (log times are UTC = local −2h), app `com.g472631889.stf` v3.1.0.
Decode with `python -I tools/btsnoop_att.py capture/btsnoop_hci.log > capture/att.txt`, then `tools/modbus_regs.py`.

## Transport
Telink BLE SPP service. Two characteristics, both notify-enabled (CCCDs at 0x002B, 0x002E written `01 00`):

| Handle | UUID | Use |
|---|---|---|
| 0x002A | `00010203-0405-0607-0809-0A0B0C0D2B10` | **Modbus RTU** frames: write-without-response to send, notifications for replies |
| 0x002D | `00010203-0405-0607-0809-0A0B0C0D2C10` | Proprietary `FF 55 FF FF <cmd> 00 <len> <data> <sum>` channel (handshake/info, see below) |

Modbus: slave id `0x01`, standard CRC-16/Modbus (little-endian) at the end. Functions seen: 01 read coils, 03 read holding, 05 write coil, 06 write single reg, 10 write multiple regs. No encryption.

## Holding registers — settings (read at connect: `03 0000 x37`)
| Reg | Meaning | Evidence |
|---|---|---|
| 8 | Steam boiler target °C | 119 at connect → wrote 129, 115 |
| 9 | Brew boiler target °C | 93 at connect → wrote 89, 92 |
| others 0–36 | unknown (50,50,3,…,695,…,60,90,90,…,600,50,50) | TBD from decompile |

Write example (brew = 92): `01 10 0009 0001 02 005C <crc>`.

## Live status — polled ~5 Hz: coils `01 00B6 x7` + regs `03 057C x20`
Coil 0xB6 bit0 = brewing active.

| Reg (0x057C+i) | Meaning (tentative) | Shot values |
|---|---|---|
| +1 | Shot timer, 0.1 s | 0 → 108… |
| +4 | Steam boiler temp, 0.1 °C | 101.2 → 108.7 (heating to 115) |
| +5 | Brew boiler temp, 0.1 °C | 94.0 → 89.2 during shot (target 92) |
| +6 | Pressure, 0.1 bar (updates ~1 Hz) | 0.7–1.1 during preinfusion, peak ~7.0 |
| +7 | Cumulative water, ml? | 2 → 54 |
| +13 | Weight / volume? | 0 → 18 |
| +18 | Flow rate? | 2–8 |

Confirmed with E-Bar Lite on 2026-10-10: pressure (+6) only changes ~1×/s in the machine even when polled at 13–17 Hz;
+7 ended at 68–71 while +13 ended at 22–23 for ~20 s shots → +7 = total pump water, +13 = assumed in-cup grams (to be checked against a scale).
Each Modbus request costs ~60–70 ms round trip regardless of size (BLE interval was 15 ms), so read the whole block per poll.

Other polls: `03 0183 x16` on another screen; `01 00B6 x7` + `03 057C x20` on dashboard; status reply `01 01 01 00` for coils.

### Status block 0x057C, all 20 registers (from the 2026-10-10 capture; only 7 ever left zero)
| idx | Meaning | Confidence |
|---|---|---|
| 1 | Shot timer, 0.1 s; keeps its final value after the shot | confirmed |
| 4 | Steam boiler temperature, 0.1 °C | confirmed |
| 5 | Brew boiler temperature, 0.1 °C | confirmed |
| 6 | Pressure, 0.1 bar (changes ~1×/s) | confirmed |
| 7 | Pump water total, ml (counter, resets at shot start) | confirmed |
| 13 | "In cup" counter: **exactly idx 7 ÷ 3 (integer)**, in 782 of 783 polls of the capture and in all 4 later shots. Not a measurement; ignore it. The app's old flow chart was the pump flow ÷ 3 because of this | confirmed |
| 18 | Pump flow in whole ml/s (matches the slope of idx 7: 8 ↔ 7.7–8.1 ml/s) | confirmed by correlation |
| 0,2,3,8–12,14–17,19 | always 0 in this capture | unknown |

Settings registers (block `03 0000 x37`): reg 8 = steam target °C, reg 9 = brew target °C (both confirmed by writes + read-back).

## Profile registers (inferred; revised 2026-10-13)
A profile is a list of timed segments, one block of 9 registers each starting at 0x0808 (`0x0808 + 9·i`), of which the app writes 6.
The captured Normal profile is `4 s @ 1.0 bar › 1 s @ 4.0 bar › 3 s @ 9.0 bar › 40 s @ 1.3 ml/s`:
- Pressure segment: `[seconds, tenths of bar, 0, 0, 0, 0]`.
- Flow segment: `[seconds, 0, tenths of ml/s, 0, 1, 1]` (block 0x0823 = `[40, 0, 13, 0, 1, 1]`). The pump ran at about 1.3 ml/s after the
  pressure segments in the capture (idx 18 = 1, pump counter slope 1.3), and with a fine grind that flow drove pressure to 11 bar.
  The two trailing 1s are assumed to mark flow mode; not proven.
- A segment with 0 s is skipped. A shot whose last block was a timed flow segment ended on its own: the user's Rinse (4 s pressure, two 0 s
  blocks, 10 s flow) ended at 13.8 s with nobody pressing STOP. But a profile of one 4 s / 9 bar block followed by three all-zero blocks did NOT
  end after 4 s (read back from the machine: `0800: 1 1 1 1 80 0 0 0 | 4 90 0 0 0 0 0 0 0 | 0 …`, so the write was exact; the shot timer
  showed 14.2 s). How the firmware ends a shot is unknown, so the app stops it itself 0.6 s after the profile's total time
  (`Machine.stopShotIfBrewing`: the brew coil is a toggle, so the brewing flag is re-read first or a late stop would start a new shot).
- The profile registers read back fine up to at least 0x0877, all zero past block 4.
- Header 0x0800 = `[1, 1, 1, 1, 80, 0, 0]`, always written unchanged (meaning unknown; maybe it relates to the four blocks).
- The app writes at least 4 blocks, and blanks blocks left over from an earlier longer profile. **Segments 5 and up are untested**: it is not known
  how many blocks the machine honours. To find out, read 0x0800–0x08FF back while the machine is connected (see `Machine.readRegisters`).

## Starting a shot (20:12:28 local)
1. Write profile to regs 0x0800–0x0828 (5 × FC10 writes):
   - `0800 x7`: `1 1 1 1 80 0 0`  (header — 80 = ?)
   - `0808 x6`: `4 10 0 0 0 0`     (segment 1 — preinfusion 4 s set by user)
   - `0811 x6`: `1 40 0 0 0 0`     (segment 2)
   - `081A x6`: `3 90 0 0 0 0`     (segment 3)
   - `0823 x6`: `40 0 13 0 1 1`    (tail)
   Segments are 9 registers apart; exact field meaning TBD from decompile.
2. `06 0057 = 2` (mode select?)
3. Coil 0x96 pulse: `05 0096 FF00` then `05 0096 0000` → start.
4. Same coil 0x96 pulse again (20:12:49) → stop.

Profiles are NOT stored on the machine; the app writes the profile right before each shot.

## 0x002D channel at connect
- RX `9A 00 01 00` (status), TX `8C 00 01 00` → RX `8C 00 02 0x 00` ×3
- TX `04 00 0A "<10 ASCII characters>"` (an ID of the machine or of its pairing with the official app; whether the machine
  needs it is untested), TX `9A 00 00`, TX `07 00 01 01`
- Frame checksum: the last byte is (sum of all the bytes before it + 1) mod 256, checked against all four frames.
- GT Coffee replays these frames; the ID comes from `machine.bindCode` in `ebar-lite/machine.properties` (git-ignored).
  To find yours, capture the official app connecting (Android developer options → Bluetooth HCI snoop log) and look for
  the `04 00 0A` frame on handle 0x002D with `tools/btsnoop_att.py`.
