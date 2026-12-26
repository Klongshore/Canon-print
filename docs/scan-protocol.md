# Canon MX920 network scanning (BJNP + pixma commands), printer status and ink

Functional description for an independent implementation. Written from reading sane-backends (1.2.1 and git
1f7a438, 2026-12-24), cups-bjnp 2.0.3 and libinklevel 0.9.5; no code or comments copied. Protocol constants, byte
offsets and XML strings are wire facts. **Do not open those GPL sources when implementing; use this file.**

Evidence tags
- **[P]** proven: the real `scanimage` 1.2.1 / `cups-bjnp` / `ink` did exactly this against our fake.
- **[S]** what the existing clients do according to their source.
- **[R]** reported by an owner of a real MX922 (sane-devel, 2013-10-23).
- **[?]** unknown or inferred. *Nothing here was tried on a real MX920.* [P] proves what the client sends and accepts,
  not what the printer does.

All integers are **big-endian**, except gamma table entries (little-endian). "u16/u32" = unsigned.

---------------------------------------------------------------------------------------------------
## 1. BJNP transport

| Port | Use |
|---|---|
| 8611 UDP+TCP | printer: identity, status/ink, print stream (device type 1) |
| 8612 UDP+TCP | scanner (device type 2) |
| 8613, 8614 | further BJNP services, not used by these clients |
| 8610 | "MFNP", the laser-printer variant (magic `MFNP`). Not for the MX920 |

UDP carries discovery, identity, status, job details, close, button poll. TCP carries only the data stream.

### 1.1 Header, 16 bytes, in front of every packet both ways [P]

| Off | Size | Meaning |
|---|---|---|
| 0 | 4 | ASCII `BJNP` |
| 4 | 1 | device type: 1 printer, 2 scanner; **replies have bit 0x80 set** (0x81, 0x82) |
| 5 | 1 | command code; the reply repeats it |
| 6 | 2 | 0 in all requests; meaning in replies unknown. Both clients ignore it. Log a non-zero value, may be an error code [?] |
| 8 | 2 | sequence number; the reply repeats it |
| 10 | 2 | session id (0 until job details are answered) |
| 12 | 4 | payload length, header not counted |

Command codes

| Code | Over | Name | Request payload | Reply payload |
|---|---|---|---|---|
| 0x01 | UDP | discover | none | 16+ bytes, 1.2 |
| 0x02 | UDP | scan button pressed; the device sends it itself to 224.0.0.1; ignore | | |
| 0x10 | UDP | job details = open session | 392 bytes, 1.4 | none needed; **session id is in the reply header** |
| 0x11 | UDP | close session | none (session id in header) | header only |
| 0x20 | UDP 8611 | get printer status | none | 3.2 |
| 0x20 | **TCP** | read request ("give me data") | none | data chunk |
| 0x21 | **TCP** | write data | the data | u32 = bytes accepted |
| 0x30 | UDP | get identity | none | 1.3 |
| 0x32 | UDP | button poll | 1.7 | 36 bytes |

Same number 0x20, two meanings: status over UDP, read over TCP.

**Sequence numbers.** One counter per opened device, shared by UDP and TCP; SANE's first packet has 0, each packet adds
1, wraps at 16 bits. A TCP reply whose command code or sequence number differs from the last request is a fatal error
in SANE. For UDP, drop replies with the wrong sequence number and keep waiting (they are late answers to a retry).
A retry sends the identical packet, same number.

**UDP exchange.** Connected UDP socket per request; wait 10 s in SANE (3 s in cups-bjnp, 1 s in libinklevel);
3 tries. For an app 2 s x 3 is enough for discover/identity.

### 1.2 Discover (0x01) [P]

Example request: `42 4a 4e 50 02 01 00 00 00 00 00 00 00 00 00 00`

Broadcast: per network interface, socket with SO_BROADCAST bound to that interface's address **and local port 8612**
(8611 for printers), send to the interface's broadcast address port 8612; two rounds 10 ms apart; collect replies until
500 ms pass with none. IPv6: multicast ff02::1. Ignore packets without bit 0x80 (your own broadcast comes back).
Whether the MX920 answers to a source port other than 8612 is not known [?]; a normal UDP reply would. On Android hold a
Wi-Fi MulticastLock, and always offer unicast to a typed IP: the same packet sent straight to the address works [P].

