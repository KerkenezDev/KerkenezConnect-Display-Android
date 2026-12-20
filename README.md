# Kerkenez Display for Android

The Android companion app for [Kerkenez Connect](https://github.com/KerkenezDev/KerkenezConnect)'s **Second Display** feature. Turns an Android tablet or phone into a low-latency, high-refresh-rate wireless or USB monitor for Windows with hardware HEVC/H.264 decoding, S-Pen / stylus pressure & tilt, and multi-touch input.

---

## Features

- **USB (ADB) & Wi-Fi (`kdisp/1`) Streaming**: Mutual-TLS control channel, low-latency `KDU1` UDP video over Wi-Fi (with automatic TCP fallback), and `KDV1`/`KDI1` streaming over USB ADB.
- **Hardware-Accelerated Decoding**: Uses Android `MediaCodec` with low-latency output (`HEVC` or `H.264`) and native display refresh rate matching (e.g. `60 Hz`, `90 Hz`, `120 Hz`).
- **Aspect-Ratio Accurate & Multi-Orientation**: Automatically fits any monitor aspect ratio (`16:9`, `16:10`, `21:9`, `4:3`, portrait) with centered letterboxing and 1:1 coordinate mapping, plus smart `SENSOR_LANDSCAPE` / `SENSOR_PORTRAIT` locking.
- **Stylus & Multi-Touch Digitizer**: Forwards batched 240 Hz stylus events (hover, pressure, Cartesian tilt X/Y, barrel button, eraser, palm rejection) and up to 10-point multi-touch.
- **Dark-Mode Companion UI**: Configure resolution presets, refresh rate, codec, DPI scaling, hover cursor, and input mode, or keep a lightweight foreground readiness service running.

---

## Requirements

- **Android 8.0 (API 26)** or newer
- **Kerkenez Connect v1.1.0+** on Windows 10/11 with the optional Second Display virtual driver installed

---

## Download & Install

1. Download the latest `KerkenezDisplay-*.apk` from [GitHub Releases](https://github.com/KerkenezDev/KerkenezConnect-Display-Android/releases/latest).
2. Install using either method:
   - **Sideload on Android:** Open the downloaded `.apk` and allow **Install unknown apps** when prompted.
   - **USB ADB from Windows:** Enable **Developer options → USB debugging**, connect via USB cable, tap **Allow**, then use the **Install APK** button on your device card inside Kerkenez Connect (or run `adb install KerkenezDisplay-*.apk`).
3. Open **Kerkenez Display**, pair with your Windows PC via USB or Wi-Fi PIN, and start streaming.

---

## Building from Source

Requires **JDK 17**, the **Android SDK** (`compileSdk 34`), and **Gradle 8.7**:

```bash
git clone https://github.com/KerkenezDev/KerkenezConnect-Display-Android.git
cd KerkenezConnect-Display-Android
gradle assembleDebug testDebugUnitTest
```

---

## License & Notices

Licensed under the **MIT License** — see [LICENSE](LICENSE) and [NOTICES.md](NOTICES.md).
