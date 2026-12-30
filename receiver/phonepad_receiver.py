#!/usr/bin/env python3
"""PhonePad receiver: UDP packets from the Android app -> virtual Xbox gamepad.

Backends:
  linux   - evdev/uinput virtual pad (no driver install; needs /dev/uinput access)
  windows - vgamepad (ViGEmBus) virtual Xbox 360 pad (untested on a real Windows PC yet)
  debug   - no virtual pad; just decodes and prints packets (protocol testing)

Protocol v1 (18 bytes LE): <2sBBHhhhhBBH
  magic "PP", version u8, reserved u8, seq u16,
  lx, ly, rx, ry i16 (-1000..1000; ly -1000 = stick full up),
  lt, rt u8 (0..255), buttons u16 bitmask (see BUTTON_NAMES).
"""

import argparse
import platform
import socket
import struct
import sys
import time

PORT_DEFAULT = 48900
PACKET = struct.Struct("<2sBBHhhhhBBH")
assert PACKET.size == 18

# bit index -> name (must match Btn in PadProtocol.kt)
BUTTON_NAMES = [
    "A", "B", "X", "Y", "LB", "RB", "LT", "RT",
    "BACK", "START", "L3", "R3",
    "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT",
]


class PadState:
    __slots__ = ("seq", "lx", "ly", "rx", "ry", "lt", "rt", "buttons")

    def __init__(self, seq=0, lx=0, ly=0, rx=0, ry=0, lt=0, rt=0, buttons=0):
        self.seq = seq
        self.lx, self.ly, self.rx, self.ry = lx, ly, rx, ry
        self.lt, self.rt = lt, rt
        self.buttons = buttons

    def is_neutral(self):
        return (self.lx == self.ly == self.rx == self.ry == 0
                and self.lt == self.rt == 0 and self.buttons == 0)

    def pressed_names(self):
        return [name for i, name in enumerate(BUTTON_NAMES) if self.buttons & (1 << i)]

    def describe(self):
        names = ",".join(self.pressed_names()) or "-"
        return (f"L({self.lx:+5d},{self.ly:+5d}) R({self.rx:+5d},{self.ry:+5d}) "
                f"LT={self.lt:3d} RT={self.rt:3d} [{names}]")


ZERO = PadState()


def decode(data: bytes):
    if len(data) != PACKET.size:
        return None
    magic, _ver, _res, seq, lx, ly, rx, ry, lt, rt, buttons = PACKET.unpack(data)
    if magic != b"PP":
        return None
    return PadState(seq, lx, ly, rx, ry, lt, rt, buttons)


def scale32(v1000):
    """Protocol axis (-1000..1000) -> XInput-style range (-32767..32767)."""
    return max(-32767, min(32767, int(v1000) * 32))


# ---------------------------------------------------------------- backends

class DebugBackend:
    def __init__(self, verbose=False):
        self.verbose = verbose
        self._ui = None
        self._last_print = 0.0
        self.count = 0

    def apply(self, state: PadState):
        self.count += 1
        now = time.monotonic()
        if self.verbose or now - self._last_print >= 0.25:
            self._last_print = now
            print(f"  #{self.count} seq={state.seq} {state.describe()}", flush=True)

    def close(self):
        pass


