#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
# Copyright (c) 2026 the canon-print project
#
# Permission is hereby granted, free of charge, to any person obtaining a copy
# of this software and associated documentation files (the "Software"), to deal
# in the Software without restriction, including without limitation the rights
# to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
# copies of the Software, and to permit persons to whom the Software is
# furnished to do so, subject to the following conditions: The above copyright
# notice and this permission notice shall be included in all copies or
# substantial portions of the Software.  THE SOFTWARE IS PROVIDED "AS IS",
# WITHOUT WARRANTY OF ANY KIND.
"""A pretend Canon PIXMA MX920 on the network (standard library only).

It listens on
  UDP+TCP 8612 (+offset)  scanner: BJNP, IVEC XML and the binary scan commands
  UDP+TCP 8611 (+offset)  printer: BJNP identity, status / ink, print stream

and is strict: everything a client does that the protocol notes do not allow
is logged as "WARN ..." and collected for the exit report (--report FILE, JSON).
What a real MX920 would do in those cases is NOT known; this is a test double.

The scanned picture is a pure function of the physical position, so a test can
compute the exact expected pixels with expected_rows() from this module:
  red   = left to right ramp        green = top to bottom ramp
  blue  = constant per page side    grey  = weighted sum of the three
plus a black "L" in the top-left corner (its long arm points down) and one
black bar per page side to the right of it (side 1 = one bar, side 2 = two...).
"""
import argparse
import json
import re
import signal
import socket
import struct
import sys
import threading
import time

UNITS = 2400                    # picture coordinates are 1/2400 inch
GLASS_W = 638 * 32              # 8.507 in
GLASS_H = 877 * 32              # 11.69 in
RAMP_H = 1050 * 32              # 14 in, so green has the same scale everywhere

HDR = struct.Struct(">4sBBHHHI")
OK, BUSY, FAILED = 0x0606, 0x1414, 0x1515


# ------------------------------------------------------------------ picture

def _boxes(side):
    """Black rectangles (x0, y0, x1, y1) in 1/2400 inch."""
    yield (600, 600, 900, 2400)         # L: long arm, 0.25in from the corner
    yield (900, 2100, 1800, 2400)       # L: foot
    for i in range(side):               # page counter
        x = 2400 + i * 480
        yield (x, 600, x + 240, 1200)


def _blue(side):
    return (40 + 53 * side) % 256


