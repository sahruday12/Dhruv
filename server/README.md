> **Older server, kept for reference.** The app now uses the Spring Boot server in `../proxy`, which reads `.env` from this
> folder. See the main README to set up Dhruv.

# Dhruv server (Phase 3)

FastAPI + SQLite. Turns what you say or type into a validated task action with Google Gemini, and keeps a
synced copy of your tasks (last write wins, with a conflict log). The Gemini key lives only in `server/.env`.

## Setup (Windows, from this folder)

```powershell
python -m venv .venv
.venv\Scripts\python -m pip install -r requirements.txt
copy .env.example .env   # then fill DHRUV_TOKEN and GEMINI_API_KEY
```

## Run

```powershell
.venv\Scripts\python -m uvicorn dhruv_server.main:default_app --factory --host 127.0.0.1 --port 8787
```

Phone over USB (no Wi-Fi setup needed): `adb reverse tcp:8787 tcp:8787`, then in the app's Setup screen
use server `http://127.0.0.1:8787` and the `DHRUV_TOKEN` value.

## Endpoints (all but /health need `Authorization: Bearer <DHRUV_TOKEN>`)

| Method | Path | Purpose |
|---|---|---|
| GET | /health | Liveness and whether Gemini is configured |
| POST | /parse | `{text, device_tz, local_iso, origin_tz}` → `{kind: action, action}` or `{kind: clarify, question}` |
| POST | /sync | `{device_id, cursor, changes[]}` → `{cursor, changes[], conflicts}`; last write wins on `updated_utc` |
| GET | /conflicts | Conflict log, newest first |

## Tests

```powershell
.venv\Scripts\python -m pytest -q tests
```