Reply payload

| Off | Size | Meaning |
|---|---|---|
| 0 | 4 | seen as 00 01 08 00 |
| 4 | 1 | MAC length = 6 |
| 5 | 1 | address length = 4 for IPv4 |
| 6 | 6 | MAC address (use it as the stable device id) |
| 12 | 4 | IPv4 address (IPv6: 16-byte addresses follow) |

Use the packet's source address as the device address.

### 1.3 Identity (0x30) [P]

Reply payload: u16 length **that counts its own 2 bytes**, then length-2 bytes of ASCII IEEE-1284 id:
`KEY:value;KEY:value;...`. The model is the value of `MDL`. SANE accepts the device when that text contains, ignoring
case, a model from its table followed by a space, a hyphen or the end; so `MDL:MX920 series` matches entry `MX920`.
**The USB product id is never on the network**; SANE takes it from its table by model name. The id string of a real MX920
was not found; ours in the fake is invented except for the general shape.

### 1.4 Session: job details (0x10), 392-byte payload [P]

| Payload off | Size | Meaning |
|---|---|---|
| 0 | 8 | zero |
| 8 | 64 | host name |
| 72 | 64 | user name |
| 136 | 256 | job title (SANE: `Process ID = 1234`) |

Text is UTF-16BE, zero-filled. Keep one terminating zero: at most 31, 31 and 127 characters.
**Read the session id from bytes 10-11 of the reply header** and put it into every following TCP packet and the close.
The device may show host/user on its panel.

### 1.5 Order of a session

1. UDP job details -> session id.
2. TCP connect to the same port (TCP_NODELAY). SANE retries a refused connect every 100 ms for 2 s.
3. TCP traffic, 1.6.
4. UDP close (0x11, with the session id), **then** close the TCP socket. (cups-bjnp for printing: TCP first, then UDP close.)

"Close previous session": the clients have no command that kills somebody else's session. If a client died, all one can
do is start again; the device drops the old one by itself after an unknown time [?].
Real-device sign of a session that was not ended properly: TCP connect gets "Connection refused" [R].
Persist nothing, but always run the end sequence in a `finally` block, also on cancel and on errors.

### 1.6 TCP data flow [P]

*Write*: header(0x21, length n) + n bytes. The device answers header(0x21, same seq, length 4) + u32 accepted count.
For the scanner the count must equal n. Send **one whole command per 0x21 packet** (largest: 2072 bytes). TCP may split any
header or payload: always read exactly 16 bytes, then exactly `length` bytes.

*Read*: header(0x20, length 0). The device answers header(0x20, same seq, length m) + m bytes, the next piece of the reply
to the last command. Repeat until the reply is complete.

**The trap:** according to SANE, the device **does not answer at all** to a read request when nothing is left. So you must
know when a reply is complete:

- SANE guesses: it remembers the largest m seen (start value 512) and calls a piece final when it is smaller. That hangs
  when a reply is an exact multiple of the piece size, and [P] with our fake it did (10 s timeout, scan failed).
- **Do this instead:** know the length. Binary replies: read until you have 8 bytes; status not 0606 -> complete (8 bytes);
  otherwise the reply is 8 + expected data, and for an image block 16 + the length at offset 12 (section 2.8). XML replies: read until the
  text ends with `</cmd>`; normally the first piece has everything.
- Never send a new command while part of a reply is unread.

Piece size m of a real MX920: not known; the clients cope with anything up to 65536 [?].
Timeout per TCP reply 10 s in SANE, and it asks again up to 15 times. While the carriage returns home after an abort, the device
may answer late (about 5 s), so use 15-20 s for start session.

### 1.7 Button poll (0x32), optional

