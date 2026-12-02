# NOVA-SERVER

Android management app and embedded Ktor API for the NOVA messaging prototype.

## Included
- Foreground service hosting the API on port 8787 and listening on network interfaces
- SQLite accounts, sessions, direct messages, groups, channels, channel memberships and discussions
- Group and channel owner permissions and role badges
- Authenticated media upload/download for images, videos and audio files (10 MB limit)
- Owner-only release publishing endpoint for NOVA APK updates
- Public update metadata and APK download endpoints
- Owner tools for account tags, bans and reports

## First run
1. Install and open NOVA-SERVER.
2. Start the server.
3. Open Owner controls and claim the first owner account once.
4. After a service restart, sign in with the existing owner username and password. Use the owner panel's Publish NOVA update section to select a newer APK, enter a version code greater than the installed client's version, and publish it.
5. In NOVA, configure the same server URL and use Settings -> Check for updates.

## Network and security
The embedded API binds to 0.0.0.0:8787, so other devices on the same Wi-Fi may reach it using the host phone's LAN IP. Account sessions are stored in SQLite; active online presence is tracked separately through authenticated WebSocket connections and is lost when clients disconnect or the service stops. The current service still uses plain HTTP and is a development prototype. Do not forward port 8787 directly to the public internet.

For users in different cities/countries, a publicly reachable relay/tunnel or hosted gateway, HTTPS/TLS, persistent session/token management, backups, rate limits, abuse protection and operational monitoring are still required. A phone behind carrier-grade NAT cannot accept arbitrary incoming internet connections by itself.

## Update signing
Android only accepts an in-place update when the new APK is signed with the same signing certificate as the installed app. Configure a protected, stable release key in CI before using this feature for public releases. Do not publish a private signing key in a public repository.

## Build
GitHub Actions builds a debug APK on pushes to main. Use JDK 17 and Android SDK 35.

## Calling foundation (signaling relay)
The authenticated `/api/events` WebSocket now relays these event types:
- `call.invite`, `call.accept`, `call.reject`, `call.end`
- `call.offer`, `call.answer`, `call.ice`
- `call.reaction`

Send a JSON text frame with `type`, and either `to` (a username for a one-to-one call) or `groupId` (an existing group the sender belongs to). Optional call metadata belongs in the `data` object. The server authenticates the socket, checks group membership or recipient existence, limits the frame size, and relays the sender identity with the event. The relay is signaling only: it does not carry audio/video media and does not create a WebRTC peer connection.

## What is still required for real internet calls
The Android messenger still needs its WebRTC call engine and call screens wired to this signaling protocol. For reliable calls across different networks, deploy this API behind a public HTTPS/WSS endpoint and configure a TURN service (for example, coturn) with authenticated credentials and reachable UDP/TCP/TLS ports. STUN alone is not reliable on all mobile networks and NAT types. Until that deployment and end-to-end testing are complete, cross-city audio/video calling is not available.
