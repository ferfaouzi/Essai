import os
import sys
import tempfile
from pathlib import Path

_tmp = tempfile.mkdtemp()
os.environ.update({
    "ENVIRONMENT": "test",
    "DATABASE_URL": f"sqlite:///{_tmp}/test.db",
    "LOCAL_STORAGE_DIR": f"{_tmp}/media",
    "MUSIC_PROVIDER": "test",
    "JWT_SECRET": "test-secret-that-is-at-least-32-bytes-long",
    "ANTHROPIC_API_KEY": os.environ.get("ANTHROPIC_API_KEY", ""),
    "DAILY_GENERATION_LIMIT": "50",
})
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
