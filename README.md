# Control BT-Wi-Fi — Android TV Remote & Mouse

[![Platform](https://img.shields.io/badge/Platform-Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/subeesh-ct/Control-BT-Remote-App/releases)
[![Language](https://img.shields.io/badge/Language-Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Version](https://img.shields.io/badge/Version-1.0-2563EB?style=for-the-badge)](https://github.com/subeesh-ct/Control-BT-Remote-App/releases)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20%7C%20BT%20HID%209.0%2B-0EA5E9?style=for-the-badge)](https://github.com/subeesh-ct/Control-BT-Remote-App/releases)

Turn your Android smartphone into a fast **Bluetooth Mouse, Keyboard, and Wi-Fi TV Remote** for Android TV, Google TV, Fire TV, and Smart TVs — with **no companion app required on your TV**.

---

## Overview

**Control BT-Wi-Fi** combines two connection modes in a single lightweight, AMOLED-dark Android app:

1. **Bluetooth Mode (Hardware HID):** Emulates a physical Bluetooth Mouse, Keyboard, and Remote. Works completely offline without Wi-Fi or USB Debugging.
2. **Wi-Fi / Mobile Hotspot Mode (Direct ADB):** Connects over home Wi-Fi or directly via your phone's Mobile Hotspot (no router or internet needed) for instant remote navigation, TV App Management, and remote APK installation.

---

## Key Features

| Category | Details |
| :--- | :--- |
| **Bluetooth Mouse & Touchpad** | Hardware-level pointer, tap-to-click, scrolling, adjustable cursor speed slider, and speed lock toggle. |
| **Bluetooth Remote (D-Pad)** | One-tap switch between Touchpad and D-Pad, plus Power, Settings, YouTube, Back, Home, Apps, Volume, Mute, and Media controls. |
| **Smart Keyboard Drawer** | Slide-in typing bar supporting **Live Typing** (instant keystrokes) and **Send Text** across both Bluetooth and Wi-Fi modes. |
| **Wi-Fi & Hotspot Remote** | Automatic LAN/Hotspot TV discovery, manual IP connect, hold-to-repeat D-Pad, volume, media, power, and instant text input. |
| **TV App Manager (Wi-Fi)** | Browse installed TV apps from your phone — Launch, inspect App Info, Clear Cache, Force Stop, or Uninstall remotely. |
| **Remote APK Installer (Wi-Fi)** | Sideload `.apk` files from phone storage or install directly from a download URL onto your TV. |
| **Background & Lock-Screen Stability** | Uses `connectedDevice` Foreground Services, Partial WakeLock while active, and battery keep-alive support to stay connected when the screen locks. |
| **Persistent Notification** | Silent lock-screen notification with a one-tap **Disconnect** action (auto-reappears after 2 seconds if accidentally swiped away while connected). |
| **AMOLED Dark UI & Debug Log** | Pure black (`#000000`) interface with haptic feedback, unified top status bar, and a built-in **Live Debug Log** (triple-tap the top status bar). |

---

## Requirements

- **Phone:** Android 7.0+ (API 24) for Wi-Fi Mode; **Android 9.0+ (API 28)** for Bluetooth HID Mode.
- **TV (Bluetooth Mode):** Any TV or device supporting standard Bluetooth mice/keyboards (Android TV, Google TV, Fire TV, Samsung, LG, or PC).
- **TV (Wi-Fi Mode):** Android TV, Google TV, or Fire TV with **USB Debugging** enabled.

---

## Installation

1. Download the latest APK from the [Releases](https://github.com/subeesh-ct/Control-BT-Remote-App/releases) page.
2. Open the APK on your phone and allow **Install unknown apps** if prompted.
3. On first launch, allow **Notifications** and **Unrestricted Battery / Background Running** so the connection stays active when your phone screen turns off.

---

## How to Use

### 1. Bluetooth Mode (Mouse + Remote + Keyboard)

1. Open **Control BT-Wi-Fi** and switch to the **Bluetooth** tab.
2. Tap the **Bluetooth icon** in the top-right corner (if Bluetooth is off, tap **Turn ON Bluetooth** inside the app).
3. Tap **Pair New TV** and allow device visibility.
4. On your TV, go to **Settings → Bluetooth** *(or **Remotes & Accessories**)*.
   - *If your phone is already listed from an older pairing, select it and tap **Forget** first.*
5. Select **Add / Pair accessory**, choose your phone name, and accept **Pair** on both screens.
6. *First-time setup:* If the TV pairs without connecting right away, select your phone name on the TV and tap **Connect** once. After that, tap **`↻`** in the app anytime to reconnect.

### 2. Wi-Fi / Mobile Hotspot Mode (Remote + TV Apps + APK Install)

**One-time TV setup:**
1. On your TV, go to **Settings → System → About** *(or **Device Preferences → About**)*.
2. Click **Android TV OS build** 7 times to enable Developer Options.
3. Open **Settings → System → Developer Options** and turn ON **USB Debugging**.

**Connect from phone:**
1. Connect your phone and TV to the **same Wi-Fi network**, or connect your TV to your phone's **Mobile Hotspot**.
2. Open the **Wi-Fi** tab in the app and tap the **Search icon**.
3. Tap your discovered TV *(or enter its IP address manually)*.
4. On your TV screen, check **"Always allow from this computer"** and press **OK**.

---

## Troubleshooting

- **Bluetooth shows "Connected", but buttons or cursor don't respond on TV:**
  - Tap **`↻`** next to the red **`✕`** button in the top bar and choose **Refresh Connection (1-Tap Fix)**.
  - If still stuck: unpair the TV in **Phone Bluetooth Settings** and tap **Pair New TV**. If it persists, **Forget** your phone on the TV as well, then pair fresh.
- **Wi-Fi mode cannot find or connect to the TV:**
  - Confirm **USB Debugging** is enabled on the TV and both devices share the same Wi-Fi or Hotspot network.
  - Re-scan using the **Search icon** if the TV's IP address changed.
  - *Note: Some newer Android 14 Google TV models restrict standard TCP Port 5555 ADB; Bluetooth Mode works without ADB on those TVs.*
- **Connection drops when the phone screen locks:**
  - Set Battery Usage to **Unrestricted / Allow background activity** for Control BT-Wi-Fi in App Info, and keep Notifications enabled.
- **Inspecting live Bluetooth events:**
  - **Triple-tap the top status bar** inside the app to view and copy the Live Debug Log.

---

## Tech Stack & Building from Source

- **Language:** Kotlin (no bloated third-party SDKs)
- **Bluetooth Stack:** Android `BluetoothHidDevice` API (`SUBCLASS1_COMBO` — composite Mouse, Keyboard, and Consumer Control HID descriptor)
- **Wi-Fi Stack:** Lightweight custom ADB-over-TCP client (`AdbClient` + RSA `AdbCrypto`) with LAN/Hotspot subnet scanner (`HotspotTvScanner`)
- **Build Configuration:** Gradle Kotlin DSL (`compileSdk = 34`, `targetSdk = 34`, `minSdk = 24`, JDK 17)
- **CI/CD:** Automated APK builds via GitHub Actions (`.github/workflows`)

**To build locally:**
1. Extract `control-bt-project.zip` and open the `project/` folder in **Android Studio** (JDK 17).
2. Sync Gradle and build a Debug or Release APK — or run the workflow directly from the **Actions** tab in this repository.

---

## Author

Built by **[Subeesh (`subeesh-ct`)](https://github.com/subeesh-ct)**

If this project helps you, consider giving it a ⭐ on GitHub!
