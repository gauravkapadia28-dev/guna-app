import subprocess
import sys
from importlib.metadata import version

import guna_engine


def test_ping() -> None:
    assert guna_engine.ping() == {"engine": guna_engine.__version__, "ok": True}


def test_version_matches_package_metadata() -> None:
    assert guna_engine.__version__ == version("guna_engine")


def test_import_does_not_load_numpy() -> None:
    code = "import sys, guna_engine; sys.exit('numpy' in sys.modules)"
    subprocess.run([sys.executable, "-c", code], check=True)
