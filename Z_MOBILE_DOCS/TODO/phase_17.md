## Phase 17: Google Cast

*(Supports local and cloud media via a phone-hosted LAN HTTP proxy; `ACCESS_LOCAL_NETWORK` permission for API 37 is
already declared in `AndroidManifest.xml`.)*

- [ ] **Cast SDK & MediaRouter integration (`play-services-cast-framework`, `media3-cast`):**
    - Request `ACCESS_LOCAL_NETWORK` at runtime on API 37+ before Cast discovery/proxy use.
    - Guard Cast `OptionsProvider` `<meta-data>` / `CastContext` initialization with `GoogleApiAvailability`
      (`ConnectionResult.SUCCESS`) so devices without Google Play Services gracefully hide the Cast button and never
      crash.
    - Run a `mediaPlayback` foreground service (paired with a `MediaSession`) while a Cast session is active so Android
      does not kill the phone-hosted LAN HTTP proxy when the screen locks or the app goes to the background.
    - Add Cast button to `MediaViewerScreen` chrome (and optionally top bar while an active Cast session is running).
    - Support casting still photos and videos with remote play/pause/seek controls, syncing active viewer swipes to the
      receiver, and handling disconnects cleanly.
- [ ] **Phone-hosted LAN HTTP media proxy:**
    - Serve Cast-compatible streams from a lightweight LAN HTTP server bound to `0.0.0.0` (protected by a random
      per-session URL token, supporting `HTTP 206 Partial Content`, `Accept-Ranges: bytes`, `Content-Length`, and
      `Content-Type` for video seeking) backed by `ContentResolver` (for `LOCAL_ONLY` / `SYNCED`) and upstream
      `OkHttpClient` fetches (for `CLOUD_ONLY` — handling session cookies, Tailscale/VPN routing, and self-signed TLS
      transparently, using Cast-compatible JPEG photos via `/api/photos/{id}/thumbnail?size=1440` or `/download` and
      Range-proxied video).
    - *(Optional later optimization: short-lived signed Cast URLs on the server for direct server-to-receiver `CLOUD_ONLY`
      video streaming.)*