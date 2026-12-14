# Android on-device Linux runtime preview

## Target configuration

- Android 10 or newer on 64-bit ARM.
- Ubuntu Base 24.04.5 ARM64, installed into AO's private app storage on first setup.
- TAWCROOT, built from `wmww/tawc` commit `30462e6943727d2d11e4a73044ead165ce9876a0`. The upstream README licenses production code outside `deps/` under MIT. Only the freestanding production engine is built; its MIT notice and source commit are bundled in the APK.
- The Linux ARM64 AO daemon, built from this repository and bundled in the APK. It uses the existing daemon API, storage, project management, and agent adapters.
- Node.js 24.22.1, Git, tmux, Python and Qwen Code 0.30.0. Projects live under the guest's `/root/projects` and AO state under `/root/.ao/data`.
- Existing manual pairing and mobile project/session screens connect to the local daemon. A desktop and an AO Cloud account are optional.

The Ubuntu and Node archives are downloaded over HTTPS and checked against pinned official SHA-256 values before extraction. APT verifies Ubuntu package metadata; npm resolves the pinned Qwen CLI version with its registry integrity checks. Package dependencies are not a frozen offline image. First setup needs internet access and at least 3 GB free. Model inference needs a configured provider or a separately installed local inference server; model weights and local inference are not included.

This is an experimental implementation. TAWCROOT's upstream Android coverage does not establish Ubuntu, AO or Qwen compatibility on a particular phone. APK installation, Ubuntu bootstrap, an agent turn and Android lifecycle behavior still need device validation.

## Android process model

`modules/local-runtime` owns the Expo native boundary. It packages TAWCROOT as `jniLibs/arm64-v8a/libtawcroot.so` with legacy native-library extraction so Android can execute it from the installed app's native library directory. The downloaded guest binaries run through TAWCROOT rather than Android's ordinary executable loader. The engine uses the APK's bundled daemon, explicit guest environment variables and telemetry disabled.

A non-sticky foreground service owns installation and daemon supervision. Repeated install/start requests are ignored while an operation is active. The notification reports setup or runtime activity, and an optional wake lock keeps the CPU awake while AO runs. Restart waits for Stop to complete. Stop requests daemon and agent shutdown, waits for graceful exit, then reaps remaining same-UID processes identified by their guest memory mappings or working directory. Removal refuses to proceed with live or uninspectable guest processes.

Setup uses a staging directory. The archive reader checks paths, limits extracted bytes and handles links without executing guest code during extraction. The install marker is written after package setup succeeds, then the staging rootfs is renamed into place. An interrupted setup can be retried; retry does not replace an installed rootfs. Rootfs deletion does not follow symlinks and refuses active mountpoints. The bundled daemon is refreshed atomically on Start after an APK update; user projects and databases remain in the rootfs.

The daemon's run file supplies its actual port and PID, including an ephemeral fallback if port 3001 is occupied. Native control requests check that the recorded process belongs to AO and the selected rootfs before using the run-file address.

## Network boundary and release blocker

The repository requires the primary daemon listener to stay unauthenticated on `127.0.0.1`; this preview preserves that rule. Android shares loopback networking across app UIDs. Consequently, another Android app with internet permission can reach this control listener. TAWCROOT does not create a network namespace or a security sandbox. The authenticated Mobile API does not protect the separate primary listener.

Start presents this limitation and the runtime is marked as a preview. Use only throwaway projects and credentials. Production rollout needs an approved Android transport design that keeps local control private to AO. The preview must not be described as app-isolated just because its files are private.

The UI uses the existing authenticated Mobile API instead of storing primary-listener details as a machine pairing. Enabling this API is an explicit action and opens AO's existing opt-in LAN listener on `0.0.0.0`. The screen describes plaintext HTTP, offers Disable, and Stop closes the listener. The pairing password is handed to the connection screen through memory, never through route parameters; existing paired-device credentials stay in SecureStore. Refreshing advertised endpoints retains the working same-phone loopback address.

## Compatibility and limits

Ubuntu is the initial candidate because its glibc packages suit the daemon and mainstream coding tools. Debian and Alpine are not selectable: they need their own archives, bootstrap and device verification; Alpine's musl environment also needs a compatible Node distribution. PRoot is not bundled or advertised as a fallback until its binary and lifecycle are integrated.

Linux programs have AO's Android UID and can access data permitted to that app. Importing Android Documents/Downloads through the Storage Access Framework is not implemented; existing local-project screens refer to directories inside the guest. Android and OEM background or phantom-process limits can stop work despite the foreground service and wake lock. Automatic boot startup, a distro desktop/compositor and local model inference are outside this preview.

## Build and verification

The Mobile workflow runs TypeScript and the complete Vitest suite before its Android job. The Android job installs Java 17, Go 1.27.4, Android 36 and the React Native-pinned NDK, generates the Expo native project and assembles an ARM64 release-variant APK with the development signing key. It checks for the embedded JavaScript bundle, Linux daemon, TAWCROOT executable and MIT notice before uploading `ao-android-local-runtime-arm64`.

CI sets `AO_ANDROID_RUNTIME_PREVIEW=1`, giving the APK its own `aoagents.dev.localruntime` application ID and disabling OTA updates. It can coexist with the normal app and requires no Metro server. This is a test artifact, not a production-signed release.

Local verification completed during implementation:

- Mobile TypeScript check and all 639 Vitest files, 6974 cases.
- Expo Android prebuild and Expo module autolinking discovery.
- Kotlin compilation of the installer, archive helper and foreground service against Android 36 API declarations.
- A real Linux ARM64 daemon build with `CGO_ENABLED=0`, including execution of `ao version`.
- Real-daemon smoke verification with scratch data: startup, creating/registering a local Git project, project persistence across restart and graceful shutdown.

The Kotlin check is not a full Gradle/APK build. Device verification must still cover SHA rejection, successful Ubuntu bootstrap, authenticated pairing, a local Git project, one agent turn, app background/foreground, process death recovery, Stop/Restart, package update and safe explicit removal. CI packaging results and device evidence must be recorded before the runtime is treated as usable.
