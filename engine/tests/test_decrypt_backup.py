"""``tools/decrypt_backup.py`` against the synthetic fixture the Kotlin test reproduces.

``BackupCryptoTest`` asserts that the app's encryption gives these exact bytes for
the same passphrase, salts and nonce, so opening them here opens the app's files.
"""

import importlib.util
from pathlib import Path

import pytest

pytest.importorskip("cryptography")

ROOT = Path(__file__).parents[2]
FIXTURE = ROOT / "app" / "src" / "test" / "resources" / "backup" / "synthetic.gunabak"
PASSPHRASE = "synthetic passphrase é"
PLAIN = b"synthetic database bytes"

spec = importlib.util.spec_from_file_location("decrypt_backup", ROOT / "tools/decrypt_backup.py")
tool = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tool)


def test_decrypts_the_fixture() -> None:
    assert tool.decrypt(FIXTURE.read_bytes(), PASSPHRASE) == PLAIN


@pytest.mark.parametrize("blob", [b"", b"GUNABAK1", b"GUNAEXP1" + bytes(80)])
def test_refuses_other_files(blob: bytes) -> None:
    with pytest.raises(ValueError, match="not a Guna backup"):
        tool.decrypt(blob, PASSPHRASE)


def test_wrong_passphrase_or_damage_fails() -> None:
    blob = FIXTURE.read_bytes()
    for damaged, passphrase in [(blob, "wrong"), (blob[:-1] + bytes([blob[-1] ^ 1]), PASSPHRASE)]:
        with pytest.raises(ValueError, match="wrong passphrase"):
            tool.decrypt(damaged, passphrase)


def test_main_writes_a_new_file_only(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(tool.getpass, "getpass", lambda prompt: PASSPHRASE)
    target = tmp_path / "out.db"

    assert tool.main([str(FIXTURE), str(target)]) == 0
    assert target.read_bytes() == PLAIN
    assert tool.main([str(FIXTURE), str(target)]) == 1
