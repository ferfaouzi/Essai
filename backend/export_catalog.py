"""Writes the style catalog used by the app's standalone mode (android/app/src/main/assets/catalog.json)."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from app.styles import LANGUAGE_PROMPT_NAMES, catalog  # noqa: E402

out = Path(__file__).parent.parent / "android/app/src/main/assets/catalog.json"
data = catalog() | {"language_prompt_names": LANGUAGE_PROMPT_NAMES}
out.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
print(f"wrote {out}")
