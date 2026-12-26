#!/usr/bin/env python3
"""A pretend MX920 for testing Flipside Print without paper. Python 3 only, no extra packages.

It answers IPP on --port with the abilities an MX920 owner's printer listed, takes image/urf and
image/jpeg jobs, unpacks them with its own decoder and saves every side as a PNG in --out, turned
the way a reader would see it. It also applies the rules of the real machine, so a wrong request
shows up as a "problem" in log.json. It proves what the app sends, not what a real MX920 does.
"""
import argparse, json, os, socket, struct, threading, time, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

KEY, NAME, TEXT, URI, CHARSET, LANG, MIME, INT, ENUM, BOOL, RES, RANGE, COLL = 0x44, 0x42, 0x41, 0x45, 0x47, 0x48, 0x49, 0x21, 0x23, 0x22, 0x32, 0x33, 0x34
MEDIA = {"na_letter_8.5x11in": (21590, 27940), "na_legal_8.5x14in": (21590, 35560), "iso_a4_210x297mm": (21000, 29700),
         "iso_a5_148x210mm": (14800, 21000), "jis_b5_182x257mm": (18200, 25700), "na_index-4x6_4x6in": (10160, 15240),
         "na_5x7_5x7in": (12700, 17780), "na_govt-letter_8x10in": (20320, 25400), "na_number-10_4.125x9.5in": (10477, 24130),
         "iso_dl_110x220mm": (11000, 22000)}
DUPLEX_SIZES = {"na_letter_8.5x11in", "iso_a4_210x297mm", "iso_a5_148x210mm", "jis_b5_182x257mm"}
TYPES = ["stationery", "photographic", "photographic-glossy", "photographic-high-gloss", "photographic-semi-gloss",
         "photographic-satin", "photographic-matte", "envelope"]


class Reader:
    def __init__(self, f): self.f = f
    def take(self, n):
        out = b""
        while len(out) < n:
            piece = self.f.read(n - len(out))
            if not piece: raise EOFError
            out += piece
        return out
    def u8(self): return self.take(1)[0]
    def u16(self): return struct.unpack(">H", self.take(2))[0]
    def u32(self): return struct.unpack(">I", self.take(4))[0]


class Body:
    """The request body, chunked or not, as a plain stream."""
    def __init__(self, handler):
        self.f, h = handler.rfile, handler.headers
        self.chunked = "chunked" in h.get("Transfer-Encoding", "").lower()
        self.left = 0 if self.chunked else int(h.get("Content-Length", 0))
        self.done = False
    def read(self, n):
        if self.chunked and self.left == 0 and not self.done:
            line = self.f.readline().strip()
            if not line: line = self.f.readline().strip()
            self.left = int(line or b"0", 16)
            if self.left == 0: self.done = True; self.f.readline()
        if self.left == 0: return b""
        data = self.f.read(min(n, self.left))
        self.left -= len(data)
        return data
    def drain(self):
        n = 0
        while True:
            d = self.read(65536)
            if not d: return n
            n += len(d)


def parse_value(tag, raw):
    if tag in (INT, ENUM) and len(raw) == 4: return struct.unpack(">i", raw)[0]
    if tag == BOOL: return raw != b"\0"
    if tag >= 0x40: return raw.decode("utf-8", "replace")
    return raw.hex()


def parse_ipp(r):
    version, op, rid = r.take(2), r.u16(), r.u32()
    groups, current, last, tag = [], None, None, r.u8()
    def collection():
        out, name = {}, None
        while True:
            t = r.u8(); r.take(r.u16()); raw = r.take(r.u16())
            if t == 0x37: return out
            if t == 0x4a: name = raw.decode(); continue
            out.setdefault(name, []).append(collection() if t == COLL else parse_value(t, raw))
    while tag != 3:
        if tag < 0x10: current = {}; groups.append((tag, current))
        else:
            name = r.take(r.u16()).decode(); raw = r.take(r.u16())
            value = collection() if tag == COLL else parse_value(tag, raw)
            if name: last = name; current[name] = [value]
            else: current[last].append(value)
        tag = r.u8()
    return version, op, rid, groups


