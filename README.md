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
The embedded API binds to 0.0.0.0:8787, so other devices on the same Wi-Fi may reach it using the host phone's LAN IP. The current service uses plain HTTP and in-memory sessions; it is a development prototype. Do not forward port 8787 directly to the public internet.

For users in different cities/countries, a publicly reachable relay/tunnel or hosted gateway, HTTPS/TLS, persistent session/token management, backups, rate limits, abuse protection and operational monitoring are still required. A phone behind carrier-grade NAT cannot accept arbitrary incoming internet connections by itself.

## Update signing
Android only accepts an in-place update when the new APK is signed with the same signing certificate as the installed app. Configure a protected, stable release key in CI before using this feature for public releases. Do not publish a private signing key in a public repository.

## Build
GitHub Actions builds a debug APK on pushes to main. Use JDK 17 and Android SDK 35.