class Picture:
    """One page side; row(y) gives RGB or grey bytes for a window."""

    def __init__(self, dpi, x, w, side, rgb, page_w, page_h, rotated):
        self.dpi, self.x, self.w, self.side = dpi, x, w, side
        self.rgb, self.rot = rgb, rotated
        self.pw, self.ph = page_w, page_h
        self.step = UNITS // dpi
        self.cols = [self._map_u((x + i) * self.step) for i in range(w)]
        self.red = [self._red(u) for u in self.cols]
        self.cache = {}

    def _map_u(self, u):
        return self.pw - self.step - u if self.rot else u

    @staticmethod
    def _red(u):
        return max(0, min(255, u * 255 // GLASS_W))

    def row(self, y):
        v = y * self.step
        if self.rot:
            v = self.ph - self.step - v
        green = max(0, min(255, v * 255 // RAMP_H))
        spans = tuple((a, c) for a, b, c, d in _boxes(self.side) if b <= v < d)
        key = (green, spans)
        hit = self.cache.get(key)
        if hit is None:
            hit = self._make(green, spans)
            if len(self.cache) > 64:
                self.cache.clear()
            self.cache[key] = hit
        return hit

    def _make(self, green, spans):
        blue = _blue(self.side)
        dark = [any(a <= u < c for a, c in spans) for u in self.cols] \
            if spans else None
        if self.rgb:
            out = bytearray(3 * self.w)
            out[0::3] = bytes(self.red)
            out[1::3] = bytes([green]) * self.w
            out[2::3] = bytes([blue]) * self.w
            if dark:
                for i, d in enumerate(dark):
                    if d:
                        out[3 * i:3 * i + 3] = b"\0\0\0"
            return bytes(out)
        table = [(r * 30 + green * 59 + blue * 11) // 100 for r in range(256)]
        out = bytearray(table[r] for r in self.red)
        if dark:
            for i, d in enumerate(dark):
                if d:
                    out[i] = 0
        return bytes(out)


def expected_rows(dpi, x, y, w, h, side=1, rgb=True, rotated=False,
                  page_w=int(8.5 * UNITS), page_h=11 * UNITS):
    """Rows a correct client must end up with (list of bytes)."""
    pic = Picture(dpi, x, w, side, rgb, page_w, page_h, rotated)
    return [pic.row(y + i) for i in range(h)]


# ------------------------------------------------------------------ logging

class Log:
    def __init__(self, path=None, quiet=False):
        self.f = open(path, "w", buffering=1) if path else None
        self.quiet = quiet
        self.t0 = time.time()
        self.warnings, self.events = [], []
        self.lock = threading.Lock()

    def __call__(self, text, *args):
        if args:
            text = text % args
        line = "%8.3f %s" % (time.time() - self.t0, text)
        with self.lock:
            if self.f:
                self.f.write(line + "\n")
            if not self.quiet:
                print(line, flush=True)

    def warn(self, text, *args):
        if args:
            text = text % args
        self.warnings.append(text)
        self("WARN %s", text)

    def event(self, kind, **data):
        self.events.append(dict(kind=kind, **data))


# ------------------------------------------------------------------ scanner

XML_REPLY = (
    '<?xml version="1.0" encoding="utf-8" ?>'
    '<cmd xmlns:ivec="http://www.canon.com/ns/cmd/2008/07/common/">'
    '<ivec:contents><ivec:operation>%sResponse</ivec:operation>'
    '<ivec:param_set servicetype="scan"><ivec:response>%s</ivec:response>'
    '<ivec:response_detail>%s</ivec:response_detail>'
    '</ivec:param_set></ivec:contents></cmd>')


class ScanEngine:
    """The command layer: message() in, bytes for the client to read out."""

    def __init__(self, opt, log):
        self.o, self.log = opt, log
        self.sheets = opt.pages
        self.job = False            # between StartJob and EndJob
        self.shifted = False
        self.reset_session()
        self.last_seen = time.time()

    def reset_session(self):
        self.session = False        # between start-session and abort
        self.gammas = 0
        self.param = None
        self.running = False
        self.busy_left = self.o.busy
        self.back_pending = False
        self.sides_done = 0
        self.warm = 0
        self.page = None

    # -- framing

    def message(self, msg):
        now = time.time()
        if self.job and now - self.last_seen > self.o.session_timeout:
            self.log.warn("scan job was idle %.0fs, dropped",
                          now - self.last_seen)
            self.job = self.shifted = False
            self.reset_session()
        self.last_seen = now
        if msg.startswith(b"<?xml"):
            return self.xml(msg)
        if len(msg) < 16:
            self.log.warn("command shorter than 16 bytes: %s", msg.hex())
            return struct.pack(">HHI", FAILED, 0, 0)
        op, z1, z2, z3, length = struct.unpack(">HHIII", msg[:16])
        if z1 or z2 or z3:
            self.log.warn("cmd %04x: bytes 2..11 are not zero: %s",
                          op, msg[:16].hex())
        body = msg[16:]
        if body:
            if length != len(body):
                self.log.warn("cmd %04x: length field %d, payload %d",
                              op, length, len(body))
            if sum(body) & 0xFF:
                self.log.warn("cmd %04x: bad checksum", op)
                return struct.pack(">HHI", FAILED, 0, 0)
        if not self.job:
            self.log.warn("cmd %04x before StartJob", op)
        elif not self.shifted:
            self.log.warn("cmd %04x before ModeShift", op)
        handler = getattr(self, "op_%04x" % op, None)
        if handler is None:
            self.log.warn("unknown command %04x", op)
            return struct.pack(">HHI", FAILED, 0, 0)
        want = {0xDB20: 0, 0xEE20: 2056, 0xD820: 56, 0xD920: 0, 0xEF20: 0,
                0xDA20: 0, 0xF320: 0, 0xD420: 0, 0xFF20: 0}.get(op)
        if want is not None and len(body) != want:
            self.log.warn("cmd %04x: payload is %d bytes, expected %d",
                          op, len(body), want)
        status, data = handler(body, length)
        head = struct.pack(">HBB4x", status, 0, 0x21 if status == BUSY else 0)
        if op == 0xD420:
            return head + data if status == OK else head
        if data is None or status != OK:
            return head
        if length != len(data) + 1:
            self.log.warn("cmd %04x: asked for %d bytes, reply has %d",
                          op, length, len(data) + 1)
        return head + data + bytes([-sum(data) & 0xFF])

    # -- XML envelope

    def xml(self, msg):
        text = msg.decode("utf-8", "replace")
        m = re.search(r"<ivec:operation>(\w+)</ivec:operation>", text)
        name = m.group(1) if m else "?"
        result, detail = "OK", ""
        if name == "StartJob":
            if self.job:
                self.log.warn("StartJob while the previous job was not ended")
                result, detail = "NG", "PCScanning"
            else:
                self.job = True
                self.shifted = False
                self.reset_session()
        elif name == "VendorCmd" and "ModeShift" in text:
            if not self.job:
                self.log.warn("ModeShift without StartJob")
            self.shifted = True
        elif name == "EndJob":
            if not self.job:
                self.log.warn("EndJob without StartJob")
            if self.session:
                self.log.warn("EndJob before the scan session was closed")
            self.job = self.shifted = False
            self.reset_session()
        else:
            self.log.warn("unknown XML operation %s", name)
            result = "NG"
        self.log("XML %s -> %s %s", name, result, detail)
        self.log.event("xml", op=name, result=result)
        return (XML_REPLY % (name, result, detail)).encode()

    # -- binary commands

    def op_db20(self, body, length):
        if self.busy_left > 0:
            self.busy_left -= 1
            self.log("start session -> busy")
            return BUSY, None
        if self.session:
            self.log.warn("start session twice")
        self.session = True
        self.log("start session")
        self.log.event("session")
        return OK, None

    def op_ee20(self, body, length):
        self.gammas += 1
        if len(body) == 2056:
            if body[0] != 0x10 or body[2:4] != b"\x08\x04" or body[1]:
                self.log.warn("gamma header is %s", body[:4].hex())
            table = struct.unpack("<1024H", body[4:2052])
            if any(a > b for a, b in zip(table, table[1:])):
                self.log.warn("gamma table goes down (byte order?)")
            self.log("gamma table %d: [0]=%d [512]=%d [1023]=%d",
                     self.gammas, table[0], table[512], table[1023])
            self.log.event("gamma", mid=table[512], last=table[1023])
        return OK, None

    def op_d820(self, b, length):
        if not self.session:
            self.log.warn("scan parameters without start session")
        if self.gammas != 3 and self.sides_done == 0:
            self.log.warn("%d gamma tables sent, expected 3", self.gammas)
        if len(b) != 56:
            return FAILED, None
        xres, yres, x, y, w, h = struct.unpack(">HHIIII", b[8:28])
        p = dict(source=b[0], duplex=b[2], duplex2=b[3], calibrate=b[5],
                 xdpi=xres & 0x7FFF, ydpi=yres & 0x7FFF, x=x, y=y, w=w, h=h,
                 colour=b[0x1C], bpp=b[0x1D])
        self.log("scan parameters %s", p)
        self.log("  raw %s", b.hex())
        self.log.event("params", **p)
        bad = []
        if not (xres & 0x8000 and yres & 0x8000):
            bad.append("resolution has no 0x8000 flag")
        if p["source"] not in (1, 2):
            bad.append("source")
        adf = p["source"] == 2
        if (p["duplex"], p["duplex2"]) not in ((1, 0), (3, 3)):
            bad.append("duplex bytes")
        if p["duplex"] == 3 and not adf:
            bad.append("duplex from the glass")
        limit = 600 if adf else 2400
        if p["xdpi"] != p["ydpi"] or p["xdpi"] not in \
                [75 * 2 ** i for i in range(6)] or p["xdpi"] > limit:
            bad.append("resolution %d for this source" % p["xdpi"])
        if (p["colour"], p["bpp"]) not in ((8, 24), (4, 8)):
            bad.append("colour format")
        if w == 0 or w % 32 or x % 32:
            bad.append("x and w must be multiples of 32")
        if not bad:
            k = p["xdpi"] / 75
            if x + w > 640 * k + 31:
                bad.append("right edge beyond the scan width")
            if y + h > (1050 if adf else 877) * k:
                bad.append("bottom edge beyond the scan length")
            if h < 16:
                bad.append("fewer than 16 lines")
        fixed = {1: 1, 0x1F: 1, 0x20: 0xFF, 0x21: 0x81, 0x23: 2, 0x24: 1,
                 0x30: 1}
        known = set(fixed) | {0, 2, 3, 5, 0x1C, 0x1D, 55} | set(range(8, 28))
        for i, v in enumerate(b):
            if i in fixed and v != fixed[i]:
                bad.append("byte %02x is %02x, usually %02x" % (i, v, fixed[i]))
            elif i not in known and v:
                bad.append("byte %02x is %02x, usually 00" % (i, v))
        for text in bad:
            self.log.warn("scan parameters: %s", text)
        hard = [t for t in bad if not t.startswith("byte")]
        if hard:
            return FAILED, None
        self.param = p
        return OK, None

    def op_d920(self, body, length):
        p = self.param
        if not p:
            self.log.warn("start scan without parameters")
            return FAILED, None
        if self.running:
            self.log.warn("start scan while a page is still running")
        adf, dup = p["source"] == 2, p["duplex"] == 3
        back = False
        if adf:
            if dup and self.back_pending:
                back, self.back_pending = True, False
            elif self.sheets > 0:
                self.sheets -= 1
                self.back_pending = dup
            else:
                self.log.warn("start scan with an empty feeder")
                return FAILED, None
        self.sides_done += 1
        side = self.sides_done
        rgb = p["bpp"] == 24
        rot = back and not self.o.back_upright
        dpi = p["xdpi"]
        page_h = int(self.o.sheet_length * UNITS) if adf else GLASS_H
        self.pic = Picture(dpi, p["x"], p["w"], side, rgb,
                           int(8.5 * UNITS), page_h, rot)
        rows = min(p["h"], max(0, page_h * dpi // UNITS - p["y"]))
        self.next_y, self.end_y = p["y"], p["y"] + rows
        self.pending = bytearray()
        last = adf and not self.sheets and not self.back_pending
        self.final = 0x28 if not last else self.o.last_flag
        self.running, self.blocks = True, 0
        self.warm = self.o.warmup
        self.out_of_data = False
        self.param = None
        self.log("start scan: side %d%s%s, %d lines of %d bytes", side,
                 " (back)" if back else "", " rotated" if rot else "",
                 rows, p["w"] * (3 if rgb else 1))
        self.log.event("page", side=side, back=back, rotated=rot, lines=rows)
        return OK, None

    def op_da20(self, body, length):
        ready = 1
        if self.warm > 0:
            self.warm -= 1
            ready = 0
        self.log("status -> %s", "ready" if ready else "calibrating")
        return OK, bytes([ready, 0, 0, 0, 0, 0, 0])

    def op_f320(self, body, length):
        d = bytearray(15)
        d[1] = 0 if self.sheets else 1
        d[2] = 0 if self.back_pending else 1
        d[7] = d[9] = 1
        self.log("feeder status -> sheets=%d back side pending=%s",
                 self.sheets, self.back_pending)
        return OK, bytes(d)

    def op_ff20(self, body, length):
        return OK, bytes(15)

    def op_d420(self, body, length):
        if not self.running:
            self.log.warn("read image while no page is running")
            return FAILED, None
        if self.warm > 0:
            self.log.warn("read image before the scanner reported ready")
        if self.o.fail_at and self.blocks + 1 >= self.o.fail_at:
            self.log("read image -> failed (as told by --fail-at)")
            self.running = False
            return FAILED, None
        room = length - 8
        if self.o.block_delay:
            time.sleep(self.o.block_delay / 1000)
        self.blocks += 1
        if self.out_of_data:
            if length != 40:
                self.log.warn("after flag 20 the request should be 40, is %d",
                              length)
            self.running = False
            self.log("image block: 0 bytes, flags %02x (end of side %d)",
                     self.final, self.sides_done)
            self.log.event("page-end", flags=self.final)
            return OK, struct.pack(">B3xI", self.final, 0)
        if self.o.idle_every and self.blocks % self.o.idle_every == 1:
            self.log("image block: nothing yet")
            return OK, struct.pack(">B3xI", 0, 0)
        size = min(room, self.o.block)
        while len(self.pending) < size and self.next_y < self.end_y:
            self.pending += self.pic.row(self.next_y)
            self.next_y += 1
        data = bytes(self.pending[:size])
        del self.pending[:size]
        flags = 0
        if not self.pending and self.next_y >= self.end_y:
            if self.o.joint_end:
                flags = self.final
                self.running = False
                self.log.event("page-end", flags=flags)
            else:
                flags = 0x20
                self.out_of_data = True
        self.log("image block: %d bytes, flags %02x", len(data), flags)
        return OK, struct.pack(">B3xI", flags, len(data)) + data

    def op_ef20(self, body, length):
        self.log("abort / close scan session")
        self.log.event("abort", running=self.running)
        keep = self.sides_done
        self.reset_session()
        self.sides_done = keep
        return OK, None


# ------------------------------------------------------------------ BJNP

class Device:
    def __init__(self, opt, log):
        self.o, self.log = opt, log
        self.engine = ScanEngine(opt, log)
        self.sessions = {}
        self.next_session = 0x0101
        self.stop = threading.Event()
        self.lock = threading.RLock()
        self.dialog = 0x1234

    def identity(self):
        o = self.o
        return ("MFG:Canon;CMD:BJL,BJRaster3,BSCCe,NCCe,IVEC,IVECPLI;SOJ:CHMP;"
                "MDL:%s;CLS:PRINTER;DES:Canon %s;VER:1.030;STA:10;FSI:03;"
                % (o.model, o.model)).encode("ascii")

    def status(self):
        o = self.o
        inks = [i.split("=") for i in o.ink.split(",") if i]
        if o.status_format == "xml":
            body = "".join("<ivec:ink><ivec:color>%s</ivec:color><ivec:level>"
                           "%s</ivec:level></ivec:ink>" % (c, l)
                           for c, l in inks)
            return ('<?xml version="1.0" encoding="utf-8" ?><cmd xmlns:ivec='
                    '"http://www.canon.com/ns/cmd/2008/07/common/">'
                    '<ivec:contents>%s</ivec:contents></cmd>' % body).encode()

        def state(level):
            return "SET" if level > 20 else "LOW" if level > 0 else "IO"
        ctk = ",/,".join("%s,%s" % (c, state(int(l))) for c, l in inks)
        text = ("BST:%02X;SFA:00;CHD:CL;CIL:OK;CIR:%s;HRI:OTH;DBS:NO;DWS:NO;"
                "DOC:NO;DSC:NO;DJS:%s;CTK:%s;HCF:DI;"
                % (o.bst, o.ink, "ID" if o.paper_out else "NO", ctk))
        # libinklevel only copes with a length whose high byte is not zero;
        # "PAD" is an invention of this fake, clients must skip unknown tags.
        text = text.encode() + b"PAD:" + b"0" * max(0, 260 - len(text)) + b";"
        return struct.pack(">H", len(text) + 2) + text

    @staticmethod
    def reply(dev, cmd, seq, session, payload=b""):
        return HDR.pack(b"BJNP", dev | 0x80, cmd, 0, seq, session,
                        len(payload)) + payload

    def check(self, data, dev, where):
        if len(data) < 16:
            self.log.warn("%s: %d byte packet", where, len(data))
            return None
        magic, d, cmd, zero, seq, session, length = HDR.unpack(data[:16])
        if magic != b"BJNP":
            if magic != b"MFNP":        # laser protocol probe, ignore silently
                self.log.warn("%s: magic %r", where, magic)
            return None
        if d & 0x80:
            return None
        if d != dev:
            self.log.warn("%s: device type %d, expected %d", where, d, dev)
        if zero:
            self.log.warn("%s: bytes 6-7 are %04x", where, zero)
        return d, cmd, seq, session, length

    # -- UDP

    def udp(self, sock, dev):
        where = "udp%d" % sock.getsockname()[1]
        while not self.stop.is_set():
            try:
                data, peer = sock.recvfrom(65536)
            except socket.timeout:
                continue
            except OSError:
                return
            head = self.check(data, dev, where)
            if not head:
                continue
            d, cmd, seq, session, length = head
            body = data[16:]
            if length != len(body):
                self.log.warn("%s cmd %02x: length field %d, got %d", where,
                              cmd, length, len(body))
            with self.lock:
                out = self.udp_command(where, dev, cmd, seq, session, body,
                                       sock)
            if out is not None:
                try:
                    sock.sendto(out, peer)
                except OSError as e:
                    self.log("%s: cannot answer %s: %s", where, peer, e)

    def udp_command(self, where, dev, cmd, seq, session, body, sock):
        log = self.log
        if cmd == 0x01:
            ip = socket.inet_aton(self.o.announce or "127.0.0.1")
            log("%s discover seq=%d", where, seq)
            return self.reply(dev, cmd, seq, 0,
                              b"\x00\x01\x08\x00\x06\x04" +
                              bytes.fromhex(self.o.mac) + ip)
        if cmd == 0x30:
            text = self.identity()
            log("%s identity", where)
            return self.reply(dev, cmd, seq, 0,
                              struct.pack(">H", len(text) + 2) + text)
        if cmd == 0x10:
            if len(body) != 392:
                log.warn("%s job details are %d bytes, expected 392", where,
                         len(body))
            names = [body[a:b].decode("utf-16-be", "replace").split("\0")[0]
                     for a, b in ((8, 72), (72, 136), (136, 392))]
            sid = self.next_session
            self.next_session = self.next_session % 0xFFFE + 1
            self.sessions[sid] = dev
            log("%s job details host=%r user=%r title=%r -> session %04x",
                where, *names, sid)
            log.event("job", dev=dev, host=names[0], user=names[1],
                      title=names[2])
            return self.reply(dev, cmd, seq, sid)
        if cmd == 0x11:
            if self.sessions.pop(session, None) is None:
                log.warn("%s close for unknown session %04x", where, session)
            log("%s close session %04x", where, session)
            log.event("close", dev=dev)
            return self.reply(dev, cmd, seq, session)
        if cmd == 0x20 and dev == 1:
            log("%s printer status", where)
            return self.reply(dev, cmd, seq, session, self.status())
        if cmd == 0x32 and dev == 2:
            kind = struct.unpack(">H", body[:2])[0] if len(body) >= 2 else -1
            want = {0: 80, 1: 80, 2: 116, 5: 100}.get(kind)
            if want != len(body):
                log.warn("%s poll type %d is %d bytes, expected %s", where,
                         kind, len(body), want)
            log("%s button poll type %d", where, kind)
            if kind in (2, 5) and body[4:8] != struct.pack(">I", self.dialog):
                log.warn("%s poll type %d has dialog %s", where, kind,
                         body[4:8].hex())
            return self.reply(dev, cmd, seq, session,
                              struct.pack(">4xIII20x", self.dialog, 0x14, 0))
        log.warn("%s: unknown command %02x", where, cmd)
        return None

    # -- TCP

    def tcp(self, sock, dev):
        while not self.stop.is_set():
            try:
                conn, peer = sock.accept()
            except socket.timeout:
                continue
            except OSError:
                return
            conn.settimeout(self.o.session_timeout)
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            self.log("tcp%d connection from %s", sock.getsockname()[1], peer[0])
            try:
                (self.scan_stream if dev == 2 else self.print_stream)(conn)
            except (OSError, EOFError) as e:
                self.log("tcp%d ended: %s", sock.getsockname()[1],
                         e or "closed by client")
            finally:
                conn.close()

    @staticmethod
    def exactly(conn, n):
        buf = bytearray()
        while len(buf) < n:
            part = conn.recv(min(n - len(buf), 1 << 16))
            if not part:
                raise EOFError()
            buf += part
        return bytes(buf)

    def next_packet(self, conn, dev):
        head = self.exactly(conn, 16)
        got = self.check(head, dev, "tcp")
        if not got:
            raise OSError("lost BJNP framing")
        d, cmd, seq, session, length = got
        if self.sessions.get(session) != dev:
            self.log.warn("tcp cmd %02x with unknown session %04x", cmd,
                          session)
        return cmd, seq, session, self.exactly(conn, length)

    def send(self, conn, data):
        """Send, optionally in small pieces to exercise short reads."""
        n = self.o.split_tcp
        if not n:
            return conn.sendall(data)
        for i in range(0, min(len(data), 40 * n), n):
            conn.sendall(data[i:i + n])
            time.sleep(0.0005)
        conn.sendall(data[40 * n:])

    def scan_stream(self, conn):
        waiting = b""
        while not self.stop.is_set():
            cmd, seq, sid, body = self.next_packet(conn, 2)
            if cmd == 0x21:
                if waiting:
                    self.log.warn("new command while %d bytes were unread",
                                  len(waiting))
                waiting = b""
                self.send(conn, self.reply(2, cmd, seq, sid,
                                           struct.pack(">I", len(body))))
                with self.lock:
                    waiting = self.engine.message(body)
            elif cmd == 0x20:
                if body:
                    self.log.warn("read request carries a payload")
                if not waiting and self.o.empty_read == "silent":
                    self.log.warn("read request but nothing to read: silence")
                    continue
                part = waiting[:self.o.chunk]
                waiting = waiting[self.o.chunk:]
                self.send(conn, self.reply(2, cmd, seq, sid, part))
            else:
                self.log.warn("tcp: unknown command %02x", cmd)

    def print_stream(self, conn):
        total, packets, throttle = 0, 0, self.o.throttle
        out = open(self.o.print_file, "wb") if self.o.print_file else None
        try:
            while not self.stop.is_set():
                cmd, seq, sid, body = self.next_packet(conn, 1)
                if cmd != 0x21:
                    self.log.warn("print stream: unknown command %02x", cmd)
                    continue
                if len(body) > 4096:
                    self.log.warn("print packet of %d bytes (known clients "
                                  "stay at or below 4096)", len(body))
                packets += 1
                taken = len(body)
                if taken and throttle > 0:
                    throttle -= 1
                    taken = 0
                    self.log("print packet refused once (throttle)")
                elif out:
                    out.write(body)
                total += taken
                self.send(conn, self.reply(1, cmd, seq, sid,
                                           struct.pack(">I", taken)))
        finally:
            if out:
                out.close()
            self.log("print stream: %d bytes in %d packets", total, packets)
            self.log.event("print", bytes=total, packets=packets)

    # -- run

    def run(self):
        threads = []
        for port, dev in ((8611, 1), (8612, 2)):
            port += self.o.port_offset
            u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            u.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            u.bind((self.o.host, port))
            u.settimeout(0.3)
            t = socket.socket()
            t.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            t.bind((self.o.host, port))
            t.listen(1)
            t.settimeout(0.3)
            for fn, s in ((self.udp, u), (self.tcp, t)):
                th = threading.Thread(target=fn, args=(s, dev), daemon=True)
                th.start()
                threads.append(th)
        self.log("READY %s printer=%d scanner=%d", self.o.host,
                 8611 + self.o.port_offset, 8612 + self.o.port_offset)
        while not self.stop.wait(0.2):
            pass


def main():
    a = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    a.add_argument("--host", default="127.0.0.1")
    a.add_argument("--announce", help="IPv4 address put into discover replies")
    a.add_argument("--port-offset", type=int, default=0)
    a.add_argument("--pages", type=int, default=2, help="sheets in the feeder")
    a.add_argument("--sheet-length", type=float, default=11.0, help="inches")
    a.add_argument("--back-upright", action="store_true",
                   help="do not turn duplex back sides by 180 degrees")
    a.add_argument("--last-flag", type=lambda s: int(s, 0), default=0x38,
                   help="end flags of the last feeder side (0x38 or 0x28)")
    a.add_argument("--joint-end", action="store_true",
                   help="end flags arrive with the last data block")
    a.add_argument("--block", type=int, default=200007,
                   help="image bytes per block (at most)")
    a.add_argument("--idle-every", type=int, default=7,
                   help="every n-th block is empty, 0 = never")
    a.add_argument("--block-delay", type=float, default=0,
                   help="milliseconds before each block (for cancel tests)")
    a.add_argument("--chunk", type=int, default=65536,
                   help="payload bytes per BJNP read reply")
    a.add_argument("--split-tcp", type=int, default=0,
                   help="send the start of replies in pieces of this size")
    a.add_argument("--empty-read", choices=("silent", "zero"),
                   default="silent")
    a.add_argument("--warmup", type=int, default=1,
                   help="status polls answered 'calibrating' before each page")
    a.add_argument("--busy", type=int, default=0,
                   help="how often start session answers busy")
    a.add_argument("--fail-at", type=int, default=0,
                   help="image block number that fails (cancel on the panel)")
    a.add_argument("--session-timeout", type=float, default=60)
    a.add_argument("--model", default="MX920 series")
    a.add_argument("--mac", default="001e8f123456")
    a.add_argument("--ink", default="BK=70,PBK=80,Y=50,M=60,C=40")
    a.add_argument("--status-format", choices=("tags", "xml"), default="tags")
    a.add_argument("--bst", type=lambda s: int(s, 0), default=0)
    a.add_argument("--paper-out", action="store_true")
    a.add_argument("--throttle", type=int, default=0)
    a.add_argument("--print-file", help="where to store received print data")
    a.add_argument("--log", help="log file")
    a.add_argument("--report", help="JSON summary written on exit")
    a.add_argument("--quiet", action="store_true")
    opt = a.parse_args()
    log = Log(opt.log, opt.quiet)
    dev = Device(opt, log)
    for s in (signal.SIGTERM, signal.SIGINT):
        signal.signal(s, lambda *_: dev.stop.set())
    dev.run()
    if dev.engine.job:
        log.warn("exit with a scan job still open")
    if dev.sessions:
        log.warn("exit with %d BJNP sessions still open", len(dev.sessions))
    log("exit, %d warnings", len(log.warnings))
    if opt.report:
        with open(opt.report, "w") as f:
            json.dump(dict(warnings=log.warnings, events=log.events), f,
                      indent=1)
    return 0


if __name__ == "__main__":
    sys.exit(main())
