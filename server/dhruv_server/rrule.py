"""The same RRULE subset the app accepts (app/.../time/Rrule.kt), so the server never proposes a rule the app rejects.

FREQ=DAILY|WEEKLY|MONTHLY, INTERVAL=n (1..366), BYDAY=MO,...,SU (WEEKLY only), UNTIL=YYYYMMDD, WKST=MO.
"""

from __future__ import annotations

import datetime as dt

DAY_CODES = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"]
DAY_NAMES = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]


class RruleError(ValueError):
    pass


def canonical(text: str | None) -> str | None:
    """Validates and returns the canonical form (same field order as the app), or None for one-off."""
    body = (text or "").strip()
    if body.upper().startswith("RRULE:"):
        body = body[6:].strip()
    if not body:
        return None
    freq = None
    interval = 1
    by_day: set[str] = set()
    until: dt.date | None = None
    for part in filter(None, (p.strip() for p in body.split(";"))):
        if "=" not in part:
            raise RruleError(f'Bad RRULE part "{part}"')
        key, value = (s.strip().upper() for s in part.split("=", 1))
        if key == "FREQ":
            if value not in ("DAILY", "WEEKLY", "MONTHLY"):
                raise RruleError(f"FREQ={value} isn't supported (use DAILY, WEEKLY or MONTHLY)")
            freq = value
        elif key == "INTERVAL":
            if not value.isdigit():
                raise RruleError(f'Bad INTERVAL "{value}"')
            interval = int(value)
        elif key == "BYDAY":
            days = [d.strip() for d in value.split(",")]
            bad = [d for d in days if d not in DAY_CODES]
            if bad:
                raise RruleError(f'Bad BYDAY "{bad[0]}"')
            by_day = set(days)
        elif key == "UNTIL":
            try:
                until = dt.datetime.strptime(value[:8], "%Y%m%d").date()
            except ValueError as e:
                raise RruleError(f'Bad UNTIL "{value}"') from e
        elif key == "WKST":
            if value != "MO":
                raise RruleError("Only WKST=MO is supported")
        else:
            raise RruleError(f"{key} isn't supported in Dhruv's RRULE subset")
    if freq is None:
        raise RruleError("RRULE needs FREQ")
    if not 1 <= interval <= 366:
        raise RruleError("INTERVAL must be between 1 and 366")
    if by_day and freq != "WEEKLY":
        raise RruleError("BYDAY is only supported with FREQ=WEEKLY")
    out = f"FREQ={freq}"
    if interval != 1:
        out += f";INTERVAL={interval}"
    if by_day:
        out += ";BYDAY=" + ",".join(d for d in DAY_CODES if d in by_day)
    if until:
        out += f";UNTIL={until:%Y%m%d}"
    return out


def describe(rule: str | None) -> str:
    """Short English description used on the confirmation card."""
    if not rule:
        return "once"
    parts = dict(p.split("=", 1) for p in rule.split(";"))
    n = int(parts.get("INTERVAL", "1"))
    days = parts.get("BYDAY", "").split(",") if "BYDAY" in parts else []
    freq = parts["FREQ"]
    if freq == "DAILY":
        text = "every day" if n == 1 else f"every {n} days"
    elif freq == "WEEKLY":
        if days == ["MO", "TU", "WE", "TH", "FR"] and n == 1:
            text = "every weekday"
        else:
            names = ", ".join(DAY_NAMES[DAY_CODES.index(d)] for d in days) if days else "week"
            text = (f"every {names}" if n == 1 else f"every {n} weeks on {names}") if days else (
                "every week" if n == 1 else f"every {n} weeks")
    else:
        text = "every month" if n == 1 else f"every {n} months"
    if "UNTIL" in parts:
        u = dt.datetime.strptime(parts["UNTIL"], "%Y%m%d").date()
        text += f" until {u:%a %d %b %Y}"
    return text
