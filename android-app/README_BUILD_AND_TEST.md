# NearChat – Native Android Project (Kotlin + Jetpack Compose)

## What Works Over Bluetooth-Only vs What Needs Wi-Fi Direct / Hotspot

| Feature | Bluetooth-Only (No Wi-Fi Direct/IP) | Wi-Fi Direct / Local Hotspot |
|---|---|---|
| Discovery & Pairing (`P2P_CLUSTER`, auth digits) | **Yes** (BLE + Bluetooth) | **Yes** (faster peer discovery) |
| Encrypted 1-to-1 Text Chat (X25519 + AES-256-GCM) | **Yes** | **Yes** |
| Encrypted Files, Photos, Voice Notes (`<= 25 MB`) | **Yes** (via Nearby `Payload.Type.FILE` + encrypted `FILE_META`) | **Yes** (higher throughput) |
| Offline Voice Calls (8 kHz IMA-ADPCM E2EE) | **Yes** (runs directly over Nearby bytes — no IP needed) | **Yes** (uses encrypted UDP when same group/subnet TCP reachability passes; auto-falls back to Nearby after 3s if no UDP arrives) |
| Live Video Calls (CameraX + H.264 E2EE) | **No** (Bluetooth bandwidth insufficient) | **Yes** (requires confirmed Wi-Fi Direct group or shared LAN + TCP reachability probe on port 50102) |
| Multi-Hop Mesh Relay + ACK-Confirmed Store-and-Forward | **Yes** | **Yes** |

## Build & CI Status (Honest Verification Breakdown)
- **Successfully Validated in Sandbox**:
  - GitHub Actions workflow syntax & 4-secret check verified in `/.github/workflows/android.yml`.
  - Gradle 8.9 wrapper verified (`gradlew` executable `100755`, `gradle-wrapper.jar` + `gradle-wrapper.properties` present).
  - Static grep audit confirmed zero `Log.` calls, zero `InetAddress.isReachable()` calls, and zero modifications to web `/src/`.
  - Applet workspace check (`compile_applet` / `lint_applet`) executed cleanly.
- **Not Executed Locally in Sandbox (Requires Android SDK 35 + JDK 17)**:
  - Kotlin compilation (`./gradlew compileDebugKotlin`), JUnit unit tests (`./gradlew testDebugUnitTest`), debug/release APK (`./gradlew assembleDebug`, `assembleRelease`), and AAB (`bundleRelease`) could not run locally because this Linux container has no JDK or Android SDK installed.
  - Emulator testing and physical two-device / three-device testing have **not** been performed in this sandbox; run them via Android Studio or GitHub Actions CI.

## Local Build Commands (Android Studio / Terminal)
```bash
cd android-app
chmod +x gradlew
./gradlew clean testDebugUnitTest assembleDebug
```
Debug APK output path (once built locally or downloaded from CI artifact `nearchat-debug-apk`):
`android-app/app/build/outputs/apk/debug/app-debug.apk`

Optional signed release APK & Play Bundle (all 4 secrets/env vars required; never commit keystores):
```bash
export NEARCHAT_KEYSTORE_PATH=/path/to/release.keystore
export NEARCHAT_KEYSTORE_PASSWORD=...
export NEARCHAT_KEY_ALIAS=...
export NEARCHAT_KEY_PASSWORD=...
./gradlew assembleRelease bundleRelease
```

## V3 Security & Architecture Fixes
1. **Wi-Fi Direct Matching & Group Sync (`WifiDirectFallbackTransport`, `CallManager`)**:
   - Registers Wi-Fi Direct DNS-SD local service (`_nearchat._tcp`) carrying NearChat `deviceId` so peers match reliably on Android 10–15 even when `deviceAddress` is redacted (`02:00:00:00:00:00`).
   - Validates MAC addresses strictly, never assumes Nearby endpoint ID or BT MAC is a Wi-Fi Direct MAC, and verifies both phones share the same `groupFormed` + `groupOwnerIp` before IP calling.
2. **Application-Level TCP Reachability (`WifiDirectFallbackTransport`)**:
   - Replaced ICMP `InetAddress.isReachable()` with a temporary TCP handshake (`NC_PROBE` -> `NC_OK`) on port `50102` with explicit timeouts and socket cleanup.
3. **Granular Call Media Stages (`CallManager`, `VoiceCallEngine`, `VideoCallEngine`, `CallScreen`)**:
   - Separated `CallStatus.CONNECTING_MEDIA` from `CallStatus.ACTIVE` and tracked 7 real media stages (`signalingConnected`, `voiceTransportConnected`, `audioCaptureInitialized`, `remoteAudioReceived`, `videoTcpConnected`, `videoDecoderInitialized`, `firstVideoFrameRendered`).
4. **Encrypted File Transfer (`ChatRepository`, `NearChatViewModel`)**:
   - Encrypted `FILE_META` inner payload (`fileName`, `fileSize`, `mimeType`, `sha256`, `kind`, `conversationId`) with AES-256-GCM + AAD, enforced 25 MB limit, extracted real URI display names/MIME types, and cleaned temporary files on completion/cancel/failure.
5. **ACK-Confirmed Message Delivery (`NearChatDatabase` v5, `ChatRepository`, `ChatScreen`)**:
   - Added `MessageDeliveryStatus.QUEUED`, `MIGRATION_4_5`, monotonic `DeliveryStatusTransitions`, sender-validated `ACK_DELIVERED`/`ACK_READ`, duplicate ACK protection, and exponential-backoff retry worker keeping unacked packets in `pending_packets` until true destination ACK.
6. **GitHub Actions CI (`/.github/workflows/android.yml`)**:
   - Requires all 4 signing secrets (`HAS_SIGNING_SECRETS`) before building/uploading signed `app-release.apk` and `app-release.aab`; keeps unsigned release compilation isolated (`continue-on-error: true`) and never labeled as signed.
