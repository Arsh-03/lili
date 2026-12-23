# Feature 27 — Single-App Online MCP (Approval-Gated, Default OFF) & Phase 6 Cleanup

## Goal
Support optional Web Search, HTTPS Web Fetch, and a clean Google Workspace MCP scaffold inside the **same single APK** — strictly behind a Master **`Online Mode: OFF/ON`** toggle (default **`OFF`**) and mandatory per-call **Approve / Deny** confirmation — plus upgrade deprecated Node 20 GitHub Actions and sync `todo.md`.

> **Air-Gapped Alternative:** Release **`build-33`** (`aba5764`, Feature 26) is preserved as the **final 100% air-gapped APK** with zero `INTERNET` permission.

## Privacy & Security Guarantees
- Declares **only** `android.permission.INTERNET` (added here after Features 24–26 passed CI air-gapped).
- Still **zero** `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, storage, contacts, SMS, or location permissions.
- Uses pure JDK `HttpURLConnection` (**zero** OkHttp, Retrofit, Firebase Analytics, Mixpanel, Segment, Crashlytics; `CACTUS_TELEMETRY=0`).
- `android:usesCleartextTraffic="false"` remains enforced; `OnlineMcpPolicy` rejects non-HTTPS URLs and private/loopback SSRF hosts (`localhost`, `127.*`, `10.*`, `172.16-31.*`, `192.168.*`, `169.254.*`, `::1`).
- Never attaches voiceprint, WhatsApp inbox, or offline Vault data in outgoing requests.
- Zero hardcoded OAuth secrets or API keys.

## Changes Made
1. **Policy & Config Store** ([`OnlineMcpPolicy.kt`](../app/src/main/java/com/jarvis/core/online/OnlineMcpPolicy.kt))
   - Master `onlineEnabled` defaults to **`false`**.
   - HTTPS-only & SSRF host validation, DuckDuckGo Instant Answer search URL builder, HTML/script/style stripper with char cap (`4,000`), and encrypted `WorkspaceConfig` (`oauthClientId`, `mcpEndpointUrl`).
2. **Approval-Gated HTTP Client** ([`OnlineMcpClient.kt`](../app/src/main/java/com/jarvis/core/online/OnlineMcpClient.kt))
   - Two-phase flow: `requestApproval(req)` stages exact method, URL, target, payload preview, and attached-data summary; `approveAndExecute(id)` runs only after explicit tap on `Dispatchers.IO`.
   - Implements DuckDuckGo Web Search, HTTPS Web Fetch, and clean Google Workspace MCP scaffold.
3. **Manifest, App & UI** ([`AndroidManifest.xml`](../app/src/main/AndroidManifest.xml), [`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt), [`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt))
   - Added **Online MCP (Approval-Gated)** card with Master toggle, Search/Fetch buttons, inline Approve/Deny review block, and Google Workspace OAuth Client ID config screen.
   - Updated top banner to honestly reflect `ONLINE MODE: OFF BY DEFAULT • APPROVAL-GATED HTTPS • CACTUS_TELEMETRY=0`.
4. **CI Workflow Cleanup** ([`build-apk.yml`](../.github/workflows/build-apk.yml))
   - Upgraded all deprecated Node 20 GitHub Actions to verified Node 24-native major tags:
     `actions/checkout@v7`, `actions/setup-java@v6`, `android-actions/setup-android@v4`, `gradle/actions/setup-gradle@v6`, `actions/upload-artifact@v7`, `softprops/action-gh-release@v3`.
   - Updated manifest/APK permission audit to allow only expected permissions (default-OFF `INTERNET`) and fail on forbidden permissions or networking/analytics dependencies (`okhttp`, `retrofit`, `firebase-analytics`, etc.).
5. **Roadmap Sync** ([`todo.md`](../todo.md))
   - Synced all checkboxes and baseline headers across Features `01`–`27`.

## Tests Added
- [`OnlineMcpPolicyTest.kt`](../app/src/test/java/com/jarvis/core/online/OnlineMcpPolicyTest.kt)
