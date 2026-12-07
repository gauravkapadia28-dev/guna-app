#!/usr/bin/env python3
"""Decrypt a file made by the app's "Export my data". For his desktop only.

Needs the ``cryptography`` package (``pip install cryptography``). It is not part
of the engine and never runs on the phone.

Usage: python3 tools/decrypt_export.py <export.gunaexp> <output.personal.json>

The output holds everything in plain text. Keep it out of the repository and out
of synced folders; ``*.personal.*`` is git-ignored as a guard.

File layout: ASCII ``GUNAEXP1``, salt (16 bytes), nonce (12 bytes), then the
AES-256-GCM ciphertext with its tag. The key is PBKDF2-HMAC-SHA256 of the
passphrase (Unicode NFC, UTF-8), 600,000 iterations (ADR-001 §4).
"""

from __future__ import annotations

import argparse
import getpass
import hashlib
import os
import sys
import unicodedata

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAGIC = b"GUNAEXP1"
ITERATIONS = 600_000
SALT_BYTES = 16
NONCE_BYTES = 12
TAG_BYTES = 16


def decrypt(blob: bytes, passphrase: str) -> bytes:
    """The plain bytes of an export. Raises ``ValueError`` if it can't be opened."""
    header = len(MAGIC) + SALT_BYTES + NONCE_BYTES
    if len(blob) < header + TAG_BYTES or not blob.startswith(MAGIC):
        raise ValueError("not a Guna export file")
    salt = blob[len(MAGIC) : len(MAGIC) + SALT_BYTES]
    nonce = blob[len(MAGIC) + SALT_BYTES : header]
    secret = unicodedata.normalize("NFC", passphrase).encode("utf-8")
    key = hashlib.pbkdf2_hmac("sha256", secret, salt, ITERATIONS, dklen=32)
    try:
        return AESGCM(key).decrypt(nonce, blob[header:], None)
    except InvalidTag:
        raise ValueError("wrong passphrase, or the file is damaged") from None


def main(argv: list[str] | None = None) -> int:
    """Ask for the passphrase and write the plain JSON to a new file."""
    parser = argparse.ArgumentParser(description="Decrypt a Guna export.")
    parser.add_argument("export")
    parser.add_argument("output")
    args = parser.parse_args(argv)
    try:
        with open(args.export, "rb") as source:
            plain = decrypt(source.read(), getpass.getpass("Passphrase: "))
        # A new file only, readable by its owner only.
        fd = os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "wb") as target:
            target.write(plain)
    except (OSError, ValueError) as error:
        print(f"decrypt_export: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