SANE runs it before each page and between status polls, only to empty the queue; results do not influence the scan. An
app-started scan can probably leave it out [?]; if a real device then misbehaves, this is the first difference to try.
Session id in the header is **0** for polls. Payload starts with u16 type:
type 0: 80 bytes, all zero. Type 1: 80 bytes, `user  host` (two spaces) in UTF-16BE, 64 bytes, at offset 8.
Type 2: 116 bytes: u32 dialog at 4, user/host at 8 (64), u32 0x14 at 72, u32 0x10 at 96, ASCII `YYYYMMDDHHMMSS` at 100 (16).
Type 5 (acknowledge an event): 100 bytes: dialog at 4, user/host at 8, u32 0x14 at 72, u32 key at 76.
Order: 0, 1, then 2 once per second; after an event 5.
Reply payload, 36 bytes: 4 result bytes, u32 dialog (send it back), u32, u32 key, 20 event bytes. result[3] == 1: start over
with type 0. result[2] & 0x80: event bytes valid; for the MX920 (index in the event bytes): [7] bit 0 colour button, bit 1 black button;
[10] size 1=A4 2=Letter 8=10x15 9=13x18 0x0b=auto; [11] format 1=JPEG 2=TIFF 3=PDF 4=compact PDF; [12] dpi 1=75 2=150 3=300 4=600.

---------------------------------------------------------------------------------------------------
## 2. Scan commands

### 2.1 What SANE's table says for the MX920

Subdriver `pixma_mp150`; entry name "Canon PIXMA MX920 Series", model "MX920", **USB id 04a9:176b**;
min dpi 0 (= no emulated low resolutions), **max 2400 dpi** flatbed, **max 600 dpi** feeder (ADF);
width **638**, height **1050** in 1/75 inch (8.507 x 14.0 in); capabilities: CIS sensor, ADF + **ADF duplex**; plus those common to the
subdriver: colour, native grey, software line-art, gamma table, button events. Not listed: 48-bit, transparency, JPEG.

- Resolutions: 75, 150, 300, 600, 1200, 2400 (75 x 2^n), x = y.
- Flatbed height is cut to **877**/75 in (11.69 in, A4). SANE cuts only the height, not y + height; do cut y + h yourself.
- Feeder 1050/75 = 14 in. [R]: 15.4 in worked in simplex; **duplex only up to 12 in, 13 in and more gave a device error**.
- Width sent may be 640/75 in (aligned), that is what the device really delivers up to 600 dpi [R].

**Generation.** The task said generation 4; the code puts every product id from 0x1751 up into **generation 5**, so the MX920
(0x176b) is generation 5. The commands are the generation 3/4 ones including the XML envelope. The only difference: **no pixel
re-ordering above 600 dpi**. [R] confirms it: with re-ordering, 1200/2400 dpi had vertical stripes, without it none.

### 2.2 Command frame [P]

Request = 16-byte header + optional payload:

| Off | Size | Meaning |
|---|---|---|
| 0 | 2 | opcode |
| 2 | 10 | zero |
| 12 | 4 | payload length, or when there is no payload the length of the data wanted back (0 if none). **Both include the checksum byte** |
| 16 | n | payload; its **last byte is a checksum** chosen so that the sum of all payload bytes is 0 mod 256 |

Reply = 8-byte header + optional data:

| Off | Size | Meaning |
|---|---|---|
| 0 | 2 | **0606** ok; **1414** busy; **1515** failed or cancelled (e.g. Stop on the panel) |
| 2 | 1 | 0 |
| 3 | 1 | 0, 0x21 when busy |
| 4 | 4 | 0 |
| 8 | n | data, last byte is the same kind of checksum. On failure only the 8 header bytes come |

Exception: image blocks have no checksum. Any other status value = protocol error.

### 2.3 Opcodes used for the MX920

| Opcode | Payload | Reply data | Purpose |
|---|---|---|---|
| (XML) | text | text | StartJob, ModeShift, EndJob |
| DB20 | - | - | start scan session |
| EE20 | 2056 | - | gamma table |
| D820 | 56 | - | scan parameters |
| D920 | - | - | start scanning the page |
| DA20 | - | 8 | ready? |
| F320 | - | 16 | feeder status |
| D420 | - (length = max block) | image block | read image |
| EF20 | - | - | abort / end scan session |
| FF20 | - | 16 | error info, meaning unknown; SANE reads and ignores it after 1515 |

Older generations use DD20, DE20 (source, parameters) and EB80 (time); not for the MX920.

### 2.4 XML envelope [P]

