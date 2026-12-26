"""Clicks through the installed release build: find the printer, print the two-sided test, scan a page."""
import re, subprocess, sys, time
def adb(*a): return subprocess.run(["adb", *a], capture_output=True, text=True, timeout=60).stdout
def screen():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    return adb("shell", "cat", "/sdcard/ui.xml")
def shot(name):
    with open("%s/release-%s.png" % (sys.argv[1], name), "wb") as f: f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def find(text, seconds=40, last=False):
    end = time.time() + seconds
    while time.time() < end:
        hits = re.findall(r'(?:text|content-desc)="%s"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % text, screen())
        if hits:
            x1, y1, x2, y2 = map(int, hits[-1 if last else 0]); return (x1 + x2) // 2, (y1 + y2) // 2
        time.sleep(1)
    shot("stuck"); print(screen()[:4000]); print(adb("logcat", "-d", "-t", "80", "*:E")); sys.exit("didn't find: " + text)
def tap(text, **k): x, y = find(text, **k); adb("shell", "input", "tap", str(x), str(y)); print("tapped", text, flush=True); time.sleep(1)
adb("shell", "am", "start", "-n", "io.github.klongshore.flipside/.MainActivity")
tap("Find printer"); tap("Address"); adb("shell", "input", "text", "10.0.2.2:6310+10000"); adb("shell", "input", "keyevent", "66")
tap("Start the test"); find(".*lists double-sided.*"); tap("Print the test sheet")
time.sleep(2)
if "Allow" in screen(): tap("Allow", seconds=5)
find("Done: 1 sheet", 90); shot("done")
for _ in range(2): adb("shell", "input", "keyevent", "4"); time.sleep(1)
tap("Scan"); tap("Scan", last=True); find("Scan more", 90); shot("pages")
print("release build OK")
