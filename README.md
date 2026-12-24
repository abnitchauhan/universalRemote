# TV Remote

Android app (5.0+) that turns a phone into a TV remote, over Wi-Fi or infrared, and
into a Bluetooth mouse and keyboard for it. No ads, accounts or third-party libraries.

| | Phone needs | TV needs |
|---|---|---|
| **Wi-Fi** | nothing special | Android TV or Google TV, on the same network |
| **Bluetooth** (mouse, keyboard) | Android 9+; some manufacturers leave the feature out | any TV that accepts a Bluetooth mouse |
| **Infrared** | an IR transmitter (many Xiaomi/Redmi/POCO, some Honor and Huawei) | an IR sensor; any brand or system |

## Using it
- **Wi-Fi:** choose the TV and type the code it shows. If it is not found, enter its IP address. Guest networks often
  keep devices apart, which blocks this. Turning a TV *on* only works if it stays on the network in standby.
- **Infrared:** choose your brand, or **Auto-find**, which tries every known power code until the TV reacts.

- **Drag:** swipe for arrows, tap for OK, tap with two fingers for Back. Works with every kind of remote.
- **Mouse:** a touchpad for a pointer on the TV, or Air mouse, which follows the phone's movement. Android TV has no
  pointer that a remote could switch on, so there are two ways to get one, each set up once per TV:
  - **TV Cursor** (`tv/`, Android TV 7+): a small app for the TV that draws the pointer and is steered over Wi-Fi. It must be
    switched on in the TV's accessibility settings, because Android lets only such services draw and click over other apps.
    It clicks the button under the pointer, or touches the screen there. It accepts only phones paired with a code while its
    own screen is open.
    On smart TVs with plain Android, which lack Google's remote service, it is also the whole Wi-Fi remote: letters, arrows,
    OK, Back, Home, volume and playback. It can switch the TV off but not on.
  - **Bluetooth:** the phone acts as a Bluetooth mouse. Needs no app on the TV.
- **Keyboard:** letter, number and symbol keys in the app that type straight onto the TV. Works over Wi-Fi without any
  extra setup. Infrared has no letter codes, so infrared remotes need Bluetooth for this.
  Without any of these, it works the TV's on-screen keyboard by infrared: it presses the arrows and OK from letter to
  letter. For that, the layout of the TV's keyboard is chosen or typed in once.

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