Plain UTF-8 text, no trailing newline or zero, sent as one BJNP write; one line each, exactly:

StartJob, 288 bytes
```
<?xml version="1.0" encoding="utf-8" ?><cmd xmlns:ivec="http://www.canon.com/ns/cmd/2008/07/common/"><ivec:contents><ivec:operation>StartJob</ivec:operation><ivec:param_set servicetype="scan"><ivec:jobID>00000001</ivec:jobID><ivec:bidi>1</ivec:bidi></ivec:param_set></ivec:contents></cmd>
```
ModeShift, 390 bytes
```
<?xml version="1.0" encoding="utf-8" ?><cmd xmlns:ivec="http://www.canon.com/ns/cmd/2008/07/common/" xmlns:vcn="http://www.canon.com/ns/cmd/2008/07/canon/"><ivec:contents><ivec:operation>VendorCmd</ivec:operation><ivec:param_set servicetype="scan"><ivec:jobID>00000001</ivec:jobID><vcn:ijoperation>ModeShift</vcn:ijoperation><vcn:ijmode>1</vcn:ijmode></ivec:param_set></ivec:contents></cmd>
```
EndJob, 262 bytes
```
<?xml version="1.0" encoding="utf-8" ?><cmd xmlns:ivec="http://www.canon.com/ns/cmd/2008/07/common/"><ivec:contents><ivec:operation>EndJob</ivec:operation><ivec:param_set servicetype="scan"><ivec:jobID>00000001</ivec:jobID></ivec:param_set></ivec:contents></cmd>
```
There is no XML status request; status is DA20 / F320.

Reply: XML with root `cmd` / `contents` / `param_set` holding `response` (`OK` = success) and maybe `response_detail`.
Compare local names, ignore prefixes. The exact text and operation name of a real reply are not known [?]; the fake's was accepted [P].
Known `response_detail` values: `DeviceBusy` (not ready, cartridges missing), `PCScanning` (an earlier scan was not ended),
`ScannerCarriageLockError`, `DeviceCheckError` (hardware fault).
On `PCScanning` try EF20 + EndJob, then StartJob once more [? our idea, not in SANE].

### 2.5 Gamma table, EE20 [P]

Payload 2056 bytes: [0] = 0x10, [1] = 0, [2..3] = 08 04, [4..2051] = 1024 entries **u16 little-endian**, [2052..2054] = 0,
[2055] checksum. Same table for colour and grey. entry[i] = floor(65535 * (i/1023)^(1/g) + 0.5). SANE's default g is 2.2 (stored in
16.16 fixed point, so byte-exact comparison needs g = 144179/65536). First payload bytes: `10 00 08 04 00 00 f8 0a 07 0f 12 12`.
**Send it three times** per scan session. g = 1 gives linear data, which looks dark on a screen.

### 2.6 Scan parameters, D820, 56-byte payload [P]

| Off | Size | Value |
|---|---|---|
| 00 | 1 | source: **01 flatbed, 02 feeder** |
| 01 | 1 | 01 |
| 02 | 1 | 01; **03 for duplex** |
| 03 | 1 | 00; **03 for duplex** |
| 04 | 1 | 00 |
| 05 | 1 | calibrate first: 01 yes, 00 no. SANE: 01 for flatbed (first scan after opening) and the first feeder side, **00 for every further feeder side** |
| 06 | 2 | 00 |
| 08 | 2 | x resolution OR 0x8000 (300 dpi = 81 2C) |
| 0A | 2 | y resolution OR 0x8000 |
| 0C | 4 | x start in pixels at scan dpi, **multiple of 32** |
| 10 | 4 | y start in lines |
| 14 | 4 | width in pixels, **multiple of 32** |
| 18 | 4 | height in lines (at least 16) |
| 1C | 1 | 08 colour, 04 grey |
| 1D | 1 | bits per pixel: 18 (24) colour, 08 grey |
| 1E | 1 | 00 |
| 1F | 1 | 01 |
| 20 | 1 | FF |
| 21 | 1 | 81 (raw data. 83 = JPEG on models with a JPEG feeder, not used for the MX920) |
| 22 | 1 | 00 |
| 23 | 1 | 02 |
| 24 | 1 | 01 |
| 25 | 11 | 00 |
| 30 | 1 | 01 |
| 31 | 6 | 00 |
| 37 | 1 | checksum |

