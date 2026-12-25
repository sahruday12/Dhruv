"""Turns Gemini's raw result into a validated action, or a clarification question.

Nothing the model says is trusted: zones, dates, times, RRULEs and target uids are all checked here, and
anything that doesn't hold up becomes a question for the user instead of a wrong task.
"""

from __future__ import annotations

import datetime as dt
import re
from typing import Any
from zoneinfo import ZoneInfo

from . import rrule as rr
from .schemas import ActionOut, LlmResult, ParseRequest, ParseResponse, TaskOut, check_zone

MAX_TITLE = 80


def clarify(question: str, heard: str) -> ParseResponse:
    return ParseResponse(kind="clarify", question=question, heard=heard)


def resolve(llm: LlmResult, req: ParseRequest, heard: str, tasks: list[dict[str, Any]]) -> ParseResponse:
    if llm.kind == "clarify" or llm.op is None:
        q = (llm.question or "").strip() or "Sorry, could you say that again with what and when?"
        return clarify(q, heard)
    active = {t["uid"]: t for t in tasks}
    if llm.op == "create":
        return _create(llm, req, heard)
    if llm.op == "update":
        return _update(llm, req, heard, active)
    if llm.op == "delete":
        target = active.get(llm.target_uid or "")
        if target is None:
            return clarify(_which_task("delete", active), heard)
        return ParseResponse(
            kind="action",
            heard=heard,
            action=ActionOut(
                op="delete", target_uid=target["uid"], target_title=target.get("title"),
                summary=f"Delete “{target.get('title')}”",
            ),
        )
    return _list(llm, req, heard)


def _create(llm: LlmResult, req: ParseRequest, heard: str) -> ParseResponse:
    title = (llm.title or "").strip()[:MAX_TITLE]
    if not title:
        return clarify("What should I remind you about?", heard)
    if not llm.time:
        return clarify(f"What time should I remind you to {title[0].lower() + title[1:]}?", heard)
    question = _whose_time_question(llm, req, heard)
    if question:
        return clarify(question, heard)
    task_or_question = _build_task(
        title=title,
        date=llm.date,
        time=llm.time,
        policy=llm.tz_policy or "follow_user",
        anchor=llm.anchor_tz,
        rule=llm.rrule,
        escalation=llm.escalation_minutes,
        req=req,
    )
    if isinstance(task_or_question, str):
        return clarify(task_or_question, heard)
    return ParseResponse(
        kind="action", heard=heard,
        action=ActionOut(op="create", task=task_or_question, summary="New: " + summarize(task_or_question)),
    )


def _update(llm: LlmResult, req: ParseRequest, heard: str, active: dict[str, dict[str, Any]]) -> ParseResponse:
    target = active.get(llm.target_uid or "")
    if target is None:
        return clarify(_which_task("change", active), heard)
    old_local = _parse_local(target.get("local_time"))
    old_policy = "fixed_instant" if target.get("tz_policy") == "FIXED_INSTANT" else "follow_user"
    policy = llm.tz_policy or old_policy
    task_or_question = _build_task(
        title=(llm.title or target.get("title") or "").strip()[:MAX_TITLE],
        date=llm.date or (old_local.date().isoformat() if old_local else None),
        time=llm.time or (old_local.strftime("%H:%M") if old_local else None),
        policy=policy,
        anchor=llm.anchor_tz or (target.get("anchor_tz") if policy == old_policy else None),
        rule=llm.rrule if llm.rrule is not None else target.get("rrule"),
        escalation=llm.escalation_minutes if llm.escalation_minutes is not None else target.get("escalation_minutes"),
        req=req,
    )
    if isinstance(task_or_question, str):
        return clarify(task_or_question, heard)
    return ParseResponse(
        kind="action", heard=heard,
        action=ActionOut(
            op="update", task=task_or_question, target_uid=target["uid"], target_title=target.get("title"),
            summary=f"Change “{target.get('title')}” to: " + summarize(task_or_question),
        ),
    )


def _list(llm: LlmResult, req: ParseRequest, heard: str) -> ParseResponse:
    today = req.local_now.date()
    start = _parse_date(llm.list_from) or today
    end = _parse_date(llm.list_to) or (start + dt.timedelta(days=6))
    if end < start:
        start, end = end, start
    end = min(end, start + dt.timedelta(days=366))
    label = f"{start:%a %d %b}" if start == end else f"{start:%a %d %b} – {end:%a %d %b}"
    return ParseResponse(
        kind="action", heard=heard,
        action=ActionOut(op="list", list_from=start.isoformat(), list_to=end.isoformat(), summary=f"Tasks for {label}"),
    )


