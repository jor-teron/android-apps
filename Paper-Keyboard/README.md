# Paper Keyboard for Android

## 1. How it started
Paper Keyboard began as a web demo in `jor-teron/sites` (`apps/lab/paper-keyboard/`). A phone's camera watches a printed A4 keyboard sheet and pairs with a desktop over WebRTC (PeerJS, 4-digit code). The web demo got as far as detecting the sheet's four corner shapes, but browser camera quality and blur held it back, so the project is moving to a native Android app.

## 2. User needs
- Type on a desktop or TV using only a phone and a sheet of paper.
- Sharper camera frames and steadier detection than a browser can give.
- Short pairing codes, connections that survive restarts, and big tap targets.
- Builds done on the assistant's computer, since Jor's PC is low on RAM.

## 3. What it does (planned)
The phone points at a printed keyboard sheet, works out where each key is from markers on the sheet, follows your fingertip, and sends a key whenever your finger rests on a key for a moment.

## 4. Features (release 1 plan)
- ArUco marker sheet (IDs 0–3 in the corners, 4–9 as edge backups) with the existing key layout.
- Sending keys over the local network (LAN).
- Pairing, a camera view with key highlights, settings, and a button to download the sheet PDF.
- Built so other sheet types can be added later.

## 5. Methods and techniques
- Marker detection maps the sheet onto the camera image (homography), using any four visible markers.
- Fingertip tracking with a hand-landmark model.
- A press counts when the finger rests on a key (about 0.4 s), followed by a short cooldown.
- Each sheet is described in its own layout file (`paper-sheet-layout.js` geometry, in mm).

## 6. Technology
Android (Kotlin), CameraX, OpenCV ArUco (DICT_4X4_50), MediaPipe Hands. The APK will be built for 64-bit only, with a target size of about 15–25 MB. The mockup sheets are made with Python, reportlab and opencv-contrib.

## 7. Future plans
- Corner-shape sheets (circle, square, triangle, plus) and other sheet types.
- Bluetooth keyboard mode (no receiver needed on the PC or TV).
- WebRTC through the existing web page and 4-digit code.
- A fold-out paper stand for the phone.

## 8. Ending notes
This is still in brainstorming. No app code has been written yet, and nothing gets built until Jor says go. One question is still open for the LAN connection: should text land in a browser page served by the phone, or does the PC run a small receiver that types into any app? There is no Android app code in this folder yet — only the project plan, sheet-generation scripts, key layout (`paper-sheet-layout.js`), and the printable PDFs in `sheets/`. Target phone: Lava Play Ultra 5G.

## Regenerating the printable sheets

Printable A4 landscape PDFs (print at 100%):

- `sheets/paper-keyboard-aruco-sample.pdf` — original corner shapes (circle, square, triangle, plus) plus edge ArUco markers
- `sheets/paper-keyboard-aruco-full.pdf` — all-ArUco (corners 0–3, edge backups 4–9)

Regenerate them with Python, reportlab, and opencv-contrib-python. On Debian/Ubuntu, DejaVu Sans is also needed (`fonts-dejavu-core`):

```bash
pip install reportlab opencv-contrib-python numpy
python make_sheet.py        # writes paper-keyboard-aruco-sample.pdf in the current directory
python make_sheet_full.py   # writes paper-keyboard-aruco-full.pdf in the current directory
mv paper-keyboard-aruco-*.pdf sheets/
```