class LinuxUinputBackend:
    """Virtual Xbox-style gamepad via /dev/uinput (python-evdev)."""

    def __init__(self):
        try:
            from evdev import AbsInfo, UInput, ecodes as ec
        except ImportError as e:
            raise RuntimeError(
                "python-evdev is not installed. Install with:\n"
                "  sudo apt install python3-evdev        (Debian/Ubuntu)\n"
                "  pip install evdev                      (or into a venv)"
            ) from e
        self.ec = ec

        def absinfo(lo, hi):
            return AbsInfo(lo, hi, 0, 0, 0, 0)

        self._keymap = [
            (1 << 0, ec.BTN_SOUTH),   # A
            (1 << 1, ec.BTN_EAST),    # B
            (1 << 2, ec.BTN_WEST),    # X
            (1 << 3, ec.BTN_NORTH),   # Y
            (1 << 4, ec.BTN_TL),      # LB
            (1 << 5, ec.BTN_TR),      # RB
            (1 << 8, ec.BTN_SELECT),  # BACK
            (1 << 9, ec.BTN_START),   # START
            (1 << 10, ec.BTN_THUMBL),
            (1 << 11, ec.BTN_THUMBR),
        ]
        caps = {
            ec.EV_ABS: [
                (ec.ABS_X, absinfo(-32767, 32767)),
                (ec.ABS_Y, absinfo(-32767, 32767)),
                (ec.ABS_RX, absinfo(-32767, 32767)),
                (ec.ABS_RY, absinfo(-32767, 32767)),
                (ec.ABS_Z, absinfo(0, 255)),
                (ec.ABS_RZ, absinfo(0, 255)),
                (ec.ABS_HAT0X, absinfo(-1, 1)),
                (ec.ABS_HAT0Y, absinfo(-1, 1)),
            ],
            ec.EV_KEY: [code for _bit, code in self._keymap],
        }
        try:
            self._ui = UInput(caps, name="PhonePad Controller")
        except PermissionError as e:
            raise RuntimeError(
                "Cannot access /dev/uinput (permission denied). Fix once with:\n"
                "  sudo usermod -aG input $USER   # then log out/in\n"
                "  # and/or install receiver/99-phonepad-uinput.rules (see README)"
            ) from e

    def apply(self, state: PadState):
        ec, ui = self.ec, self._ui
        ui.write(ec.EV_ABS, ec.ABS_X, scale32(state.lx))
        ui.write(ec.EV_ABS, ec.ABS_Y, scale32(state.ly))   # evdev: up = negative (matches phone)
        ui.write(ec.EV_ABS, ec.ABS_RX, scale32(state.rx))
        ui.write(ec.EV_ABS, ec.ABS_RY, scale32(state.ry))
        ui.write(ec.EV_ABS, ec.ABS_Z, state.lt)
        ui.write(ec.EV_ABS, ec.ABS_RZ, state.rt)
        hat_x = (1 if state.buttons & (1 << 15) else 0) - (1 if state.buttons & (1 << 14) else 0)
        hat_y = (1 if state.buttons & (1 << 13) else 0) - (1 if state.buttons & (1 << 12) else 0)
        ui.write(ec.EV_ABS, ec.ABS_HAT0X, hat_x)
        ui.write(ec.EV_ABS, ec.ABS_HAT0Y, hat_y)
        for bit, code in self._keymap:
            ui.write(ec.EV_KEY, code, 1 if state.buttons & bit else 0)
        ui.syn()

    def close(self):
        if self._ui is not None:
            self._ui.close()
            self._ui = None


class WindowsVgamepadBackend:
    """Virtual Xbox 360 pad via vgamepad/ViGEmBus. Best effort; needs a real Windows test."""

    def __init__(self):
        try:
            import vgamepad as vg
        except ImportError as e:
            raise RuntimeError(
                "vgamepad is not installed. On the Windows PC run:\n"
                "  pip install vgamepad\n"
                "and install the free ViGEmBus driver (required by vgamepad)."
            ) from e
        self._pad = vg.VX360Gamepad()
        self._warned = set()
        # Map our protocol bit -> real XUSB_BUTTON flag (an int the ViGEm report expects,
        # not a name string - vgamepad's press_button() ORs this straight into wButtons).
        B = vg.XUSB_BUTTON
        self._BUTTONS = [
            (1 << 0, B.XUSB_GAMEPAD_A), (1 << 1, B.XUSB_GAMEPAD_B),
            (1 << 2, B.XUSB_GAMEPAD_X), (1 << 3, B.XUSB_GAMEPAD_Y),
            (1 << 4, B.XUSB_GAMEPAD_LEFT_SHOULDER), (1 << 5, B.XUSB_GAMEPAD_RIGHT_SHOULDER),
            (1 << 8, B.XUSB_GAMEPAD_BACK), (1 << 9, B.XUSB_GAMEPAD_START),
            (1 << 10, B.XUSB_GAMEPAD_LEFT_THUMB), (1 << 11, B.XUSB_GAMEPAD_RIGHT_THUMB),
            (1 << 12, B.XUSB_GAMEPAD_DPAD_UP), (1 << 13, B.XUSB_GAMEPAD_DPAD_DOWN),
            (1 << 14, B.XUSB_GAMEPAD_DPAD_LEFT), (1 << 15, B.XUSB_GAMEPAD_DPAD_RIGHT),
        ]

    def _call(self, what, fn):
        try:
            fn()
        except Exception as e:  # keep receiver alive; report each new problem once
            if what not in self._warned:
                self._warned.add(what)
                print(f"  [windows backend] {what} failed: {e}", flush=True)

    def apply(self, state: PadState):
        pad = self._pad
        self._call("reset", lambda: pad.reset())
        # XInput thumb Y is positive-up; phone ly is negative-up -> invert Y here.
        self._call("left_joystick", lambda: pad.left_joystick(
            x_value=scale32(state.lx), y_value=-scale32(state.ly)))
        self._call("right_joystick", lambda: pad.right_joystick(
            x_value=scale32(state.rx), y_value=-scale32(state.ry)))
        self._call("left_trigger", lambda: pad.left_trigger(value=state.lt))
        self._call("right_trigger", lambda: pad.right_trigger(value=state.rt))
        for bitmask, flag in self._BUTTONS:
            if state.buttons & bitmask:
                self._call(f"press {flag!r}", lambda f=flag: pad.press_button(button=f))
        self._call("update", lambda: pad.update())

    def close(self):
        try:
            if hasattr(self._pad, "release_all_buttons"):
                self._pad.release_all_buttons()
                self._pad.update()
        except Exception:
            pass


