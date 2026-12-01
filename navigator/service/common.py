import hashlib
import secrets
import sqlite3
from datetime import date, datetime, timezone
from functools import wraps

from flask import abort, current_app, g, request, session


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
