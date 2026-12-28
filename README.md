# Flipside Print

An Android app for one Canon PIXMA MX920 series printer. It prints on **both sides** of the paper,
which Canon's own apps no longer do on this model, and it scans, copies and shows ink levels.

It isn't made or supported by Canon. It has no ads, accounts or tracking, and pages go straight from
your device to the printer over your own network.

> **Tried on a real MX920 on 2026-12-26:** two-sided pictures, printing from another app's Print menu and
> scanning a page all work. The rest has only been tested against a pretend printer and scanner. [FEATURES.md](FEATURES.md) lists every feature and its state.

## Install

Android 10 or later.

1. Open `FlipsidePrint.apk` on the tablet or phone.
2. If Android asks, allow the app you opened it from to install apps.
3. Open Flipside Print and tap **Find printer**.

A newer version installs over the old one and keeps your settings, as long as it's signed with the
same key.

## First test on the printer

1. Load a few sheets of plain Letter paper in the lower cassette.
2. On the home screen, tap **Start the test**, then **Print the test sheet**.
3. Turn the sheet over like a page in a book and tap the answer that matches:
   - **The 2 is on the back and upright:** done.
   - **The 2 is on the back but upside down:** the app switches how it sends backs. Print it again.
   - **The 2 is on a second sheet:** the app switches to guided flip, where you load the stack again
     for the backs.
4. Next, print one photo, scan one page from the glass, and scan one sheet from the feeder.

If something fails, open **Ink and status**, then **Printer check**, and copy the text. It holds
everything the printer says about itself.

## Print from other apps

1. Tap Print in the other app, open the printer list and pick **MX920 with Flipside**. Canon's entry for
   the same printer stays in the list.
2. Pull down the options. The first time, set **Two-sided** to **Long edge**. After that Android starts
   with what's under **Usual choices** in this app's settings, which is both sides.
3. Paper type and quality are under **More options**.

The first time, Android warns that the document may pass through a server. It says that about every
print service you install. This app sends pages straight to the printer.

## How close to the edge it prints

These are Canon's own limits for the MX920. The app keeps pages inside them, so a white border is normal.

| Paper | Sides | Top | Bottom |
|---|---|---|---|
| Letter, Legal | 6.4 mm left, 6.3 mm right | 3 mm, or 5 mm two-sided | 5 mm |
| A4, A5, B5 | 3.4 mm | 3 mm, or 5 mm two-sided | 5 mm |
| Photo paper, borderless | none | none | none |

**Fit inside the margins** and the Print menu shrink a page that would run into the border. **Actual size**
and **Fill and trim the edges** cut off what falls in it.

## Settings worth knowing

- **Pages in one job** starts at 2, because MX920 owners report that long AirPrint jobs stop partway.
  Raise it if longer jobs come out complete.
- **Let the printer choose the cassette** helps if the printer turns jobs down.
- **New connection for each scanned page** is the first thing to change if the feeder stops after a page.

## Build it

You need JDK 17 or later and the Android SDK (API 36), or Android Studio.

```
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/
./gradlew :core:test :app:testDebugUnitTest
```

To sign the release, put a `keystore.properties` file in this folder. It is ignored by git:

```
storeFile=/path/to/flipside-release.p12
storePassword=...
keyAlias=flipside
keyPassword=...
```

Use the same key every time, or Android won't install the new version over the old one.

## How it works

| Part | What's in it |
|---|---|
| `core` | Plain Kotlin with no Android in it: sheet planning, the page format, printer messages, scanning, JPEG and PDF writing |
| `app` | The screens, Android's print service, and drawing pages |
| `tools` | A pretend printer and scanner in Python, for testing without paper |
| `docs/scan-protocol.md` | What travels between the app and the scanner |

- **Printing** uses IPP on port 631. The app draws every page at 600 dpi and sends it as AirPrint raster
  (URF), because the printer doesn't take PDFs.
- **Two-sided** jobs ask for `two-sided-long-edge` or `two-sided-short-edge`. Long-edge backs are turned by
  180 degrees first, which is what an owner's MX920 listed that it wants.
- **Scanning and ink levels** use Canon's own network protocol, BJNP, on ports 8612 and 8611. The code was
  written from a description of the protocol, not from other software's code.

### Test on an emulator

```
python3 tools/pretend_printer.py --out printed
python3 tools/pretend_scanner.py --host 0.0.0.0 --port-offset 10000
./gradlew :app:connectedDebugAndroidTest
```

The **Build** workflow on GitHub does the same on Android 10 and 15 when you start it by hand under Actions.

In the app on an emulator, type `10.0.2.2:6310+10000` as the printer's address. The pretend printer saves
every side it receives as a picture.
