"""Staff sign-in.

Normal users never need an account. Staff (Institution Administrators and Platform Admins) sign in with a username
and password. A new staff member chooses them once, with the one-time invitation a Platform Admin gives them; a
Platform Admin resets a forgotten password by issuing a new invitation. Signing out ends the session on the server.
"""
import re
import secrets
import time

from flask import Blueprint, abort, current_app, flash, g, make_response, redirect, render_template, request, session, url_for
from werkzeug.security import check_password_hash, generate_password_hash

from common import db, digest, field, one, staff_role, token

accounts = Blueprint("accounts", __name__)

# The cookie keeps its name from device pairing, so a phone paired before sign-in existed stays signed in.
SESSION_COOKIE = "campus_device"
SESSION_SECONDS = 30 * 86400
MAX_FAILURES = 5
LOCK_SECONDS = 15 * 60
USERNAME = re.compile(r"[a-z0-9._-]{3,40}")
# Checked when the username is unknown, so a wrong username takes as long to refuse as a wrong password.
_UNKNOWN_USER_HASH = generate_password_hash(secrets.token_hex(16))


def signed_in_staff():
    value = request.cookies.get(SESSION_COOKIE, "")
    if not value:
        return None
    return one("SELECT s.* FROM sessions x JOIN staff s ON s.id=x.staff WHERE x.token=? AND x.expires>? AND s.revoked=0",
               (digest(value), int(time.time())))


def username_field():
    name = field("username", 40).lower()
    if not USERNAME.fullmatch(name):
        raise ValueError("Choose a username of 3 to 40 letters, numbers, dots, dashes or underscores.")
    return name


def username_free(name, member):
    if one("SELECT id FROM staff WHERE username=? AND id<>?", (name, member)):
        raise ValueError("That username is taken. Choose another.")


def new_password(username):
    # Passwords are not trimmed: every character counts.
    password = request.form.get("password", "")
    if not 10 <= len(password) <= 128:
        raise ValueError("Choose a password of 10 to 128 characters.")
    if password != request.form.get("confirm", ""):
        raise ValueError("The two passwords are different.")
    if password.lower() == username.lower():
        raise ValueError("The password must be different from the username.")
    return generate_password_hash(password)


def start_session(member):
    value = token()
    moment = int(time.time())
    with db():
        db().execute("DELETE FROM sessions WHERE expires<=?", (moment,))
        db().execute("INSERT INTO sessions(token,staff,created,expires) VALUES(?,?,?,?)",
                     (digest(value), member, moment, moment + SESSION_SECONDS))
    session["csrf"] = token()
    response = make_response(redirect(url_for("home"), 303))
    response.set_cookie(SESSION_COOKIE, value, max_age=SESSION_SECONDS, httponly=True,
                        secure=current_app.config["SESSION_COOKIE_SECURE"], samesite="Strict")
    return response


@accounts.route("/signin", methods=["GET", "POST"])
def signin():
    if g.staff:
        return redirect(url_for("home"))
    if request.method == "GET":
        return render_template("signin.html")
    username = request.form.get("username", "").strip().lower()[:40]
    password = request.form.get("password", "")[:128]
    member = one("SELECT * FROM staff WHERE username=? AND revoked=0", (username,)) if username else None
    moment = int(time.time())
    if member and member["locked"] > moment:
        return render_template("signin.html", username=username,
                               error="This account is locked for 15 minutes after too many wrong passwords. Try again later."), 429
    if not member or not member["password"]:
        check_password_hash(_UNKNOWN_USER_HASH, password)
        member = None
    elif not check_password_hash(member["password"], password):
        with db():
            db().execute("UPDATE staff SET failed=CASE WHEN failed+1>=? THEN 0 ELSE failed+1 END,"
                         " locked=CASE WHEN failed+1>=? THEN ? ELSE locked END WHERE id=?",
                         (MAX_FAILURES, MAX_FAILURES, moment + LOCK_SECONDS, member["id"]))
        member = None
    if member is None:
        return render_template("signin.html", username=username,
                               error="Wrong username or password. After 5 wrong tries the account is locked for 15 minutes."), 401
    with db():
        db().execute("UPDATE staff SET failed=0, locked=0 WHERE id=?", (member["id"],))
    return start_session(member["id"])


@accounts.post("/signout")
def signout():
    value = request.cookies.get(SESSION_COOKIE, "")
    if value:
        with db():
            db().execute("DELETE FROM sessions WHERE token=?", (digest(value),))
    session["csrf"] = token()
    flash("You have signed out.")
    response = make_response(redirect(url_for("home"), 303))
    response.delete_cookie(SESSION_COOKIE, httponly=True, secure=current_app.config["SESSION_COOKIE_SECURE"], samesite="Strict")
    return response


@accounts.route("/activate", methods=["GET", "POST"])
def activate():
    if request.method == "GET":
        return render_template("activate.html")
    if g.staff:
        abort(409, "Sign out first to activate another account on this phone.")
    invitation = digest(field("invitation", 100))
    username = username_field()
    password = new_password(username)
    with db():
        member = one("SELECT id FROM staff WHERE invitation=? AND expires>=? AND revoked=0", (invitation, int(time.time())))
        if not member:
            abort(403, "That invitation has expired or already been used. Ask a Platform Admin for a new one.")
        username_free(username, member["id"])
        changed = db().execute("UPDATE staff SET username=?, password=?, invitation=NULL, expires=NULL, failed=0, locked=0"
                               " WHERE id=? AND invitation=?", (username, password, member["id"], invitation)).rowcount
        if changed != 1:
            abort(403, "That invitation has expired or already been used. Ask a Platform Admin for a new one.")
        db().execute("DELETE FROM sessions WHERE staff=?", (member["id"],))
    flash("Your account is ready and you are signed in.")
    return start_session(member["id"])


@accounts.route("/account", methods=["GET", "POST"])
@staff_role()
def account():
    member = g.staff
    if request.method == "POST":
        if member["password"]:
            if not check_password_hash(member["password"], request.form.get("current", "")[:128]):
                raise ValueError("The current password is wrong.")
            username = member["username"]
        else:
            # Signed in on a phone paired before sign-in existed: the person chooses a username now.
            username = username_field()
            username_free(username, member["id"])
        password = new_password(username)
        with db():
            db().execute("UPDATE staff SET username=?, password=? WHERE id=?", (username, password, member["id"]))
            db().execute("DELETE FROM sessions WHERE staff=? AND token<>?",
                         (member["id"], digest(request.cookies.get(SESSION_COOKIE, ""))))
        flash("Password saved. Any other phone signed in to this account was signed out.")
        return redirect(url_for("accounts.account"), 303)
    school = one("SELECT name FROM institutions WHERE id=?", (member["campus"],)) if member["campus"] else None
    return render_template("account.html", school=school["name"] if school else None)
