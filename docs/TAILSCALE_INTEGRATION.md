# Tailscale and DSHgo integration

DSH Mobile ships two Android variants so older devices remain installable:

| Variant | Minimum Android | Transport |
|---|---:|---|
| Standard | API 24 (Android 7.0) | User-supplied HTTPS workbench URL |
| Tailscale | API 26 (Android 8.0) | Official in-process `libtailscale` engine and app-scoped VPN |

The Tailscale variant is built from the official `tailscale/tailscale-android` repository pinned to commit `9f5a8e8434b3ecdf99b248d7de67f6b66da47d22`. CI runs the upstream `make androidsdk` and `make libtailscale` targets, stages the resulting `libtailscale.aar` only in the build workspace, then compiles the Tailscale flavor. The generated AAR and signing material are not committed.

## In-app tunnel flow

1. Open **隧道** in the Tailscale flavor.
2. Start Tailscale interactive login; the returned HTTPS authentication URL opens in the browser.
3. Approve Android's VPN permission prompt.
4. The foreground `VpnService` starts the in-process engine. The VPN builder is restricted to this app package; it does not capture other apps' traffic.
5. The LocalAPI status snapshot is parsed by `TailnetPeerParser`. Only explicitly online peers with validated `*.ts.net` MagicDNS names become candidates.
6. Discovery probes only `https://<magicdns>/` on the default HTTPS port. Android's normal TLS trust chain and hostname verification remain enabled; redirects are not followed, IP fallbacks and cleartext probing are rejected.
7. A peer is selected only when the response matches the DSHgo bridge fingerprint (the `dsh-auth-` cookie or known DSH workbench signature). The discovered URL is then handed to the existing same-origin HTTPS WebView container.

## PC-side bridge compatibility

The desktop must have the DSHgo PC plugin installed and running. The plugin publishes the workbench through Tailscale Serve and provides the DSH authentication cookie / bridge behavior. DSH Mobile does not invent a parallel REST API: after identity probing, it opens the PC plugin's real web bridge in the existing WebView, preserving its HTTP, WebSocket, cookie, upload and session behavior.

The Android client does not install or execute desktop plugin code. Install/update the PC plugin on the desktop using the upstream DSHgo instructions: https://github.com/just-a-FA-for-name/DSHgo/tree/main/pc-plugin

## Security and lifecycle

- VPN authorization is explicit and revocable through Android.
- VPN routing is restricted to the DSH Mobile application package.
- LocalAPI credentials/state are persisted through Android Keystore-backed encrypted storage.
- Discovery never treats a missing `Online` flag as online and never downgrades HTTPS to HTTP.
- TLS certificate or hostname failures are not bypassed.
- The Standard flavor remains API 24+ and has no reference to libtailscale classes.
- Tailscale flavor is API 26+ because the official gomobile AAR and DSHgo reference implementation target Android API 26.

## Verification boundary

CI can compile and run JVM tests for both flavors, but a green build does not prove a successful tailnet login on every device or carrier. VPN consent, account login, MagicDNS reachability, PC plugin authentication and network handover still require physical-device end-to-end validation. Do not treat a successful peer probe as proof that the desktop user is authorized; the DSHgo bridge's own authentication remains authoritative.
