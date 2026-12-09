# NearChat native Android build and test

Use JDK 17, the Android SDK Platform 35, and the repository's Gradle 8.9 wrapper. Android Studio may configure the SDK through `local.properties`. For terminal builds set `JAVA_HOME` and `ANDROID_HOME`.

```bash
cd android-app
bash ./gradlew clean
bash ./gradlew lintDebug
bash ./gradlew testDebugUnitTest
bash ./gradlew assembleDebug
bash ./gradlew assembleRelease
bash ./gradlew bundleRelease
```

| Output | Path relative to `android-app/` |
| --- | --- |
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` |
| Unsigned release APK | `app/build/outputs/apk/release/app-release-unsigned.apk` |
| Signed release APK | `app/build/outputs/apk/release/app-release.apk` |
| Release bundle | `app/build/outputs/bundle/release/app-release.aab` |
| Android Lint | `app/build/reports/lint-results-debug.html` |
| Unit test HTML and XML | `app/build/reports/tests/testDebugUnitTest/` and `app/build/test-results/testDebugUnitTest/` |

Debug builds use the Android debug signing key. Local releases are unsigned unless the keystore path, store password, key alias, and key password are provided through `NEARCHAT_KEYSTORE_PATH`, `NEARCHAT_KEYSTORE_PASSWORD`, `NEARCHAT_KEY_ALIAS`, and `NEARCHAT_KEY_PASSWORD`. An unsigned APK requires signing before installation. CI uses the same secret names, with `NEARCHAT_KEYSTORE_B64` in place of the path. The Android workflow checks the generated packages and publishes them with SHA-256 manifests, Gradle logs, and test reports.

## Source behavior

- Discovery and pairing use Google Play services Nearby Connections in `P2P_CLUSTER` mode. Nearby negotiates the available Bluetooth and Wi-Fi transports. Trusted peers can reconnect automatically when rediscovered.
- Private chat uses X25519-derived AES-GCM keys. On exhaustion, an outgoing text stays in the outbox for long-press **Retry**. Delivery and read statuses require authenticated acknowledgements. The ACK sequence and receive window live in the app's private Room database.
- Direct attachments use authenticated encryption for both metadata and file bytes. The receiver checks size and SHA-256 before saving the file and acknowledging delivery. An unconfirmed attachment with a retained local copy can be retried by long-pressing the failed message.
- Mesh forwarding relays eligible packets with bounded TTL and duplicate suppression. Test with two established peer keys and an intermediate handset.
- Call signaling is authenticated and requires the updated app on both call participants. Voice uses encrypted IMA-ADPCM over Nearby or an available UDP path. Video uses CameraX and encrypted H.264 over TCP, requires an authenticated TCP challenge-response on port 50102, and reports video connected after a remote frame renders. A failed video path can fall back to voice.

## Physical device checks

1. Install the same debug APK on two devices with Google Play services using `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Allow Nearby/Bluetooth permissions, enable Bluetooth and Wi-Fi, and disconnect internet access. On older Android versions, enable location for discovery. Compare the displayed pairing digits and verify the safety fingerprints on both devices.
2. Send a private message, then open the peer conversation and confirm that the sender shows **Delivered** and then **Read**. Turn radios off, queue a message, reopen the app, and restore radios. Confirm trusted reconnection and delivery without a duplicate bubble. On an exhausted outgoing message, long-press it and select **Retry**.
3. Transfer a known photo or document up to 25 MB. Compare the original and received SHA-256 using test copies of both files. Interrupt a second transfer and verify it stays unconfirmed until a verified transfer is completed.
4. Grant microphone and camera permissions. Test bidirectional voice over Nearby, then video on a shared LAN or Wi-Fi Direct. Confirm that video status follows the first remote frame, test voice fallback with the video route unavailable, then check microphone, camera, and notification cleanup after hanging up.
5. Establish the sender and recipient's keys in a three-device setup. Move the sender and recipient beyond direct range while the relay remains connected to both. Confirm relay hop information and an authenticated ACK back to the sender.
6. Repeat permission denial and restore flows on Android 12 and Android 14 or 15. Check discovery, lock-screen call notification, background restrictions, and the active foreground-service types for voice and video.

Gradle checks cover compilation, lint, JVM tests, and packaging. Radio behavior, permission prompts, and media interoperability require the device checks above.
