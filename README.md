# DashPad

Use your Android phone (built for the Galaxy Z Fold 8) as a touchpad, keyboard, gamepad and Bluetooth remote for a Tesla Model 3.

## Download

Latest APK: https://github.com/gpguba/DashPad/releases/latest/download/DashPad.apk

Every push to `main` builds a new APK with GitHub Actions and publishes it as a release.

## Two tabs, two ways in

Tesla doesn't officially accept Bluetooth mice or keyboards. A USB mouse is known to work, and Bluetooth game controllers work in Arcade games (software 2023.26 and later). So DashPad tries two routes:

### Touchpad (experiment)

The phone pairs with the car as a standard Bluetooth HID device, using Android's `BluetoothHidDevice` profile (no root). Four modes, each a different HID report descriptor:

| Mode | What the car sees | Use |
|---|---|---|
| Touchpad | mouse + keyboard + media keys | slide to move, tap to click, hold or double-tap-and-slide to drag, two fingers to scroll, two-finger tap to right-click |
| Tablet | absolute pointer + keyboard + media keys | the box on the pad is the car's screen: slide to point, tap to click |
| Touch screen | single-touch digitizer + keyboard + media keys | touching the box touches the car's screen |
| Gamepad | 16-button gamepad, hat, two sticks, two triggers | Arcade games |

There are also Click / Hold / Right-click buttons, a speed slider, arrow and edit keys, a text box that types into the car (US layout), and volume / play / track keys.

**Pairing:** tap *Make visible*, then in the car go to Controls › Bluetooth › Add New Device and pick the phone. If the phone is already paired with the car, use *Connect to paired*. The car remembers the descriptor from pairing, so after switching mode, forget the phone in the car and pair again. Everything the car does (connects, refuses, asks for reports) shows on the Log tab.

**First test (Model 3, Dec 2026):** with the phone already paired as a phone, *Connect to paired* was refused by the car within half a second. That pairing was made before DashPad existed, so the car has no record of the phone as an input device. The next test is to forget the phone in the car's Bluetooth list (this doesn't remove the Tesla app phone key, which lives under Locks) and pair again with DashPad open, so the car sees the HID service while pairing.

### Remote (works for sure)

Tesla's own vehicle command protocol over Bluetooth LE, the same one the phone key uses, so it doesn't need internet or the Tesla app:

