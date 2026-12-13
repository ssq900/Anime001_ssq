# Third-party notices

## DSHgo Android integration code

The following Tailscale integration sources in `app/src/tailscale/java/com/dsh/mobile/` are adapted from DSHgo by Fa2517:

- `Prefs.java`
- `Diagnostics.java`
- `NetworkChangePolicy.java`
- `SecureStore.java`
- `Tunnel.java`
- `TailscaleVpnService.java`

Upstream: https://github.com/just-a-FA-for-name/DSHgo  
License: MIT, Copyright (c) 2026 Fa2517.

MIT License

Copyright (c) 2026 Fa2517

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Tailscale libtailscale

The generated `libtailscale.aar` is built in CI from the pinned upstream repository
https://github.com/tailscale/tailscale-android at commit
`9f5a8e8434b3ecdf99b248d7de67f6b66da47d22`.

Tailscale source code is distributed under the BSD 3-Clause license. The AAR is
generated in the CI workspace and is not committed to this repository. See the
upstream repository's LICENSE file for the complete license text.