def _build_task(
    *, title: str, date: str | None, time: str | None, policy: str, anchor: str | None,
    rule: str | None, escalation: Any, req: ParseRequest,
) -> TaskOut | str:
    """Returns the task, or a clarification question if something doesn't hold up."""
    if not title:
        return "What should I remind you about?"
    t = _parse_time(time)
    if t is None:
        return f"What time should I remind you to {title[0].lower() + title[1:]}?"
    if policy == "fixed_instant":
        try:
            zone_id = check_zone(anchor or req.origin_tz)
        except ValueError:
            return f"Which time zone is {time} in?"
    else:
        zone_id = req.device_tz
    zone = ZoneInfo(zone_id)
    now_in_zone = req.local_now.replace(tzinfo=ZoneInfo(req.device_tz)).astimezone(zone).replace(tzinfo=None)
    try:
        canonical = rr.canonical(rule)
    except rr.RruleError:
        return "I can repeat reminders daily, weekly (on chosen days) or monthly. How often should this repeat?"

    d = _parse_date(date)
    if d is None:
        if date:
            return "Which day should that be?"
        d = now_in_zone.date()
        if canonical is None and dt.datetime.combine(d, t) <= now_in_zone:
            d += dt.timedelta(days=1)
    local = dt.datetime.combine(d, t)
    if canonical is None and local <= now_in_zone:
        return f"{local:%a %d %b at %I:%M %p} has already passed. Did you mean a later day?"
    if canonical and "UNTIL=" in canonical:
        until = dt.datetime.strptime(canonical.split("UNTIL=")[1][:8], "%Y%m%d").date()
        if until < d:
            return "That repeat ends before it starts. Until when should it repeat?"

    esc = None
    if isinstance(escalation, int) and 0 <= escalation <= 60:
        esc = escalation
    return TaskOut(
        title=title[0].upper() + title[1:],
        local_time=f"{local:%Y-%m-%dT%H:%M}",
        tz_policy="FIXED_INSTANT" if policy == "fixed_instant" else "FOLLOW_USER",
        anchor_tz=zone_id,
        rrule=canonical,
        escalation_minutes=esc,
    )


def summarize(task: TaskOut) -> str:
    local = dt.datetime.fromisoformat(task.local_time)
    zone = ZoneInfo(task.anchor_tz)
    abbr = local.replace(tzinfo=zone).tzname() or task.anchor_tz
    clock = local.strftime("%I:%M %p").lstrip("0")
    if task.rrule:
        when = f"{rr.describe(task.rrule)} at {clock} {abbr}, from {local:%a %d %b}"
    else:
        when = f"{local:%a %d %b} at {clock} {abbr}"
    kind = f"fixed to {task.anchor_tz} time" if task.tz_policy == "FIXED_INSTANT" else "follows your local time"
    return f"“{task.title}” — {when} ({kind})"


_ZONE_WORDS = re.compile(
    r"\b(ist|est|edt|cst|cdt|mst|mdt|pst|pdt|gmt|bst|cet|cest|utc|"
    r"india|indian|kolkata|delhi|mumbai|london|uk|britain|new york|nyc|us|usa|america|"
    r"my time|your time|local|here|home|their time|her time|his time|time there)\b",
    re.IGNORECASE,
)


def _whose_time_question(llm: LlmResult, req: ParseRequest, heard: str) -> str | None:
    """Away from home, "call Mom at 9 PM" is ambiguous: 9 PM where you are, or 9 PM at home?"""
    if llm.tz_policy != "fixed_instant" or not llm.time:
        return None
    anchor = llm.anchor_tz or req.origin_tz
    if anchor == req.device_tz or _ZONE_WORDS.search(heard):
        return None
    try:
        anchor_zone, device_zone = ZoneInfo(anchor), ZoneInfo(req.device_tz)
    except (ValueError, KeyError):
        return None
    now = req.local_now.replace(tzinfo=device_zone)
    if now.utcoffset() == now.astimezone(anchor_zone).utcoffset():
        return None
    t = _parse_time(llm.time)
    clock = t.strftime("%I:%M %p").lstrip("0") if t else llm.time
    here = now.tzname() or req.device_tz
    there = now.astimezone(anchor_zone).tzname() or anchor
    return f"{clock} your time ({here}) or {clock} {there}?"


def _which_task(verb: str, active: dict[str, dict[str, Any]]) -> str:
    if not active:
        return f"You don't have any upcoming tasks to {verb}."
    names = ", ".join(f"“{t.get('title')}”" for t in list(active.values())[:5])
    return f"Which task should I {verb}? You have {names}."


def _parse_time(value: str | None) -> dt.time | None:
    if not value:
        return None
    for fmt in ("%H:%M", "%H:%M:%S"):
        try:
            return dt.datetime.strptime(value.strip(), fmt).time().replace(second=0)
        except ValueError:
            continue
    return None


def _parse_date(value: str | None) -> dt.date | None:
    if not value:
        return None
    try:
        return dt.date.fromisoformat(value.strip()[:10])
    except ValueError:
        return None


def _parse_local(value: Any) -> dt.datetime | None:
    if not isinstance(value, str):
        return None
    try:
        return dt.datetime.fromisoformat(value)
    except ValueError:
        return None