Alignment, for a wanted window x, w (pixels at scan dpi): skip = x mod 32; send x - skip; send width W = (w + skip) rounded up to a multiple of 32.
Each returned line has W pixels; keep pixels skip .. skip+w-1. W may stick out over the 638-unit width, that is accepted: 2552 -> 2560 at 300 dpi.

48-bit colour / 16-bit grey: other models use 1D = 30 (48 bpp) with 1C = 08, and 16-bit grey is computed from that. SANE does not offer it for the MX920; do not.
Black and white: scan grey, threshold in software.

### 2.7 Calibration / ready, DA20 [P]

Request length field 8; reply 16 bytes in all. Ready when data byte 0 has bit 0 or bit 1 set. Else wait 1 s and ask again, up to 120 times.
After ready SANE waits one more second before the first read; its source says the wait is not needed.

### 2.8 Reading the image, D420 [P]

Request length field = largest image data size wanted + 8. SANE: `00 08 00 08` (524288 + 8). Reply:

| Off | Size | Meaning |
|---|---|---|
| 0 | 8 | normal reply header (0606 ...) |
| 8 | 1 | flags: **08 end of page scan, 10 no more paper, 20 no more image data** |
| 9 | 3 | 0 |
| 12 | 4 | image bytes that follow, may be 0 |
| 16 | n | image bytes, no checksum |

Loop
1. If flag 20 was set in the previous block, use length `00 00 00 28` (32 + 8), else `00 08 00 08`.
2. Append the bytes to a line buffer. **Blocks do not end on line borders.**
3. Length 0 without end flags is normal ("nothing yet"): wait 10 ms, ask again.
4. The page is finished when flags 08 **and** 20 are both set. The final block may still carry data.
5. Status 1515 = cancelled at the device: FF20 (optional), then the end sequence.

Data: 24-bit = R,G,B per pixel, 8-bit = one byte, top line first, left to right, W pixels per line, no padding.
**No line shift, no plane order change, no stripe repair at any resolution 75..2400** for this model.
[R] saw thin colour fringes above and below black text (magenta above, cyan below), strongest at 75/150, barely visible at 600; SANE does not correct them.
Fewer lines than asked for (short sheet): SANE fills up with white; an app should crop the page instead. Drop an incomplete last line.

### 2.9 Flatbed scan, whole order

BJNP session + TCP; StartJob; ModeShift; DB20; EE20 x3; D820; D920; DA20 until ready; D420 loop; **EF20; EndJob**; BJNP close; TCP close.

DB20 busy (1414): wait 1 s, repeat, up to 10 times. If still busy or no answer: EF20, wait 0.5 s, DB20 once more.
D820 or D920 failing: EF20, EndJob, report.

### 2.10 Feeder, simplex and duplex

Paper check F320, length field 16, reply 24 bytes. In the data: byte 1 = 0 -> paper in the feeder. Duplex: byte 1 = 0 **or** byte 2 = 0.
(Byte 7 lamp, byte 9 calibration, not needed.) SANE does the check **before DB20**, repeats it about once per second, 10 tries, then EF20 + EndJob and "no paper".

First side: StartJob, ModeShift, F320, DB20, EE20 x3, D820 (calibrate 1), D920, DA20.., D420...
Each next side, inside the same job and session: wait 1 s, F320, D820 (same but calibrate 0), D920, DA20.., D420...
**no** StartJob, DB20 or gamma again.

- In duplex each side is a page of its own: front 1, back 1, front 2, back 2. Same command sequence for backs.
- Page ended with flags 28: more may come. **38** (bit 10 set): that was the last; end the job.
- **After the last page always send EF20, EndJob, BJNP close**, also when the last flags were 28 and F320 says empty.
  [R]: an MX922 stopped responding after the last feeder page with 2013 SANE, new TCP connects were refused; SANE's change log calls the ADF "still buggy".
  SANE developers blamed the missing EndJob for similar hangs on other models (2017). This is the most likely thing to go wrong on the real device.
