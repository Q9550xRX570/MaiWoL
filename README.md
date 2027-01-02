# MaiWoL: Wake on LAN for Android

MaiWoL is a free, open source Wake on LAN (WoL) app for Android. Wake a computer from your phone, see whether it is on, and shut it down over SSH. The magic packet goes from your phone to your network. There is no account, no ad, and no analytics in the middle.

<p align="center">
  <a href="https://maiwol.com"><img src="https://img.shields.io/badge/Website-maiwol.com-0284C7?style=for-the-badge" alt="Website"></a>
  <a href="https://github.com/Q9550xRX570/MaiWoL/releases/tag/v2.2.5"><img src="https://img.shields.io/badge/Release-v2.2.5-38BDF8?style=for-the-badge" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=for-the-badge" alt="GPL-3.0"></a>
  <a href="https://www.virustotal.com/gui/file/897adb1985be9683f3ef6708ac615540545bdd2df8cacaede3177c92f8a18d8c"><img src="https://img.shields.io/badge/VirusTotal-0%2F68_Clean-10B981?style=for-the-badge" alt="VirusTotal"></a>
</p>

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="240" alt="Device cards with wake, shut down, sleep and restart buttons, dark theme">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="240" alt="Device cards, light theme">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="240" alt="Why won't it wake? checks and steps">
</p>

## What you can do

- Wake one computer, or every computer in a group.
- Away from home, send the packet from a Raspberry Pi, NAS, or router that is always on. The app signs in to it over SSH, so no wake port has to be open.
- See whether it answered, and why the card says so.
- Find out why a computer does not wake: checks on the phone, steps for Windows, Linux, and macOS, and a live test.
- Shut it down over SSH or a webhook, only if you set that up. Sleep, restart, and your own SSH commands get their own buttons.
- Get a notification when the computer has started, if you turn it on.
- Turn an LG webOS TV on and off.
- Put the wake button on the home screen, in Quick Settings, on a schedule, or behind a Tasker intent.

The app is a normal Android app: Kotlin, Jetpack Compose, Room. Release builds are about 2 MB.

## Wake

A magic packet is six `0xFF` bytes and the MAC address repeated sixteen times. MaiWoL sends it as many times as you choose, to the local network broadcast. If a WAN or DDNS address is saved, it sends that same number there too. SecureOn, the 6-byte NIC password, is included when you set one.

## Is it on?

Each computer is checked over TCP or UDP. The app picks one: TCP when SSH, a port, or a local address is set, and UDP when there is only an internet address. You can choose yourself.

- TCP: **on** when an operating system answers, **off** when only ping does, **unreachable** when nothing does. Many computers do not answer ping once they are off, so they show as unreachable.
  With SSH the app compares the saved server identity, so another device at the same address does not count. An internet address counts as on only through a port you entered or SSH, because the router answers on the others.
  A paired LG TV says itself whether its screen is on. In standby it shows as off.
- UDP: **reached** when anything answers, otherwise **unreachable**.

One miss does not flip the card. A second miss does. Tapping the badge checks once and shows that result immediately.

After a wake, MaiWoL asks again with the same check. An answer turns the card on. Two misses leave it off or unreachable.

## Shut down, if you want it

Remote shutdown is off until you turn it on.

- SSH runs the command you write. The default is `shutdown /s /f /t 0`. Password works, and so does a private key: paste the text that starts with `-----BEGIN`, or choose a file. Phones without DocumentsUI can still sign in with the pasted text. OpenSSH, PEM, and PuTTY `.ppk` are recognized by their contents. You can test the sign-in without powering the machine off. The server's identity is saved on the first sign-in, and a different server is refused before any password is sent.
- HTTP GET and HTTP POST call a URL you provide, for a script or a smart plug. Plain `http://` works for addresses on your own network. Internet addresses need `https://`.
- LG TV (webOS) turns off an LG television over your home network. Pair once and accept the request on the TV screen. MaiWoL then fills in the MAC address if the field is empty. The TV's certificate is saved while pairing, and a different one is refused before the key is sent.

To turn an LG TV on, MaiWoL sends the same magic packet as for a computer. Allow it in the TV settings first: "Turn on via Wi-Fi", under "TV On With Mobile" or "Mobile TV On" depending on the model.

On Wi-Fi at home the app uses the local address. On mobile data it uses the WAN or DDNS address.

## Close to hand

- Devices, groups, and alarms you can drag into your own order. Wake the whole group from the top bar.
- A 2×1 card widget and a 1×1 wake icon. Quick Settings tile. Long-press shortcuts on the launcher icon.
- A one-shot date or a weekly alarm. Alarms are restored after the phone reboots.
- A background intent for Tasker, MacroDroid, or `adb`.
- DNS lookup and a ping tool when you want to look at the network yourself.
- Optional Shizuku scan, so a LAN sweep can read MAC addresses without root.