def enc(tag, name, *values):
    out = b""
    for i, v in enumerate(values):
        n = name.encode() if i == 0 else b""
        if tag in (INT, ENUM): raw = struct.pack(">i", v)
        elif tag == BOOL: raw = bytes([v])
        elif tag == RES: raw = struct.pack(">iib", v, v, 3)
        elif tag == RANGE: raw = struct.pack(">ii", *v)
        elif tag == COLL: raw = b""
        else: raw = v.encode()
        out += bytes([tag]) + struct.pack(">H", len(n)) + n + struct.pack(">H", len(raw)) + raw
        if tag == COLL:
            for mt, mn, mv in v:
                out += b"\x4a\0\0" + struct.pack(">H", len(mn)) + mn.encode() + enc(mt, "", mv)
            out += b"\x37\0\0\0\0"
    return out


def unpack_row(r, width, bpp):
    row, limit = bytearray(), width * bpp
    while len(row) < limit:
        c = r.u8()
        if c == 128: row += b"\xff" * (limit - len(row))
        elif c < 128: row += r.take(bpp) * (c + 1)
        else: row += r.take(bpp * (257 - c))
    if len(row) != limit: raise ValueError("row is %d bytes, not %d" % (len(row), limit))
    return bytes(row)


def png(path, w, h, bpp, rows):
    def chunk(kind, data): return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2 if bpp == 3 else 0, 0, 0, 0)))
        f.write(chunk(b"IDAT", zlib.compress(b"".join(b"\0" + r for r in rows), 1)) + chunk(b"IEND", b""))