- Which flags a real MX920 sends on the last side is not known [?]. Support both; both were run [P] with SANE.
- Before a **back** side do not trust F320: SANE marks its own check there as doubtful. After a front with 28, go straight on to D820;
  if D920/DA20 fails, end the job.
- SANE closes and reopens BJNP session and TCP connection **between sides** while the pixma job stays open [P with the fake, and [R] multi-page over BJNP worked that way].
  Keeping one connection for the whole stack is simpler and is what USB does, but is untested on a real device [?]. Make it a switch.
- **Back sides arrive upside down** [R: second side came out upside down]. Neither the protocol nor SANE turns them. Turn even sides by 180 degrees
  (long-edge binding); keep unrotated for short-edge binding. Rotate after cropping to the real page length, else the white tail moves to the top.
- Sheet width position: SANE uses the same x = 0 as the flatbed.

### 2.11 Cancel

Only between blocks: finish reading the current reply, then EF20, EndJob, BJNP close, TCP close [P with Ctrl-C in scanimage; the next scan started normally].
If the socket broke in the middle of a reply, open a new session + connection and send EF20 and EndJob there [?].

### 2.12 Worked examples (checked byte for byte with scanimage's own packets [P])

`/tmp/spec-tools/worked_example.py flat|duplex` prints them.

**A. Flatbed, Letter, 300 dpi, colour**: x 0, y 0, w 2550 -> W 2560 (0A00), h 3300 (0CE4); line 7680 bytes, page 25 344 000 bytes; keep the first 2550 pixels of each line.

First TCP packets, session 0101 (seq as in the log):
```
> 42 4a 4e 50 02 21 00 00 00 03 01 01 00 00 01 20  + 288 bytes StartJob
< 42 4a 4e 50 82 21 00 00 00 03 01 01 00 00 00 04  00 00 01 20
> 42 4a 4e 50 02 20 00 00 00 04 01 01 00 00 00 00
< 42 4a 4e 50 82 20 00 00 00 04 01 01 00 00 01 3d  + 317 bytes XML reply (fake's)
```
Commands (each inside its own 21 packet; reply fetched with 20):
```
StartJob, ModeShift
db20 0000 00000000 00000000 00000000                         < 06 06 00 00 00 00 00 00
ee20 ... 00000808 + 2056 bytes, three times                  < 06 06 ...
d8 20 00 00 00 00 00 00 00 00 00 00 00 00 00 38
   01 01 01 00 00 01 00 00 81 2c 81 2c 00 00 00 00 00 00 00 00 00 00 0a 00 00 00 0c e4
   08 18 00 01 ff 81 00 02 01 00 00 00 00 00 00 00 00 00 00 00 01 00 00 00 00 00 00 03   < 06 06 ...
d9 20 00 .. 00                                               < 06 06 ...
da 20 00 .. 00 08                                            < 06 06 00 00 00 00 00 00 01 00 00 00 00 00 00 ff   (ready)
d4 20 00 00 00 00 00 00 00 00 00 00 00 08 00 08              < 06 06 00.. | 00 00 00 00 | 00 03 0d 47 | 200007 image bytes
...                                                          < .. | 20 00 00 00 | n | last bytes
d4 20 00 00 00 00 00 00 00 00 00 00 00 00 00 28              < .. | 28 00 00 00 | 00 00 00 00
ef 20 00 .. 00                                               < 06 06 ...
EndJob
```
**B. Feeder duplex, 300 dpi, grey, one Letter sheet**: line 2560 bytes, side 8 448 000 bytes.
```
StartJob, ModeShift, f320 (length 10h), db20, ee20 x3
d820 front:
   02 01 03 03 00 01 00 00 81 2c 81 2c 00 00 00 00 00 00 00 00 00 00 0a 00 00 00 0c e4
   04 08 00 01 ff 81 00 02 01 00 00 00 00 00 00 00 00 00 00 00 01 00 00 00 00 00 00 11
d920, da20.., d420.. until flags 28
f320, d820 back: the same with byte 05 = 00 and checksum 12
d920, da20.., d420.. until flags 38 (or 28)
ef20, EndJob
```

---------------------------------------------------------------------------------------------------
## 3. Printer side, port 8611 (device type 1)