def make_backend(name, verbose=False):
    if name == "debug":
        return DebugBackend(verbose)
    if name == "linux":
        return LinuxUinputBackend()
    if name == "windows":
        return WindowsVgamepadBackend()
    # auto
    system = platform.system()
    if system == "Windows":
        return WindowsVgamepadBackend()
    if system == "Linux":
        return LinuxUinputBackend()
    raise RuntimeError(f"No virtual-gamepad backend for OS {system!r}; use --backend debug")


def lan_addresses():
    ips = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ips.append(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        for ip in socket.gethostbyname_ex(socket.gethostname())[2]:
            if ip not in ips:
                ips.append(ip)
    except OSError:
        pass
    return ips or ["<unknown>"]


def main(argv=None):
    ap = argparse.ArgumentParser(description="PhonePad receiver (phone WiFi -> virtual gamepad)")
    ap.add_argument("--host", default="0.0.0.0", help="bind address (default 0.0.0.0)")
    ap.add_argument("--port", type=int, default=PORT_DEFAULT, help=f"UDP port (default {PORT_DEFAULT})")
    ap.add_argument("--backend", default="auto", choices=["auto", "linux", "windows", "debug"],
                    help="virtual pad backend (default auto)")
    ap.add_argument("--verbose", action="store_true", help="print every packet (debug backend)")
    args = ap.parse_args(argv)

    try:
        backend = make_backend(args.backend, verbose=args.verbose)
    except RuntimeError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind((args.host, args.port))
    sock.settimeout(0.2)

    print("PhonePad receiver listening")
    print(f"  backend : {args.backend}")
    print(f"  port    : UDP {args.port}")
    for ip in lan_addresses():
        print(f"  enter on phone: {ip}:{args.port}")
    if args.backend == "windows" or (args.backend == "auto" and platform.system() == "Windows"):
        print("  note: allow the receiver through Windows Firewall when prompted.")
    print("  waiting for phone packets... (Ctrl+C to stop)")

    last_packet_at = 0.0
    last_source = None
    zeroed = True
    packets = 0
    t0 = time.monotonic()
    try:
        while True:
            try:
                data, addr = sock.recvfrom(2048)
            except socket.timeout:
                # Watchdog: if the phone went away mid-game, centre the sticks.
                if not zeroed and time.monotonic() - last_packet_at > 0.5:
                    backend.apply(ZERO)
                    zeroed = True
                    print("  phone silent >0.5s - pad centred (watchdog)", flush=True)
                continue
            state = decode(data)
            if state is None:
                print(f"  ignoring malformed packet from {addr}", flush=True)
                continue
            now = time.monotonic()
            if addr != last_source:
                print(f"  connected: phone at {addr[0]}:{addr[1]}", flush=True)
                last_source = addr
            last_packet_at = now
            zeroed = state.is_neutral()
            packets += 1
            backend.apply(state)
            if packets == 1:
                t0 = now
    except KeyboardInterrupt:
        elapsed = max(time.monotonic() - t0, 0.001)
        print(f"\nreceived {packets} packets in {elapsed:.1f}s ({packets / elapsed:.0f}/s)")
    finally:
        backend.apply(ZERO)
        backend.close()
        sock.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