- Media: now playing (title, artist, album, source) with a live play slider and times, play/pause, next/previous track, next/previous favourite, volume up/down, volume slider that follows the car
- Charge port: open, close, or toggle (checks whether it's open first), plus Home screen and app-icon shortcuts that do it without opening the app
- Climate: on/off, driver and passenger temperature, defrost, steering-wheel heat
- Seat heaters: front and rear, off/1/2/3
- Car: wake, lock, unlock, trunk, frunk, flash lights, honk, Sentry Mode on/off

### Home screen widget

Add it from the launcher's widget list (DashPad car, 4×1). The left side follows the Tesla app: the car's name (from the VIN); a battery filled to the real level with the % inside (green while charging, red at 20% or less) and the range; the car's street address (its GPS position, looked up with Android's geocoder, so it also shows where you last parked; if the car doesn't share its position over Bluetooth, the phone's own position is used, since DashPad only reaches the car within about 9 m; from widget taps in the background that needs location "Allow all the time", offered in the Remote tab); and a status line while something is happening ("Tap again", "Locking…", "Locked ✓", "Out of range"). Then a row of icons like the Tesla app's: charge port, Sentry Mode, lock, frunk, trunk. An icon is white when that thing is open (the lock: when unlocked), and grey when it's closed or locked; the Sentry icon is red while Sentry Mode is on. Tap an icon to act on it: lock/unlock, Sentry on/off, open/close the charge port (with a cable plugged in it releases the cable, like the Tesla app; the icon is white while a cable is in), open the frunk, open/close the trunk (Tesla's toggle command; closing needs a powered tailgate). Unlock, open frunk and open trunk need a second tap within 4 seconds. Tap the battery to re-read the car. The bottom-right corner shows the time since the last reading, ticking ("00:42 ago").

The widget works without opening DashPad: taps run as background jobs that connect straight to the car's saved Bluetooth address (found the first time DashPad sees the car). Locks, doors, trunk, frunk and charge port come from the car's security side, which answers even while the car sleeps. Battery and Sentry come from the car's screen computer: they're read whenever it answers (the car often reports its sleep state as unknown, so DashPad just asks), and tapping the battery wakes the car if the reading is more than 30 minutes old or Sentry's state isn't known. The Sentry icon reads the real state first, waking the car if needed, then flips it and reads it back. Every 30 minutes the widget checks the car if it's in range (no scanning, no waking). The trunk is toggled with the same "move" command Tesla's own client uses, so closing works only on cars with a powered tailgate; there is no remote frunk close.

**Setup:** enter the VIN (Tesla app, or Controls › Software in the car) and tap *Save*. Sitting in the car with your key card, tap *Add key* › *Send request*, tap the card on the console reader and tap Confirm on the screen. DashPad shows each step the car reports (waiting for the card, added, or why not) and checks the key once it's added. The key is added with the Driver role, so it can't add or remove other keys; remove it any time under Controls › Locks.

DashPad needs its own key even if the phone is already a phone key: the Tesla app's key belongs to the Tesla app, and Android doesn't let other apps use it. The car lists DashPad's key separately.

The phone's key is a P-256 key made on the phone, kept in Android's secure hardware (Keystore ECDH) when available, otherwise in app storage. It never leaves the phone.

The play slider shows progress only: Tesla's command protocol has play/pause, track and volume commands but no seek, so it can't jump within a track. It reads the car's media state every 2 seconds while the Remote tab is on screen and ticks in between.

Infotainment commands need the car's screen awake. If it doesn't answer, DashPad wakes the car through the always-on security side and retries while the screen starts, so shortcuts work when you walk up to a charger. The Bluetooth link drops after 3 minutes unused.

## How the Remote works

`app/src/main/java/com/gerf/dashpad/tesla/` is a small, dependency-free Java port of the client side of [teslamotors/vehicle-command](https://github.com/teslamotors/vehicle-command):

- Find the car's BLE beacon by local name `S` + first 8 bytes of SHA-1(VIN) in hex + `C`, write to characteristic `0x212`, read indications on `0x213`, messages framed with a 2-byte length.
- Handshake per domain (VCSEC for locks/wake, infotainment for the rest): the car's session info is checked with its HMAC tag (this also catches a wrong VIN).
- Commands are AES-GCM encrypted with a key from ECDH (SHA-1, 16 bytes), with the SHA-256 of the signed metadata (domain, VIN, epoch, expiry, counter, flags) as associated data. Replies are encrypted too and checked the same way.
- If the car reports a stale session (new epoch, expired, counter), the client takes the session info the car sends with the fault and retries, like the official dispatcher.

### Protocol test

`tools/fakecar.go` is a fake car built from vehicle-command's own vehicle-side `Verifier`, speaking the BLE framing over TCP. `tools/TestCar.java` runs the DashPad client against it: add-key request, both handshakes, every Remote command, now-playing data, charge port open/close with its state read back, widget status (locks, trunk, frunk, battery, Sentry) changing with commands, a simulated infotainment reboot mid-session, a refused command, and a wrong VIN. The `protocol-test` job in the workflow runs it on every push.

## Layout

- `MainActivity` – tabs and permissions
- `TouchpadPage`, `PadView`, `GamepadView` – the touchpad tab
- `HidPad`, `Hid` – HID device registration, descriptors and reports
- `RemotePage`, `Car`, `CarLink` – the Remote tab, its controller and the BLE link
- `Shortcuts`, `ShortcutActivity` – Home screen / app-icon charge port shortcuts
- `CarWidget`, `WidgetJob`, `CarStatus` – the Home screen widget, its background jobs and saved status
- `KeyHolder` – the phone's car key
- `tesla/` – protocol: `Pb` (protobuf), `Session` (crypto), `Client` (dispatcher), `Cmd` (payloads), `MediaInfo` (now playing), `Framer`
- `LogPage`, `AppLog` – the log
