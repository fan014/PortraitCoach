import os
import sys
import tempfile
from pathlib import Path

import pytest

HERE = Path(__file__).resolve()
WORKER_DIR = HERE.parents[1]
API_DIR = WORKER_DIR.parent / "api"

for path in (WORKER_DIR, API_DIR):
    if path.exists():
        text = str(path)
        if text not in sys.path:
            sys.path.insert(0, text)


@pytest.fixture
def scratch_dir():
    """A writable directory; the optional env var keeps sandboxed runs local."""
    base = os.environ.get("PORTRAITCOACH_TEST_TMP") or None
    return Path(tempfile.mkdtemp(prefix="pc-test-", dir=base))
