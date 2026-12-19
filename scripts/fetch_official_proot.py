#!/usr/bin/env python3
"""Fetch and verify official PRoot Android libraries into app jniLibs.

The manifest signature is verified before parsing. Each native library is then checked
against the signed byte length and SHA-256 before it becomes an APK input.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import tempfile
import urllib.request
from pathlib import Path
from urllib.parse import urljoin, urlparse

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey

MANIFEST_URL = "https://github.com/sorsama/dsh-mobile-runtime/releases/latest/download/manifest.json"
RAW_PUBLIC_KEY = base64.b64decode("RZAmCAbwfFeuxZ4JVxXsgYDS49uOycb4bnjt4DoW00w=")
EXPECTED_KEY_ID = "20edea657d2e377a"
MAX_MANIFEST = 256 * 1024
MAX_SIGNATURE = 1024
MAX_PROOT_ASSET = 128 * 1024 * 1024
ALLOWED_ABIS = {"arm64-v8a", "x86_64"}
ALLOWED_INSTALL_NAMES = {"libproot.so", "libproot-loader.so"}


def fetch(url: str, limit: int) -> bytes:
    if urlparse(url).scheme != "https":
        raise ValueError("Refusing non-HTTPS runtime URL")
    request = urllib.request.Request(url, headers={"User-Agent": "DSH-Mobile-build/1"})
    with urllib.request.urlopen(request, timeout=60) as response:
        if urlparse(response.geturl()).scheme != "https":
            raise ValueError("Runtime download redirected away from HTTPS")
        length = response.headers.get("Content-Length")
        if length and int(length) > limit:
            raise ValueError("Runtime response exceeds configured limit")
        data = response.read(limit + 1)
        if len(data) > limit:
            raise ValueError("Runtime response exceeds configured limit")
        if length and len(data) != int(length):
            raise ValueError("Runtime response length mismatch")
        return data


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--abi", action="append", required=True, choices=sorted(ALLOWED_ABIS))
    args = parser.parse_args()

    manifest_bytes = fetch(MANIFEST_URL, MAX_MANIFEST)
    signature_url = MANIFEST_URL.rsplit("/", 1)[0] + "/manifest.json.sig"
    signature_text = fetch(signature_url, MAX_SIGNATURE).decode("ascii").strip()
    signature = base64.b64decode(signature_text, validate=True)
    if len(signature) != 64:
        raise ValueError("Invalid Ed25519 signature length")
    key_id = hashlib.sha256(RAW_PUBLIC_KEY).hexdigest()[:16]
    if key_id != EXPECTED_KEY_ID:
        raise ValueError("Pinned DSH runtime public key id mismatch")
    Ed25519PublicKey.from_public_bytes(RAW_PUBLIC_KEY).verify(signature, manifest_bytes)

    manifest = json.loads(manifest_bytes.decode("utf-8"))
    if manifest.get("schemaVersion") != 1:
        raise ValueError("Unsupported DSH runtime manifest schema")
    base_url = manifest.get("assetBaseUrl")
    if not isinstance(base_url, str) or not base_url.endswith("/") or urlparse(base_url).scheme != "https":
        raise ValueError("Invalid signed runtime asset base URL")

    for abi in sorted(set(args.abi)):
        architecture = manifest.get("archs", {}).get(abi)
        if not isinstance(architecture, dict):
            raise ValueError(f"Official runtime release has no {abi} PRoot assets")
        proot = architecture.get("proot")
        if not isinstance(proot, list) or len(proot) != 2:
            raise ValueError(f"Invalid PRoot asset list for {abi}")
        names = set()
        output_dir = args.output / abi
        output_dir.mkdir(parents=True, exist_ok=True)
        for item in proot:
            install_as = item.get("installAs")
            file_name = item.get("file")
            size = item.get("size")
            digest = item.get("sha256")
            if install_as not in ALLOWED_INSTALL_NAMES or install_as in names:
                raise ValueError(f"Unexpected PRoot install name for {abi}")
            names.add(install_as)
            if not isinstance(file_name, str) or not re.fullmatch(r"android-[A-Za-z0-9-]+\\.so", file_name):
                raise ValueError("Invalid PRoot asset filename")
            if not isinstance(size, int) or not (1 <= size <= MAX_PROOT_ASSET):
                raise ValueError("Invalid PRoot asset size")
            if not isinstance(digest, str) or not re.fullmatch(r"[a-f0-9]{64}", digest):
                raise ValueError("Invalid PRoot asset SHA-256")

            data = fetch(urljoin(base_url, file_name), MAX_PROOT_ASSET)
            if len(data) != size:
                raise ValueError(f"PRoot asset size mismatch: {abi}/{install_as}")
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(f"PRoot asset SHA-256 mismatch: {abi}/{install_as}")

            # Refuse a correctly signed but wrongly labelled ELF binary.
            if len(data) < 20 or data[:4] != b"\\x7fELF" or data[4] != 2 or data[5] != 1:
                raise ValueError(f"PRoot asset is not a little-endian ELF64 binary: {abi}/{install_as}")
            machine = int.from_bytes(data[18:20], "little")
            expected_machine = 183 if abi == "arm64-v8a" else 62
            if machine != expected_machine:
                raise ValueError(f"PRoot ELF architecture mismatch: {abi}/{install_as}")

            destination = output_dir / install_as
            fd, temp_name = tempfile.mkstemp(prefix=install_as + ".", suffix=".part", dir=output_dir)
            try:
                with os.fdopen(fd, "wb") as output:
                    output.write(data)
                    output.flush()
                    os.fsync(output.fileno())
                os.replace(temp_name, destination)
            finally:
                if os.path.exists(temp_name):
                    os.unlink(temp_name)
        if names != ALLOWED_INSTALL_NAMES:
            raise ValueError(f"Incomplete PRoot assets for {abi}")
        print(f"Verified official PRoot libraries for {abi}")


if __name__ == "__main__":
    main()