### 3.1 Discover and identity
As 1.2 / 1.3 with device type 1 and port 8611 [P: cups-bjnp found the fake by broadcast].

### 3.2 Status (UDP 0x20, no payload) [P with cups-bjnp and ink]

No session needed (session 0). Reply payload, two shapes:
- older: u16 length (counts itself) + ASCII `TAG:value;TAG:value;...`
- newer: starts directly with `<?xml`; no length prefix.
Which one the MX920 sends is unknown [?]. Check for `<?xml` first, else skip 2 bytes. The text can be several KB; use a 64 KB receive buffer.

| Tag | Meaning |
|---|---|
| `CIR` | exact ink levels in percent: `CIR:BK=70,PBK=80,Y=50,M=60,C=40` |
| `CTK` | state per cartridge, groups separated by `,/,`, each `colour,state`: `CTK:BK,SET,/,Y,LOW`. `SET` fine, `LOW` low, `IO` empty |
| `BST` | two hex digits, bit mask: 80 printing, 20 busy, 08 error |
| `DJS` | job/paper: `ID` = out of paper, `CC` = being cancelled, `NO` = nothing. cups-bjnp believes `ID` during a job only after five reports (it polls every 3 s) |
| `CHD` | cartridge/head types, only used to guess the colours on old printers without `CIR` |
| `DWS` | warnings, comma list of 4-digit codes, `NO` or `1900` = none |
| `DOC` | operator call (something the user must do), 4-digit codes, `NO`, `1000`, `1300` = none |
| `SFA, CIL, HRI, DBS, DSC, HCF` | exist, not interpreted by these clients (`DBS` is presumably busy detail [?]) |

Colours: `BK`,`K` black; `PBK` photo black; `C`,`M`,`Y`; `LC`,`LM` light/photo cyan, magenta; `GY` grey; `CL` tri-colour.
The MX920 series takes five tanks (pigment black, photo black, C, M, Y); which of `BK`/`PBK`/`PGBK` it uses for the pigment black is not known [?]. Show unknown names as they are.

`DWS` low-ink codes, "low / 40 % left / 70 % left": black 1501,1541,1561 / 1508 / 1507; photo black 1502; yellow 1511/1581/1571; magenta 1512/1582/1572;
cyan 1513/1583/1573; light magenta 1534/1584/1574; light cyan 1535/1585/1575; tri-colour 1510,1542,1562.
`DOC` empty codes: black 1601, yellow 1611, magenta 1612 or 1660, cyan 1613 or 1681, light magenta 1634, light cyan 1635.
They match Canon's support codes, so an unknown 4-digit code can be shown as "support code NNNN".

XML shape: elements `ink` in namespace `http://www.canon.com/ns/cmd/2008/07/common/`, children `color` (`Black`, `Color`, ...) and `level` (percent).
Known only from USB on a two-cartridge model; neither client reads ink from XML over BJNP [P: `ink` failed on it].

If a tag is missing, show "not reported", never 0 %.

### 3.3 Printing over BJNP [P with cups-bjnp, 14 049 bytes arrived unchanged]

1. Job details to UDP 8611 with device type 1 -> session id. 2. Status; not busy/printing/out of ink or paper, else close and retry later (cups: 30 s).
3. TCP connect 8611. 4. Data in 0x21 packets of at most 4096 bytes, one at a time; wait for the ack.
   Ack = same number: next packet. Ack = **0**: printer cannot take it, wait 40 ms, send the same data again. Any other count is an error in cups-bjnp.
5. When there is no data for 3 s send an **empty** 0x21 packet as keep-alive (ack 0). 6. Close TCP, then UDP close.
Then leave about 15 s before the next job; cups-bjnp does so because the next job could hang on an MX7600.
Start a new packet where the bytes `1b 5b 4b 02 00 00` (a printer command header) begin; do not let them sit in the middle of one.
TCP read requests are not used for printing.

The bytes themselves are the same as over USB: Canon BJL commands + raster made by a driver (e.g. Gutenprint). BJNP does not convert images, PDF or URF.
For the app's printing IPP/URF is the better way; BJNP 8611 is useful for ink and status.