class Printer:
    def __init__(self, a):
        self.a, self.jobs, self.log, self.lock, self.next = a, {}, [], threading.Lock(), 1
        self.busy, self.paper_out = threading.Lock(), a.paper_out_after
        self.busy_answers, self.refuse = a.busy, a.refuse_media_col
        os.makedirs(a.out, exist_ok=True)

    def note(self, **entry):
        with self.lock:
            self.log.append(entry)
            with open(os.path.join(self.a.out, "log.json"), "w") as f: json.dump(self.log, f, indent=1)
        print(json.dumps(entry), flush=True)

    def attributes(self):
        printing = any(j["state"] == 5 for j in self.jobs.values())
        stopped = any(j["state"] == 6 for j in self.jobs.values())
        out = [enc(URI, "printer-uri-supported", "ipp://%s:%d/ipp/print" % (self.a.name, self.a.port)),
               enc(NAME, "printer-name", "Canon MX920 series"), enc(TEXT, "printer-info", "Canon MX920 series"),
               enc(TEXT, "printer-make-and-model", "Canon MX920 series (pretend)"),
               enc(ENUM, "printer-state", 5 if stopped else 4 if printing else 3),
               enc(KEY, "printer-state-reasons", "media-empty-error" if stopped else "none"),
               enc(BOOL, "printer-is-accepting-jobs", True), enc(BOOL, "color-supported", True),
               enc(MIME, "document-format-supported", "application/octet-stream", "image/urf", "image/jpeg"),
               enc(KEY, "urf-supported", "V1.2", "CP1", "PQ4-5", "RS600", "SRGB24", "W8", "OB9", "OFU0", "DM3", "IS11-13", "MT1-3-8-9-10-11-12"),
               enc(KEY, "media-supported", *MEDIA), enc(KEY, "media-type-supported", *TYPES),
               enc(ENUM, "print-quality-supported", 4, 5), enc(RANGE, "copies-supported", (1, 1)),
               enc(ENUM, "operations-supported", 2, 4, 8, 9, 10, 11)]
        if not self.a.no_duplex: out.append(enc(KEY, "sides-supported", "one-sided", "two-sided-short-edge", "two-sided-long-edge"))
        if not self.a.no_media_col: out.append(enc(KEY, "media-col-supported", "media-size", "media-type", "media-source", "media-left-margin", "media-right-margin", "media-top-margin", "media-bottom-margin"))
        if not self.a.no_media_col: out.append(enc(KEY, "media-source-supported", "auto", "top", "bottom"))
        if not self.a.no_ink:
            out += [enc(NAME, "marker-names", "PGBK", "BK", "C", "M", "Y"), enc(INT, "marker-levels", 70, 50, 30, 10, 90),
                    enc(NAME, "marker-colors", "#000000", "#000000", "#00FFFF", "#FF00FF", "#FFFF00")]
        return b"".join(out)

    def take_job(self, op, job, data):
        fmt = op.get("document-format", ["?"])[0]
        with self.lock: jid = self.next; self.next += 1
        entry = {"job": jid, "name": op.get("job-name", ["?"])[0], "format": fmt, "attributes": job, "pages": [], "problems": []}
        state = self.jobs[jid] = {"state": 5, "sheets": 0, "cancel": False}
        bad = entry["problems"].append
        col = job.get("media-col", [{}])[0]
        size = col.get("media-size", [None])[0]
        media = job.get("media", [None])[0]
        dims = (size["x-dimension"][0], size["y-dimension"][0]) if size else MEDIA.get(media)
        media = media or next((k for k, v in MEDIA.items() if v == dims), None)
        kind, source = col.get("media-type", ["stationery"])[0], col.get("media-source", ["auto"])[0]
        sides = job.get("sides", ["one-sided"])[0]
        if dims is None: bad("no known paper size")
        if sides != "one-sided" and (media not in DUPLEX_SIZES or kind != "stationery"): bad("two-sided on paper that can't be turned: %s %s" % (media, kind))
        upper = media in ("na_index-4x6_4x6in", "na_5x7_5x7in")
        if source in ("top", "bottom") and (source == "top") != upper: bad("wrong cassette %s for %s" % (source, media))
        started = time.time()
        if fmt == "image/urf": self.take_urf(Reader(data), entry, state, dims, sides, upper, bad)
        elif fmt == "image/jpeg":
            raw = b""
            while True:
                d = data.read(65536)
                if not d: break
                raw += d
            open(os.path.join(self.a.out, "job%02d.jpg" % jid), "wb").write(raw)
            entry["pages"].append({"bytes": len(raw)})
        extra = data.drain()
        if extra: bad("%d bytes after the last page" % extra)
        entry["seconds"] = round(time.time() - started, 1)
        threading.Thread(target=self.finish, args=(state, max(1, (len(entry["pages"]) + (sides != "one-sided")) // (2 if sides != "one-sided" else 1))), daemon=True).start()
        self.note(**entry)
        return jid

    def finish(self, state, sheets):
        with self.busy:
            for _ in range(sheets):
                if self.paper_out == 0:
                    state["state"] = 6; time.sleep(self.a.paper_out_seconds); state["state"] = 5; self.paper_out = -1
                if self.paper_out > 0: self.paper_out -= 1
                for _ in range(10):
                    if state["cancel"]: state["state"] = 7; return
                    time.sleep(self.a.sheet_seconds / 10)
                state["sheets"] += 1
            state["state"] = 9

    def take_urf(self, r, entry, state, dims, sides, upper, bad):
        if r.take(8) != b"UNIRAST\0": return bad("not URF")
        count, a = r.u32(), self.a
        entry["page_count"] = count
        for n in range(count):
            head = r.take(32)
            bits, space, duplex, quality, mtype, slot = head[:6]
            w, h, dpi = struct.unpack(">III", head[12:24])
            bpp = bits // 8
            page = {"width": w, "height": h, "dpi": dpi, "bits": bits, "duplex": duplex, "quality": quality, "type": mtype, "slot": slot}
            if (bits, space) not in ((24, 1), (8, 0)): bad("page %d: colour %s" % (n + 1, (bits, space)))
            if dpi != 600: bad("page %d: %d dpi" % (n + 1, dpi))
            if duplex != {"one-sided": 1, "two-sided-short-edge": 2, "two-sided-long-edge": 3}.get(sides): bad("page %d: two-sided mark %d but job says %s" % (n + 1, duplex, sides))
            if dims and (abs(w - dims[0] * 600 / 2540) > 1 or abs(h - dims[1] * 600 / 2540) > 1): bad("page %d: %dx%d isn't the paper size" % (n + 1, w, h))
            if slot and (slot == 11) != upper: bad("page %d: slot %d is the wrong cassette" % (n + 1, slot))
            step, rows, y, ink = max(1, dpi // a.preview_dpi), [], 0, 0
            blank = b"\xff" * (w * bpp)
            while y < h:
                repeat = r.u8() + 1
                row = unpack_row(r, w, bpp)
                if row != blank: ink += repeat
                first = (y + step - 1) // step * step
                if first < y + repeat:
                    small = b"".join(row[x * bpp:x * bpp + bpp] for x in range(0, w, step))
                    rows += [small] * len(range(first, min(y + repeat, h), step))
                y += repeat
            if y != h: bad("page %d: rows run past the end" % (n + 1))
            back = sides != "one-sided" and n % 2 == 1
            sw = len(rows[0]) // bpp
            # DM3: the machine turns the back of a long-edge sheet, so undo that to see what a reader sees.
            if back and duplex == 3 and not a.raw:
                rows = [b"".join(row[x * bpp:x * bpp + bpp] for x in range(sw - 1, -1, -1)) for row in reversed(rows)]
            page["file"] = "job%02d-sheet%d-%s.png" % (entry["job"], n // (1 if sides == "one-sided" else 2) + 1, "back" if back else "front")
            page["inked_rows"] = ink
            png(os.path.join(a.out, page["file"]), sw, len(rows), bpp, rows)
            entry["pages"].append(page)
        if sides != "one-sided" and count % 2: bad("odd number of pages in a two-sided job")


def handler(printer):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        def log_message(self, *a): pass
        def do_GET(self):
            self.answer(200, "text/html", b"<html><head><title>Pretend MX920</title></head><body><h1>Pretend MX920</h1>" + b"<p>A page of text that is long enough to need more than one side of paper when it is printed.</p>" * 60 + b"</body></html>")
        def answer(self, code, kind, body):
            self.send_response(code); self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(body)))
            self.send_header("Connection", "close"); self.end_headers(); self.wfile.write(body); self.close_connection = True
        def do_POST(self):
            body = Body(self)
            try: self.handle_ipp(body)
            except (EOFError, ConnectionError) as e: printer.note(broken=repr(e)); self.close_connection = True
        def handle_ipp(self, body):
            _, op, rid, groups = parse_ipp(Reader(body))
            oper, job = groups[0][1], next((g for t, g in groups if t == 2), {})
            status, extra = 0, b""
            def job_group(jid):
                j = printer.jobs[jid]
                return b"\x02" + enc(INT, "job-id", jid) + enc(URI, "job-uri", "ipp://x/jobs/%d" % jid) + enc(ENUM, "job-state", j["state"]) + \
                    enc(KEY, "job-state-reasons", "none") + enc(INT, "job-media-sheets-completed", j["sheets"])
            if self.path != "/ipp/print": status = 0x0406
            elif op == 0x000b: extra = b"\x04" + printer.attributes()
            elif op == 0x0002:
                if printer.busy_answers > 0: printer.busy_answers -= 1; status = 0x0507
                elif printer.refuse and "media-col" in job: status = 0x040b
                elif oper.get("document-format", [""])[0] not in ("image/urf", "image/jpeg"): status = 0x040a
                else: extra = job_group(printer.take_job(oper, job, body))
            elif op in (0x0008, 0x0009):
                jid = oper.get("job-id", [0])[0]
                if jid not in printer.jobs: status = 0x0406
                elif op == 9: extra = job_group(jid)
                else: printer.jobs[jid]["cancel"] = True; printer.note(cancelled=jid)
            elif op != 0x0004: status = 0x0501
            if status: body.drain(); printer.note(refused="%04x" % status, operation=op)
            self.answer(200, "application/ipp", b"\x01\x01" + struct.pack(">HI", status, rid) + b"\x01" + enc(CHARSET, "attributes-charset", "utf-8") + enc(LANG, "attributes-natural-language", "en-us") + extra + b"\x03")
    return Handler


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--port", type=int, default=6310); p.add_argument("--out", default="printed"); p.add_argument("--name", default="127.0.0.1")
    p.add_argument("--preview-dpi", type=int, default=100); p.add_argument("--sheet-seconds", type=float, default=0.5)
    p.add_argument("--raw", action="store_true", help="save backs exactly as sent")
    p.add_argument("--busy", type=int, default=0, help="answer busy this many times first")
    p.add_argument("--paper-out-after", type=int, default=-1); p.add_argument("--paper-out-seconds", type=float, default=5)
    for flag in ("no-duplex", "no-media-col", "no-ink", "refuse-media-col"): p.add_argument("--" + flag, action="store_true")
    args = p.parse_args()
    server = ThreadingHTTPServer(("0.0.0.0", args.port), handler(Printer(args)))
    print("READY on port %d" % args.port, flush=True)
    server.serve_forever()
