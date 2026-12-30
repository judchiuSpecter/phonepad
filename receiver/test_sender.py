#!/usr/bin/env python3
"""Synthetic PhonePad packet sender - test the receiver without a phone.

Usage: python3 test_sender.py [--host 127.0.0.1] [--port 48900] [--seconds 6]
"""

import argparse
import math
import socket
import struct
import time

PACKET = struct.Struct("<2sBBHhhhhBBH")
A = 1 << 0
B = 1 << 1
LT = 1 << 6
START = 1 << 9
DPAD_LEFT = 1 << 14


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=48900)
    ap.add_argument("--seconds", type=float, default=6.0)
    args = ap.parse_args()

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    seq = 0
    t0 = time.monotonic()
    sent = 0
    print(f"sending synthetic packets to {args.host}:{args.port} for {args.seconds}s")
    while time.monotonic() - t0 < args.seconds:
        t = time.monotonic() - t0
        if t < 1.0:        # press A, left stick sweeps right then up
            lx, ly, buttons = int(800 * math.sin(t * 3)), 0, A
            rx = ry = lt = 0
        elif t < 2.0:      # left stick full up, B, LT half
            lx, ly, buttons, lt = 0, -1000, B | LT, 128
            rx = ry = 0
        elif t < 3.0:      # right stick circle, dpad left
            lx = ly = lt = 0
            rx, ry = int(900 * math.cos(t * 4)), int(900 * math.sin(t * 4))
            buttons = DPAD_LEFT
        elif t < 4.0:      # neutral, then Start pulse at the end
            lx, ly, rx, ry, lt = 0, 0, 0, 0, 0
            buttons = START if t > 3.8 else 0
        else:              # stick wiggle, no buttons
            lx, ly = int(500 * math.sin(t * 6)), int(500 * math.cos(t * 6))
            rx = ry = lt = buttons = 0

        data = PACKET.pack(b"PP", 1, 0, seq & 0xFFFF, lx, ly, rx, ry, lt, 0, buttons)
        sock.sendto(data, (args.host, args.port))
        seq += 1
        sent += 1
        time.sleep(1 / 60)

    for _ in range(30):  # neutral packets so the receiver watchdog stays happy
        sock.sendto(PACKET.pack(b"PP", 1, 0, seq & 0xFFFF, 0, 0, 0, 0, 0, 0, 0),
                    (args.host, args.port))
        seq += 1
        time.sleep(1 / 60)
    print(f"sent {sent} packets + 30 neutral")


if __name__ == "__main__":
    main()