---------------------------------------------------------------------------------------------------
## 4. What SANE says about the MX920

- `pixma.desc`: status **good** (one step below "complete"), interfaces "USB Ethernet WiFi", comment: "All resolutions supported (up to 2400DPI). Flatbed, ADF simplex and Duplex supported."
- man page sane-pixma(5): MX920 is in the list headed "Currently, the following models work with this backend".
- ChangeLog 2013-12-16: "Canon MX920 reported as working; ADF is still buggy"; "MX920 has 14" ADF paper length"; "fix vertical stripe shifting for MX920".
- ChangeLog 2013-07-19: "Canon Pixma MX920 has duplex ADF and supports max. 600 dpi @ ADF."
- man page on networking: "Port 8610 is the standard port for mfnp, 8612 for bjnp."
- man page says the timeout default is 1000 ms; the program really uses 10000.
- Owner's report: https://alioth-lists.debian.net/pipermail/sane-devel/2013-October/031811.html ; ADF hang thread: https://alioth-lists.debian.net/pipermail/sane-devel/2017-September/035627.html

---------------------------------------------------------------------------------------------------
## 5. Running the real scanimage against a fake on localhost [P]

Ubuntu 24.04: `apt install sane-utils`. A private configuration directory (nothing in /etc changes):
```
/tmp/spec-tools/sane.d/dll.conf      pixma
/tmp/spec-tools/sane.d/pixma.conf    auto_detection=no
                                     bjnp://127.0.0.1
SANE_CONFIG_DIR=/tmp/spec-tools/sane.d scanimage -L
  device `pixma:MX920_127.0.0.1' is a CANON Canon PIXMA MX920 Series multi-function peripheral
scanimage -d pixma:MX920_127.0.0.1 --source "ADF Duplex" --mode Gray --resolution 300 --batch=p%d.pnm
```
Other port: `bjnp://127.0.0.1:18612`. Broadcast discovery skips the loopback interface; it was tested with two network namespaces.
The fake must answer UDP discover and identity on 8612 with `MDL:MX920 series`. No product id is needed.
Sources are called `Flatbed`, `Automatic Document Feeder`, `ADF Duplex`; modes `Color`, `Gray`, `Lineart`.

### Tools (our own code, MIT)
- `/tmp/spec-tools/fake_mx920.py`: the fake. Prints `READY ...` when listening; `--report FILE` writes warnings and events as JSON on SIGTERM; a clean client gives **zero warnings**.
  Useful options: `--port-offset 10000 --pages N --sheet-length 14 --last-flag 0x28 --joint-end --chunk 1400 --split-tcp 7 --block N --busy 2 --fail-at 4 --block-delay 300 --empty-read zero --back-upright --ink BK=15,Y=0 --paper-out --status-format xml --throttle 3 --print-file F`.
  By default backs are turned by 180 degrees, the last side ends with 38, and reading past the end is met with silence, as SANE describes.
  `expected_rows()` returns the pixels a client must get, so any test can compare without SANE.
- `check_scans.py [flat|adf|all]`: runs scanimage and compares every pixel. `worked_example.py`: section 2.12.

### Results
Pixel-exact: flatbed 75/150/300/600 colour and grey full size; windows with odd offsets at 75/300/600/1200/2400; feeder 3 sheets at 75..600; duplex 2 sheets at 75..600; last flag 38 and 28; legal length; empty feeder; busy start; cancel and scan again; 1.4 KB and 8 KB pieces.
Failed, for reasons in SANE 1.2.1 and not in the protocol: (a) replies whose header is split over TCP segments (it reads the header once; fixed in git); (b) replies that are an exact multiple of the piece size, 1.6.

---------------------------------------------------------------------------------------------------
## 6. Order of trials on the real MX920

1. Discover + identity + status on 8611 and 8612 (harmless); save the raw replies: they answer the [?] about id string, status shape, ink names, bytes 6-7.
2. Flatbed 75 dpi grey, then 300 colour. Log: XML replies, piece size m, flags of the last blocks.
3. Feeder with one sheet, simplex: flags of the last block, F320 bytes after it, second scan right after.
4. Two sheets duplex: F320 before backs, orientation, end.
5. Cancel in the middle, then scan again.
