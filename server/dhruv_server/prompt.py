"""Prompt for turning one utterance into a Dhruv action."""

from __future__ import annotations

import json
import re
from typing import Any

from .schemas import ParseRequest

_WAKE = re.compile(r"^\s*(?:hey|hi|ok|okay)?\s*,?\s*dhruv\b[\s,.:!-]*", re.IGNORECASE)


def strip_wake_phrase(text: str) -> str:
    """'Hey Dhruv, remind me...' -> 'remind me...'. The phrase is handled by the app shortcut, not the model."""
    return _WAKE.sub("", text, count=1).strip() or text.strip()


SYSTEM = """You turn one request to Dhruv, a personal reminder/alarm assistant, into JSON.
Return exactly one object matching the schema. Never invent details the user did not give.

kind:
- "action" when the request is clear enough to act on.
- "clarify" with a short, specific question when it is ambiguous. Ask when: no time is given for a
  reminder ("remind me to call Mom"); the time is vague ("evening", "later", "sometime"); an update or
  delete could match several tasks or none; or the request isn't about reminders at all.

op:
- create: a new reminder. Fill title, time, date, tz_policy, anchor_tz, rrule.
- update: change an existing task. target_uid = the uid from EXISTING TASKS. Fill only fields that change.
- delete: remove an existing task. target_uid from EXISTING TASKS.
- list: show tasks. list_from/list_to (inclusive dates); default today .. today+6 days.

title: short, imperative, sentence case, without the time ("Call Mom", "Take vitamins").

Time zones (IANA IDs only, never offsets):
- fixed_instant: the time belongs to a place or another person, so it must happen at the same moment
  wherever the user travels. Use it when the user names a zone/city ("9 PM IST", "London time"), or the
  task is a call, meeting or appointment with someone else. anchor_tz = the named zone, otherwise ORIGIN_TZ
  (people the user calls usually live there).
- follow_user: personal routines that should follow the user's local clock (wake up, gym, medicine, water,
  sleep). anchor_tz = DEVICE_TZ.
- If the user is away from home (DEVICE_TZ differs from ORIGIN_TZ in offset), the task is fixed_instant
  anchored at ORIGIN_TZ, and they gave a time without saying whose, ask: "9 PM your time or 9 PM <home zone>?"
- date and time are wall-clock values in anchor_tz.

Dates:
- One-off with no date: today if that time is still ahead in anchor_tz, otherwise tomorrow.
- Recurring: date = the first occurrence on or after today.
- Resolve "tomorrow", weekday names, "next Friday" etc. from NOW.

rrule (only this subset; anything else -> clarify):
- FREQ=DAILY | FREQ=WEEKLY | FREQ=MONTHLY, optional INTERVAL=n, BYDAY=MO,TU,WE,TH,FR,SA,SU (WEEKLY only),
  optional UNTIL=YYYYMMDD. No COUNT: convert "for 3 weeks" to UNTIL.
- "every Sunday" -> FREQ=WEEKLY;BYDAY=SU. "weekdays" -> FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR.
  "every day" -> FREQ=DAILY. "every 2 weeks on Monday" -> FREQ=WEEKLY;INTERVAL=2;BYDAY=MO.
  "every month on the 5th" -> FREQ=MONTHLY with date = the next 5th.
- One-off -> null.

escalation_minutes: only if the user says how often to re-ring; otherwise null.
"""


def build_user_message(req: ParseRequest, text: str, tasks: list[dict[str, Any]]) -> str:
    now = req.local_now
    context = {
        "NOW": f"{now:%Y-%m-%dT%H:%M} ({now:%A}) in DEVICE_TZ",
        "DEVICE_TZ": req.device_tz,
        "ORIGIN_TZ": req.origin_tz,
        "EXISTING_TASKS": [
            {
                "uid": t["uid"],
                "title": t.get("title"),
                "local_time": t.get("local_time"),
                "tz_policy": t.get("tz_policy"),
                "anchor_tz": t.get("anchor_tz"),
                "rrule": t.get("rrule"),
            }
            for t in tasks[:100]
        ],
    }
    return f"CONTEXT:\n{json.dumps(context, ensure_ascii=False)}\n\nREQUEST:\n{text}"
