# Controller

Turn your Android phone into a real Windows Xbox 360 controller.  
**2–5 ms over Wi-Fi · ~1 ms over USB · Under 1 MB · Zero ads.**

- **Website & 1-click setup guide:** https://aihehye.github.io/controller/
- **Latest release downloads:** https://github.com/aihehye/controller/releases/latest

---

## Quick Download

| Download | What's inside |
| --- | --- |
| [**Controller-Share.zip**](https://github.com/aihehye/controller/releases/latest/download/Controller-Share.zip) *(0.98 MB)* | Complete bundle: `ControllerPad.apk`, `controller-host.exe`, and `Start-Controller-Host.cmd` |
| [**ControllerPad.apk**](https://github.com/aihehye/controller/releases/latest/download/ControllerPad.apk) | Android app (Android 8.0+) |
| [**controller-host.exe**](https://github.com/aihehye/controller/releases/latest/download/controller-host.exe) | Lightweight Rust host for Windows |

### 3-Step Setup

1. **Install on Android:** Download and tap `ControllerPad.apk` on your phone.
2. **Run on Windows:** Double-click `Start-Controller-Host.cmd` (or `controller-host.exe`).  
   If your PC does not have the free Xbox virtual controller driver yet, install it once:
   ```powershell
   winget install --id Nefarius.ViGEmBus -e
   ```
   When Windows Firewall prompts you, click **Allow** on Private networks.
3. **Tap & Play:** Open **Controller Pad** on your phone. Your PC appears automatically — tap once and play any Steam, Game Pass, emulator, or browser game.

---

## 3 Ways to Connect

| Method | Typical Latency | Best For | How |
| --- | --- | --- | --- |
| **1. Normal Home Wi-Fi** | ~3–6 ms | Easiest | Connect phone and PC to the same Wi-Fi, open both apps, tap your PC name. |
| **2. Laptop 5 GHz Hotspot** | ~1–3 ms | Best wireless | Turn on **Mobile hotspot (5 GHz)** on Windows and join it from your phone. Skips your home router (1 hop instead of 2) while keeping internet on your laptop. |
| **3. USB-C Cable** | ~1 ms | Wired feel | Plug your phone into your PC with USB-C and enable **USB tethering** on Android. Zero Wi-Fi jitter. |

---

## Highlights

- **Real XInput device:** Emulates a standard Xbox 360 controller via ViGEmBus — works out of the box with Steam, Xbox Game Pass, emulators, and browser games.
- **Stick Feel presets:** Switch between `Precision`, `Smooth` (default), and `Linear` response curves right inside the app.
- **PC-to-phone rumble:** Dual-motor XInput vibration forwarded straight to your phone's haptics.
- **Auto-reconnect & auto-discovery:** Zero-config UDP discovery (`29871`) and binary 16-byte input frames (`29870`). See [PROTOCOL.md](PROTOCOL.md) for the wire spec.

---

## Build from Source

### Windows Host (`host/`)

Requires [Rust](https://rustup.rs/) (2024 edition) and [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) installed on Windows:

```powershell
cd host
cargo build --release
```

Output: `host\target\release\controller-host.exe` (or run `start-host.cmd` from the repo root).

### Android App (`android/`)

Requires JDK 17 and Android SDK Platform 35 (`android/local.properties` pointing to your SDK):

```powershell
cd android
.\gradlew.bat assembleRelease
```

Output: `android\app\build\outputs\apk\release\` (use `assembleDebug` for an unsigned debug APK ready to sideload immediately).
