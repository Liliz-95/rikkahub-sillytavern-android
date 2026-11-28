#!/usr/bin/env python3
"""One-time signing setup. Never print or commit the keystore or password."""

import argparse
import base64
from datetime import datetime, timedelta, timezone
import hashlib
import hmac
from pathlib import Path
import re
import secrets

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.serialization import pkcs12
from cryptography.x509.oid import NameOID


def replace_one(text: str, pattern: str, value: str) -> str:
    updated, count = re.subn(pattern, value, text, count=1, flags=re.DOTALL)
    if count != 1:
        raise ValueError(f"Expected one match for {pattern[:40]}")
    return updated


def render_bytes(values: bytes) -> str:
    return "\n".join(
        "    " + ", ".join(f"0x{byte:02X}" for byte in values[index:index + 11]) + ","
        for index in range(0, len(values), 11)
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--repo", type=Path, required=True)
    args = parser.parse_args()
    target = args.output_dir.resolve()
    if any(target.iterdir()) if target.exists() else False:
        raise SystemExit("Signing output directory must be empty; refusing to overwrite a key")
    target.mkdir(parents=True, exist_ok=True)

    password = secrets.token_urlsafe(36)
    key = rsa.generate_private_key(public_exponent=65537, key_size=3072)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Linchuan Android")])
    now = datetime.now(timezone.utc)
    certificate = (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(days=1))
        .not_valid_after(now + timedelta(days=365 * 30))
        .sign(key, hashes.SHA256())
    )
    cert_der = certificate.public_bytes(serialization.Encoding.DER)
    cert_sha = hashlib.sha256(cert_der).hexdigest()
    p12 = pkcs12.serialize_key_and_certificates(
        name=b"linchuan",
        key=key,
        cert=certificate,
        cas=None,
        encryption_algorithm=serialization.BestAvailableEncryption(password.encode()),
    )
    key_path = target / "linchuan-release.p12"
    key_path.write_bytes(p12)
    password_path = target / "linchuan-release-password.txt"
    password_path.write_text(password + "\n", encoding="utf-8")
    (target / "certificate-sha256.txt").write_text(cert_sha + "\n", encoding="utf-8")

    factor = hmac.new(b"hd.plugin.kdf.factor", password.encode(), hashlib.sha256).hexdigest()
    build_path = args.repo / "app/build.gradle.kts"
    build_text = build_path.read_text(encoding="utf-8")
    build_text = replace_one(
        build_text,
        r'(val HD_GUARD_EXPECTED_FACTOR\s*=\s*)"[0-9a-f]{64}"',
        lambda_match_placeholder(factor),
    )
    build_path.write_text(build_text, encoding="utf-8")

    native_path = args.repo / "app/src/main/cpp/hdguard.c"
    native = native_path.read_text(encoding="utf-8")
    blob_match = re.search(r"static const unsigned char BLOB\[\] = \{(.*?)\};", native, re.DOTALL)
    if not blob_match:
        raise ValueError("Missing hdguard BLOB")
    old_blob = bytes(int(value, 16) for value in re.findall(r"0x([0-9A-Fa-f]{2})", blob_match.group(1)))
    offsets = [0, 12, 22, 34, 45, 56, 67]
    lengths = [9, 8, 11, 7, 10, 9, 10]
    if len(old_blob) != 80 or sum(lengths) != 64:
        raise ValueError("Unexpected hdguard layout")
    blob = bytearray(secrets.token_bytes(len(old_blob)))
    position = 0
    for offset, length in zip(offsets, lengths):
        for index in range(length):
            blob[offset + index] = ord(factor[position]) ^ 0x5A
            position += 1
    prefix = cert_sha[:16].encode("ascii")
    expected = bytes(
        prefix[index] ^ blob[(index * 7 + 3) % len(blob)] ^ ((index * 31 + 17) & 0xFF)
        for index in range(16)
    )
    native = replace_one(
        native,
        r"static const unsigned char BLOB\[\] = \{.*?\};",
        "static const unsigned char BLOB[] = {\n" + render_bytes(blob) + "\n};",
    )
    native = replace_one(
        native,
        r"static const unsigned char EXPECT_PREFIX\[\] = \{.*?\};",
        "static const unsigned char EXPECT_PREFIX[] = {\n" + render_bytes(expected) + "\n};",
    )
    native_path.write_text(native, encoding="utf-8")

    env = target / "github-secrets.env"
    env.write_text(
        "LINCHUAN_SIGNING_KEYSTORE_B64=" + base64.b64encode(p12).decode("ascii") + "\n"
        "LINCHUAN_SIGNING_PASSWORD=" + password + "\n"
        "LINCHUAN_SIGNING_CERT_SHA256=" + cert_sha + "\n",
        encoding="utf-8",
    )
    print("Portable signing kit created. Certificate SHA-256:", cert_sha)
    print("Keystore:", key_path)
    print("Password file:", password_path)


def lambda_match_placeholder(factor: str) -> str:
    # Keep the build-time factor in source; it is a one-way HMAC of a random password.
    return 'val HD_GUARD_EXPECTED_FACTOR =\n    "' + factor + '"'


if __name__ == "__main__":
    main()
