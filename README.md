# IP Camera (Android)

Turns an Android tablet into a LAN IP camera. Live MJPEG stream and snapshots over **HTTPS**, password-protected.

> Status: builds with Gradle 9.9 / AGP 9.5 on JDK 25 (Android Studio 2026.2 bundled JBR). Not yet tested on a device. Build: `./gradlew assembleDebug`.

## Use
1. Install & open the app, grant Camera (and Notifications) permission.
2. Note the generated **password** (shown once; username is `camera`) and tap **Start streaming**.
3. From any device on the same network open `https://<tablet-ip>:8443/`.
4. First visit shows a certificate warning (self-signed). Compare the SHA-256 fingerprint shown in the app with the one in your browser's certificate details, then proceed.

| Endpoint | Purpose |
|---|---|
| `/` | Browser viewer |
| `/stream.mjpg` | MJPEG stream (VLC, ffplay, NVR software, `<img>`) |
| `/snapshot.jpg` | Single JPEG |

```bash
ffplay -tls_verify 0 "https://camera:PASSWORD@192.168.1.50:8443/stream.mjpg"   # use -tls_verify 0 only after checking the fingerprint
curl -k -u camera:PASSWORD https://192.168.1.50:8443/snapshot.jpg -o snap.jpg
```

## Security model
| Control | Implementation |
|---|---|
| Transport | TLS 1.2/1.3 only; self-signed ECDSA P-256 cert generated on-device, SANs = current LAN IPs, auto-regenerated if IPs change or near expiry. Private key in a PKCS12 file protected by a random password held in Keystore-backed EncryptedSharedPreferences |
| Authentication | Required on every endpoint (HTTP Basic over TLS). No default or blank password: 24-char random password generated at first run |
| Password storage | Only a salted PBKDF2-HMAC-SHA256 (150k iterations) hash, stored encrypted; plaintext shown once |
| Brute force | Per-IP lockout after 5 failures, doubling up to 15 min; constant-time comparison |
| Network scope | Requests from non-private source addresses (not RFC1918/link-local/loopback/ULA) are rejected, so a router port-forward alone won't expose it |
| Hardening | GET/HEAD only, connection + viewer caps, `no-store`/CSP/nosniff headers, no cleartext, backups disabled |
| Camera use | Foreground service with a persistent notification; encodes frames only while someone is watching |

Limitations / recommendations
- Self-signed cert means trust is manual (fingerprint check). For stricter setups, put the tablet behind a reverse proxy with a real cert.
- Don't forward the port to the internet. For remote access use a VPN (WireGuard/Tailscale).
- Rate limiting is per source IP; the LAN-only check is the main defense against distributed guessing.
- Give the tablet a DHCP reservation, enable screen pinning/kiosk mode, and exempt the app from battery optimization for 24/7 use.
