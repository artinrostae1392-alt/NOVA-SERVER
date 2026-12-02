# NOVA-SERVER

Android app for starting and stopping an embedded NOVA API process on the host phone.

## First milestone
- Android management app
- Foreground service for a persistent server process
- Ktor CIO HTTP server on port 8787
- Basic GET / and GET /health endpoints
- GitHub Actions debug APK workflow

## Important limitations
This is an early local-network prototype, not a production public messaging server. It does not yet include user accounts, authentication, chat storage, media handling, WebSockets, push notifications, rate limits, or TLS. Do not expose port 8787 directly to the public internet. Android battery management and manufacturer restrictions may stop long-running services. Public access will require a secure tunnel or relay and proper authentication/TLS.

## Build
GitHub Actions builds a debug APK on pushes to main and manual workflow dispatch. Use JDK 17 and Android SDK 35.
