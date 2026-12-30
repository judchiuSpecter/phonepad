# PhonePad

A basic zController-style app: turn an Android phone into a virtual Xbox gamepad
for a PC over WiFi. The phone shows an on-screen controller (sticks, ABXY,
D-pad, bumpers/triggers, Start/Back) whose **button positions and sizes are
drag-adjustable in edit mode** and saved between runs. The PC side is a small
Python receiver that turns the phone's UDP packets into a real virtual gamepad
the OS/games see as hardware.

Status (Phase 1): Android app builds and lints clean; the wire protocol and the
receiver's decode path are tested with a synthetic packet sender. The Linux
virtual-pad output, the Windows backend, and on-phone multitouch still need
their first real-device test (see "Known limitations").

## Quick start — Linux PC

### 1. Prepare the receiver (one time)

```bash
sudo apt install python3-evdev
sudo usermod -aG input $USER        # then log out and back in
# uinput access, alternative/complement (install the provided udev rule):
sudo cp receiver/99-phonepad-uinput.rules /etc/udev/rules.d/
sudo udevadm control --reload
```

### 2. Run the receiver

```bash
cd ~/phonepad/receiver
python3 phonepad_receiver.py
```

It prints the IP address to enter on the phone, e.g. `10.0.0.123:48900`.
No driver install needed — games/Steam see a normal Xbox-style pad via
`/dev/uinput`.

### 3. Install and connect the phone

- Sideload `PhonePad-debug.apk` (repo root copy) — allow "install unknown apps"
  for your file manager/browser, or with USB debugging on:
  `adb install -r PhonePad-debug.apk`
- Phone and PC on the **same WiFi** (not guest network).
- In the app: enter the PC IP from step 2, port `48900`, tap **Connect**.
- The bottom-left readout on the controller screen shows live stick/button
  values — handy for checking multitouch works before launching a game.

There's also an **offline demo** button that opens the controller without a PC,
useful for arranging the layout.

### Adjusting the layout

Tap **Edit layout** → drag any control to move it, drag-then-release selects it
and the bottom panel's slider resizes it. **Done** returns to play mode,
**Reset** restores defaults. Layouts persist across app restarts
(normalized positions, so they survive rotation/resolution changes).

## Quick start — Windows PC (backend written, needs first real test)

1. Install the free **ViGEmBus** driver (required by the `vgamepad` library).
2. `pip install vgamepad`
3. Copy the `receiver/` folder to the Windows PC and run:
   `python phonepad_receiver.py --backend windows`
4. Allow the receiver through Windows Firewall when prompted (private + public).
5. Connect from the phone exactly as on Linux.

## Testing the receiver without a phone

```bash
# terminal 1: receiver in debug mode (prints decoded packets, no gamepad)
python3 receiver/phonepad_receiver.py --backend debug
# terminal 2: synthetic packets (stick sweeps, A/B/LT, d-pad, Start)
python3 receiver/test_sender.py --seconds 6
```

## Build the APK

```bash
cd ~/phonepad
mise exec -- ./gradlew assembleDebug
# output: app/build/outputs/apk/debug/app-debug.apk
```

## Protocol (v1, 18 bytes, little-endian)

Shared by `PadProtocol.kt` and `phonepad_receiver.py`:

| Offset | Field |
|---|---|
| 0 | magic `"PP"` |
| 2 | version u8 (=1), reserved u8 |
| 4 | sequence u16 (wraps) |
| 6 | left stick X i16 (−1000..1000) |
| 8 | left stick Y i16 (−1000 = up) |
| 10 | right stick X i16 |
| 12 | right stick Y i16 |
| 14 | LT u8, RT u8 (0..255) |
| 16 | buttons u16 bitmask: A B X Y LB RB LT RT Back Start L3 R3 DUp DDown DLeft DRight |

UDP, ~60 packets/sec with heartbeat; if the receiver hears nothing for 0.5 s it
centres the pad (watchdog) so sticks can't stick when the phone drops off WiFi.

## Project layout

```
app/src/main/java/com/phonepad/app/
  MainActivity.kt     connect screen + controller UI (Compose, multitouch, edit mode)
  PadProtocol.kt      packet encode, button bits, UDP sender, live pad state
  LayoutStore.kt      control definitions/defaults + saved-layout persistence
receiver/
  phonepad_receiver.py  linux (uinput) / windows (vgamepad) / debug backends
  test_sender.py        synthetic packet generator for receiver testing
  99-phonepad-uinput.rules
PhonePad-debug.apk    prebuilt APK (copy of the gradle output, for sideloading)
```

## Known limitations / next steps

- **Not yet runtime-tested on a phone** (emulator segfaults on this dev box
  before boot; first launch test is on a real phone). Multitouch behaviour —
  especially simultaneous stick + buttons — is the main thing to verify.
- **Linux uinput output** needs `python3-evdev` + the permission steps above;
  the error messages guide you if either is missing.
- **Windows backend is untested** — written against the `vgamepad` API as
  documented, but expect a debug round on a real Windows PC (driver present?
  firewall? API differences by library version?).
- Triggers are digital while held (0 → 255 instantly); analog ramp is a
  small follow-up. L3/R3 are separate small buttons, not stick presses.
- Sticks have fixed bases (no floating origin), Xbox layout only.
- Not yet: Bluetooth (SPP into the same receiver is the planned route), USB,
  mDNS/QR auto-discovery (manual IP for now), gyro steering, keyboard/mouse
  mode, DS4/Wii/GameCube layouts, multiple layout profiles.
