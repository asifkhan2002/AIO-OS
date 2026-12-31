# AIO OS (All in One OS)

Android full-system Windows virtualization app powered by **QEMU** (`arm64-v8a`, no root, Android 10+ / API 29+).

## Architecture
- **UI**: Kotlin, Jetpack Compose, Material 3 (`app/src/main/java/com/aioos/app/`).
- **Engine**: QEMU (`qemu-system-i386`, `qemu-system-x86_64`, `qemu-system-aarch64`, `qemu-img`) packaged as `lib*.so` in `app/src/main/jniLibs/arm64-v8a/` with `useLegacyPackaging = true` / `extractNativeLibs="true"` so Android extracts them into `nativeLibraryDir` with execute permissions.
- **Display**: Embedded RFB/VNC client (`VncSocketClient`) connecting strictly over a local Unix-domain socket (`-display vnc=unix:...`).
- **Service**: `VmForegroundService` (`specialUse` foreground service type) managing the QEMU process lifecycle and live log streaming.

## Build Steps

### 1. Cross-compile QEMU for Android `arm64-v8a`
```bash
export ANDROID_NDK_HOME=/path/to/android-ndk-r27c
chmod +x scripts/build_qemu_android.sh
./scripts/build_qemu_android.sh
```
This populates `app/src/main/jniLibs/arm64-v8a/libqemu-*.so` and `app/src/main/assets/qemu-bios/`.

### 2. Build the Debug APK
```bash
./gradlew assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Licensing
- QEMU and its bundled firmware are licensed under **GPLv2** (see `LICENSE`).
- Full source code and build scripts are included in this repository.
