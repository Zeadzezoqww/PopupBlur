# PopupBlur

LSPosed module (`com.gooder.popupblur`) that applies `BackgroundBlurDrawable` behind:
- `com.android.launcher3` home menu (`com.android.launcher3.popup.PopupContainer`)
- `com.android.systemui` volume UI (both the collapsed vertical volume slider and the expanded volume panel + standalone floating action buttons)

## Installation
1. Download [`PopupBlur-v4.apk`](https://github.com/Zeadzezoqww/PopupBlur/raw/v1.3/release/PopupBlur-v4.apk) (also listed under [Releases](../../releases/tag/v1.3)).
2. If upgrading from v3 (`PopupBlur-v3-01yoba.apk`), uninstall v3 first because v4 is signed with a different key.
3. Enable **Popup Blur** in LSPosed with scope:
   - `com.android.launcher3`
   - `com.android.systemui`
4. Restart SystemUI (or reboot).

## Build
Requires the Android SDK (`platforms/android-34`, `build-tools/35.0.0`), JDK, `zip`, and `keytool`:

```bash
./build.sh
```

The signed APK will be generated at `PopupBlur-v4.apk`. (A local keystore `popupblur.keystore` is created on first build and excluded by `.gitignore`.)

## Diagnostics
Open both the collapsed slider and expanded volume panel once, then check the LSPosed log for `PopupBlur:` entries (logs `isCrossWindowBlurEnabled`, window title/size, `compose=true/false`, and matched view IDs/colors/radii once per distinct window layout).
