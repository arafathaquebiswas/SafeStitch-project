import hashlib
import secrets
import sqlite3
from datetime import date, datetime, timedelta, timezone
from functools import wraps

from flask import abort, current_app, g, request, session

# Timestamps are stored in UTC; people read them in Bangladesh time (UTC+6, no daylight saving).
try:
    from zoneinfo import ZoneInfo
    LOCAL_ZONE = ZoneInfo("Asia/Dhaka")
except (ImportError, KeyError):  # No time zone database installed (for example Windows without tzdata).
    LOCAL_ZONE = timezone(timedelta(hours=6), "Asia/Dhaka")


def db():
    if "db" not in g:
        g.db = sqlite3.connect(current_app.config["DATABASE"], timeout=12)
        g.db.row_factory = sqlite3.Row
        g.db.execute("PRAGMA foreign_keys=ON")
    return g.db


def one(sql, params=()):
    return db().execute(sql, params).fetchone()


def rows(sql, params=()):
    return db().execute(sql, params).fetchall()


def require(sql, params=()):
    result = one(sql, params)
    if result is None:
        abort(404)
    return result


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def token():
    return secrets.token_urlsafe(24)


def now():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def local_today():
    """Today's date in Bangladesh, used for deadlines and expiry dates."""
    return datetime.now(LOCAL_ZONE).date()


def show_date(value):
    """'2027-01-15' -> '15 Jan 2027'. Other values (blank, 'Not specified') are returned unchanged."""
    try:
        day_value = date.fromisoformat(str(value))
    except ValueError:
        return value
    return str(day_value.day) + " " + day_value.strftime("%b %Y")


def show_time(value):
    """A stored UTC timestamp -> '1 Dec 2026, 6:26 PM' in Bangladesh time."""
    try:
        moment = datetime.fromisoformat(str(value))
    except ValueError:
        return value
    if moment.tzinfo is None:
        moment = moment.replace(tzinfo=timezone.utc)
    local = moment.astimezone(LOCAL_ZONE)
    clock = str(local.hour % 12 or 12) + local.strftime(":%M ") + ("AM" if local.hour < 12 else "PM")
    return show_date(local.date().isoformat()) + ", " + clock


def field(key, limit=150, required=True):
    value = request.form.get(key, "").strip()
    if (required and not value) or len(value) > limit:
        raise ValueError("Check the value for " + key.replace("_", " ") + ".")
    return value


def day(key, required=False):
    value = field(key, 10, required)
    if value and date.fromisoformat(value).isoformat() != value:
        raise ValueError("Enter a date in YYYY-MM-DD format.")
    return value


def operation():
    return digest(session["csrf"] + "|" + field("request_id", 100))


def staff_role(role=None):
    def decorator(func):
        @wraps(func)
        def protected(*args, **kwargs):
            if not g.staff or (role and g.staff["role"] != role):
                abort(403)
            return func(*args, **kwargs)
        return protected
    return decorator


def can_manage(campus):
    return bool(g.staff and (g.staff["role"] == "platform" or g.staff["campus"] == campus))


def check_scope(campus):
    if not can_manage(campus):
        abort(403)


def campus_id():
    try:
        campus = int(field("campus"))
    except ValueError:
        raise ValueError("Choose an institution.") from None
    require("SELECT id FROM institutions WHERE id=?", (campus,))
    return campus


def institutions(scoped=False):
    if scoped and g.staff and g.staff["role"] == "institution":
        return rows("SELECT * FROM institutions WHERE id=?", (g.staff["campus"],))
    return rows("SELECT * FROM institutions ORDER BY name")


def private_status(receipt):
    authorized = session.get("receipts", [])
    return receipt in authorized


def remember(receipt):
    values = [r for r in session.get("receipts", []) if r != receipt]
    session["receipts"] = (values + [receipt])[-12:]


def version(row):
    if str(row["version"]) != request.form.get("version"):
        abort(409, "This record changed. Reopen it to use the latest version.")
