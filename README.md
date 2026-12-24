# TV Remote

Android app (5.0+) that turns a phone into a TV remote, over Wi-Fi or infrared. No ads, accounts or third-party libraries.

| | Phone needs | TV needs |
|---|---|---|
| **Wi-Fi** | nothing special | Android TV or Google TV, on the same network |
| **Infrared** | an IR transmitter (many Xiaomi/Redmi/POCO, some Honor and Huawei) | an IR sensor; any brand or system |

## Using it
- **Wi-Fi:** choose the TV and type the code it shows. If it is not found, enter its IP address. Guest networks often
  keep devices apart, which blocks this. Turning a TV *on* only works if it stays on the network in standby.
- **Infrared:** choose your brand, or **Auto-find**, which tries every known power code until the TV reacts.

- **Drag:** swipe for arrows, tap for OK, tap with two fingers for Back. Works with every kind of remote.
- **Plain Android TVs** without Google's remote service: install TV Cursor (`tv/`, Android 7+) on the TV and switch it on in
  its accessibility settings. It acts out the buttons sent over Wi-Fi: arrows, OK, Back, Home, volume, playback, power off.
  It accepts only phones paired with a code while its own screen is open. It can also draw a pointer, which the phone app
  no longer uses.

Long-press volume, channel or arrows to repeat. You can save several TVs of both kinds.

## How it works
- Infrared codes in `app/src/main/assets/codes.json` are generated from
  [Flipper-IRDB](https://github.com/Lucaslhm/Flipper-IRDB) (CC0) by `tools/build_codes.py`; see its header.
- Wi-Fi uses the Android TV Remote protocol v2, checked against
  [androidtvremote2](https://github.com/tronikos/androidtvremote2). The typed code verifies the TV while pairing. Later
  connections are encrypted, but do not check again that it is the same TV.

## Building
    ./gradlew assembleDebug          # APK in app/build/outputs/apk/debug
    ./gradlew testDebugUnitTest      # encoder, protocol and screen tests (uses local ports 6466 and 6467)

Publishing needs your own signing key and probably your own `applicationId` (`app/build.gradle.kts`).
