"""Settings come from environment variables, optionally loaded from server/.env (never committed)."""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path

SERVER_DIR = Path(__file__).resolve().parent.parent


def load_dotenv(path: Path) -> None:
    """Minimal KEY=VALUE loader. Real environment variables win over the file."""
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip().strip('"').strip("'")
        os.environ.setdefault(key.strip(), value)


def _models() -> list[str]:
    primary = os.environ.get("GEMINI_MODEL", "gemini-3.5-flash-lite").strip()
    fallbacks = os.environ.get("GEMINI_FALLBACK_MODELS", "gemini-3.8-flash")
    models = [primary] + [m.strip() for m in fallbacks.split(",") if m.strip()]
    return list(dict.fromkeys(m for m in models if m))


@dataclass(frozen=True)
class Settings:
    #: Bearer token the app must send. This is Dhruv's own token, not the Gemini key.
    token: str
    #: Gemini API key. Lives only here on the server; the APK never contains it.
    gemini_api_key: str
    #: Model IDs tried in order (GEMINI_MODEL, then GEMINI_FALLBACK_MODELS); configurable because
    #: Google renames models often and individual models get overloaded.
    gemini_models: list[str]
    db_path: Path
    #: Phase 4: every data request must be signed by a registered device key. Only turn off for debugging.
    require_signature: bool = True
    #: Allow /devices/register through the public tunnel. Off: register over USB only.
    allow_remote_register: bool = False

    @staticmethod
    def from_env() -> "Settings":
        load_dotenv(SERVER_DIR / ".env")
        token = os.environ.get("DHRUV_TOKEN", "").strip()
        if len(token) < 24:
            raise RuntimeError("Set DHRUV_TOKEN (at least 24 characters) in server/.env before starting the server.")
        return Settings(
            token=token,
            gemini_api_key=os.environ.get("GEMINI_API_KEY", "").strip(),
            gemini_models=_models(),
            db_path=Path(os.environ.get("DHRUV_DB", str(SERVER_DIR / "dhruv.sqlite3"))),
            require_signature=os.environ.get("DHRUV_REQUIRE_SIGNATURE", "1").strip() not in ("0", "false", "no"),
            allow_remote_register=os.environ.get("DHRUV_ALLOW_REMOTE_REGISTER", "0").strip() in ("1", "true", "yes"),
        )
