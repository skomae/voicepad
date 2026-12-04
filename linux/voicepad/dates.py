"""Dates in the notes list: a relative "3 h ago" on each note, and an absolute
day divider between the days.

Both read from the local clock at call time, so a list left open for a while
re-derives its labels on the next refresh.
"""

import time


def absolute(ms: int) -> str:
    """'Today 14:03' for today, otherwise 'Wed 26 Nov 2026, 14:03'."""
    t = time.localtime(ms / 1000)
    now = time.localtime()
    if t.tm_yday == now.tm_yday and t.tm_year == now.tm_year:
        return time.strftime("Today %H:%M", t)
    return time.strftime("%a %d %b %Y, %H:%M", t)


def relative(ms: int) -> str:
    """How long ago, in words: 'Just now', '5 min ago', '3 h ago', '2 d ago',
    '3 wk ago'. Anything older than a month gets its date instead."""
    seconds = max(0.0, time.time() - ms / 1000)
    if seconds < 45:
        return "Just now"
    minutes = seconds / 60
    if minutes < 60:
        return f"{max(1, int(minutes))} min ago"
    hours = minutes / 60
    if hours < 24:
        return f"{int(hours)} h ago"
    days = hours / 24
    if days < 7:
        return f"{int(days)} d ago"
    if days < 30:
        return f"{int(days / 7)} wk ago"
    t = time.localtime(ms / 1000)
    return f"{t.tm_mday} {time.strftime('%b', t)} {t.tm_year}"


def day_label(ms: int) -> str:
    """The divider above a day's notes: 'Today', 'Yesterday', 'Wednesday 26
    November', or with the year when it isn't this one."""
    t = time.localtime(ms / 1000)
    now = time.localtime()
    midnight = time.mktime((t.tm_year, t.tm_mon, t.tm_mday, 0, 0, 0, 0, 0, -1))
    today = time.mktime((now.tm_year, now.tm_mon, now.tm_mday, 0, 0, 0, 0, 0, -1))
    days = round((today - midnight) / 86400)
    if days <= 0:
        return "Today"
    if days == 1:
        return "Yesterday"
    label = f"{time.strftime('%A', t)} {t.tm_mday} {time.strftime('%B', t)}"
    return label if t.tm_year == now.tm_year else f"{label} {t.tm_year}"