## Private by default

Nothing is sent to MaiWoL. There is no tracker SDK and no ad SDK. Sockets open only to addresses you typed.

A PIN or fingerprint can lock the app and the widgets. The PIN is stored as a SHA-256 hash. Card fields can be shown, masked, or hidden. Android backup and device transfer skip the device database and the PIN. Shutdown passwords, SSH keys, and the TV pairing key are encrypted in the device database with a key held by Android Keystore. Your own export is separate: a `.maiwol` file encrypted with AES-256-GCM and your password, or plain JSON, where those passwords and keys are readable.

## Downloads (v2.2.5)

| Phone | File | SHA-256 | VirusTotal |
| :--- | :--- | :--- | :--- |
| Most phones (arm64) | [MaiWoL-v2.2.5-arm64-v8a.apk](https://github.com/Q9550xRX570/MaiWoL/releases/download/v2.2.5/MaiWoL-v2.2.5-arm64-v8a.apk) | `a29ea5ac892879cf38003e2f7ea13fcfde4fa3661117246fe82fe330927cd7bb` | [0/68](https://www.virustotal.com/gui/file/a29ea5ac892879cf38003e2f7ea13fcfde4fa3661117246fe82fe330927cd7bb) |
| Any phone (universal) | [MaiWoL-v2.2.5-universal.apk](https://github.com/Q9550xRX570/MaiWoL/releases/download/v2.2.5/MaiWoL-v2.2.5-universal.apk) | `897adb1985be9683f3ef6708ac615540545bdd2df8cacaede3177c92f8a18d8c` | [0/68](https://www.virustotal.com/gui/file/897adb1985be9683f3ef6708ac615540545bdd2df8cacaede3177c92f8a18d8c) |
| Older 32-bit phones | [MaiWoL-v2.2.5-armeabi-v7a.apk](https://github.com/Q9550xRX570/MaiWoL/releases/download/v2.2.5/MaiWoL-v2.2.5-armeabi-v7a.apk) | `686865983c473f427b2cfe6e05b4d52860e0622c8685ba57ef00f15604ead76c` | [0/68](https://www.virustotal.com/gui/file/686865983c473f427b2cfe6e05b4d52860e0622c8685ba57ef00f15604ead76c) |
| Emulator and Android PC | [MaiWoL-v2.2.5-x86_64.apk](https://github.com/Q9550xRX570/MaiWoL/releases/download/v2.2.5/MaiWoL-v2.2.5-x86_64.apk) | `ed593c97b2e204cf3b2476228ab48e4adbbc5058abc2b6db5cf36166261a66c9` | [0/67](https://www.virustotal.com/gui/file/ed593c97b2e204cf3b2476228ab48e4adbbc5058abc2b6db5cf36166261a66c9) |

F-Droid metadata is in the repo. The app is not in the F-Droid catalog yet. Play is in closed testing: [join the testers](https://groups.google.com/g/maiwol-testers), [opt in](https://play.google.com/apps/testing/com.mai.wol), then [open the store page](https://play.google.com/store/apps/details?id=com.mai.wol).

Questions: [contact@maiwol.com](mailto:contact@maiwol.com)

## Wake from another app

Action `com.mai.wol.ACTION_WAKE_DEVICE`, package `com.mai.wol`.

| Extra | Type | Meaning | Example |
| :--- | :--- | :--- | :--- |
| `device_name` | String | Saved name | `Workstation` |
| `device_id` | Long, Int, or String | Saved id | `1` |
| `mac_address` | String | MAC, if the device is not saved | `AA:BB:CC:DD:EE:FF` |
| `ip_address` | String | WAN or DDNS | `home.ddns.net` |
| `local_ip` | String | LAN address | `192.168.1.100` |
| `port` | Int or String | UDP port, default 9 | `9` |
| `packet_count` | Int or String | Burst, 1–20 | `5` |
| `secure_on` | String | 6-byte hex SecureOn | `123456789ABC` |

```bash
adb shell am broadcast -a com.mai.wol.ACTION_WAKE_DEVICE -p com.mai.wol --es device_name "Workstation"
```

## Build

```bash
git clone https://github.com/Q9550xRX570/MaiWoL.git
cd MaiWoL
./gradlew assembleRelease
```

On Windows, run `gradlew.bat assembleRelease`. APKs land in `app/build/outputs/apk/release/`.

## License

[GPL-3.0](LICENSE). You can read it, change it, and share it under the same terms.
