"""Security gate command for dependency vulnerability checks."""

from __future__ import annotations

import os
import subprocess


def test() -> None:
    """Run Snyk dependency scan and propagate exit status."""
    executable = "snyk.cmd" if os.name == "nt" else "snyk"
    result = subprocess.run([executable, "test"])
    raise SystemExit(result.returncode)
