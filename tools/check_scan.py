#!/usr/bin/env python3
"""Compares a raw scan with what pretend_scanner.py should have delivered, pixel by pixel.

check_scan.py RAW dpi width rows channels side turned(0/1) sheet_inches
"""
import sys
import pretend_scanner as fake

raw, (dpi, w, h, channels, side, turned), inches = sys.argv[1], map(int, sys.argv[2:8]), float(sys.argv[8])
stride, bad = w * channels, 0
want = fake.expected_rows(dpi, 0, 0, w, h, side, channels == 3, bool(turned), page_h=int(inches * fake.UNITS))
with open(raw, "rb") as f:
    for y, row in enumerate(want):
        if f.read(stride) != row:
            bad += 1
            if bad == 1: print("first wrong row:", y)
    if f.read(1): print("extra data"); bad += 1
print("%d wrong rows of %d" % (bad, h))
sys.exit(bad > 0)
