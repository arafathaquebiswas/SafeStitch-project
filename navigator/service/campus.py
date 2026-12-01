import argparse
import os
import secrets
import sqlite3
import time
from contextlib import closing
from pathlib import Path
from urllib.parse import urlsplit

from flask import Flask, abort, flash, g, make_response, redirect, render_template, request, session, url_for
from werkzeug.exceptions import HTTPException

from common import (campus_id, db, digest, field, institutions, one, operation, require, rows, show_date, show_time,
                    staff_role, token)
from maps import maps
from safety import safety


def database(path):
    Path(path).parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    connection = sqlite3.connect(path, timeout=12)
    try:
        os.chmod(path, 0o600)
        connection.executescript(Path(__file__).with_name("schema.sql").read_text())
        connection.execute("PRAGMA journal_mode=WAL")
        with connection:
            connection.execute("INSERT OR IGNORE INTO config VALUES ('session',?)", (secrets.token_hex(40),))
        return connection.execute("SELECT value FROM config WHERE name='session'").fetchone()[0]
    finally:
        connection.close()


def initialize_head(path, name, institution, recover=False):
    database(path)
    invitation = token()
    with closing(sqlite3.connect(path, timeout=12)) as connection, connection as con:
        con.execute("BEGIN IMMEDIATE")
        head = con.execute("SELECT id FROM staff WHERE head=1").fetchone()
        expiry = int(time.time()) + 86400
        if recover:
            if not head:
                raise ValueError("Initialize the Head Admin first.")
            con.execute("UPDATE staff SET invitation=?,expires=?,credential=NULL WHERE id=?",
                        (digest(invitation), expiry, head[0]))
        else:
            if head:
                raise ValueError("This service already has a Head Admin.")
            con.execute("INSERT INTO institutions(name) VALUES(?)", (institution,))
            con.execute("INSERT INTO staff(name,role,head,invitation,expires) VALUES(?,'platform',1,?,?)",
                        (name, digest(invitation), expiry))
    return invitation


def app_for(path, public_url):
    parsed = urlsplit(public_url)
    if parsed.scheme not in ("https", "http") or not parsed.hostname or parsed.username or parsed.password or parsed.path not in ("", "/") or parsed.query or parsed.fragment:
        raise ValueError("Public URL must be an HTTP(S) origin.")
    if parsed.scheme == "http" and parsed.hostname not in ("localhost", "127.0.0.1", "10.0.2.2", "::1"):
        raise ValueError("Use HTTPS for a shared installation.")
    app = Flask(__name__)
    app.config.update(DATABASE=str(path), PUBLIC_URL=public_url.rstrip("/"), SECRET_KEY=database(path),
                      SESSION_COOKIE_NAME="campus_visit", SESSION_COOKIE_HTTPONLY=True,
                      SESSION_COOKIE_SECURE=parsed.scheme == "https", SESSION_COOKIE_SAMESITE="Strict",
                      MAX_CONTENT_LENGTH=16 * 1024 * 1024)
    app.register_blueprint(maps)
    app.register_blueprint(safety)
    app.add_template_filter(show_time, "local_time")
    app.add_template_filter(show_date, "local_date")

    @app.teardown_appcontext
    def close_db(_):
        connection = g.pop("db", None)
        if connection:
            connection.close()

    @app.before_request
    def identify():
        credential = request.cookies.get("campus_device", "")
        g.staff = one("SELECT * FROM staff WHERE credential=? AND revoked=0", (digest(credential),)) if credential else None
        if "csrf" not in session:
            session["csrf"] = token()
        if request.method == "POST" and not secrets.compare_digest(request.form.get("csrf", "").encode(), session["csrf"].encode()):
            abort(403, "Reopen the form and submit it from this device.")

    @app.after_request
    def headers(response):
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["Content-Security-Policy"] = "default-src 'self'; img-src 'self' data:; script-src 'self'; style-src 'self'; object-src 'none'; frame-ancestors 'none'; form-action 'self'; base-uri 'none'"
        response.headers["Cache-Control"] = "no-store"
        return response

    @app.context_processor
    def values():
        return {"new_id": token, "campuses": institutions, "roles": {"platform":"Platform Admin", "institution":"Institution Administrator"}}

    @app.errorhandler(ValueError)
    def validation(error):
        return render_template("error.html", message=str(error)), 400

    @app.errorhandler(sqlite3.IntegrityError)
    def conflict(_):
        return render_template("error.html", message="That record already exists or was updated. Reopen the list to continue."), 409

    @app.errorhandler(HTTPException)
    def failed(error):
        return render_template("error.html", message=error.description), error.code

    @app.get("/")
    def home():
        return render_template("home.html")

    @app.route("/device", methods=["GET", "POST"])
    def pair():
        if request.method == "GET":
            return render_template("device.html")
        if g.staff:
            abort(409, "This device is already authorized.")
        invitation = digest(field("invitation", 100))
        secret = token()
        with db():
            result = db().execute("UPDATE staff SET credential=?, invitation=NULL, expires=NULL WHERE invitation=? AND expires>=? AND revoked=0",
                                  (digest(secret), invitation, int(time.time())))
            if result.rowcount != 1:
                abort(403, "That invitation has expired or already been used.")
        session["csrf"] = token()
        response = make_response(redirect(url_for("home"), 303))
        response.set_cookie("campus_device", secret, max_age=3600*24*365,
                            httponly=True, secure=app.config["SESSION_COOKIE_SECURE"], samesite="Strict")
        return response

    @app.route("/staff", methods=["GET", "POST"])
    @staff_role("platform")
    def staff():
        code = None
        if request.method == "POST":
            name, action = field("name", 100), field("action")
            with db():
                if action == "campus":
                    db().execute("INSERT INTO institutions(name) VALUES(?)", (name,))
                    return redirect(url_for("staff"), 303)
                if action not in ("platform", "institution"):
                    abort(400)
                campus = campus_id() if action == "institution" else None
                op = operation()
                if one("SELECT id FROM staff WHERE issued_operation=?", (op,)):
                    flash("This invitation was already issued.")
                    return redirect(url_for("staff"), 303)
                code = token()
                db().execute("INSERT INTO staff(name,role,campus,invitation,expires,issued_operation) VALUES(?,?,?,?,?,?)",
                             (name, action, campus, digest(code), int(time.time()) + 86400, op))
        people = rows("SELECT s.*,i.name AS school FROM staff s LEFT JOIN institutions i ON i.id=s.campus ORDER BY head DESC,s.id")
        return render_template("staff.html", people=people, code=code)

    @app.post("/staff/<int:person>/revoke")
    @staff_role("platform")
    def revoke(person):
        member = require("SELECT * FROM staff WHERE id=?", (person,))
        if member["head"] or member["id"] == g.staff["id"]:
            abort(403, "This staff device cannot be revoked here.")
        with db():
            db().execute("UPDATE staff SET revoked=1, invitation=NULL,credential=NULL WHERE id=?", (person,))
        flash("Device authorization revoked.")
        return redirect(url_for("staff"), 303)

    return app


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["init", "recover-head", "serve"])
    parser.add_argument("--db", required=True)
    parser.add_argument("--head-name", default="Head Admin")
    parser.add_argument("--institution", default="Campus")
    parser.add_argument("--invite-file")
    parser.add_argument("--public-url", default="http://10.0.2.2:8766")
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8766)
    args = parser.parse_args()
    if args.command == "serve":
        from waitress import serve
        app = app_for(args.db, args.public_url)
        with app.app_context():
            if not one("SELECT id FROM staff WHERE head=1"):
                parser.error("Run init before starting the shared service.")
        serve(app, host=args.bind, port=args.port, max_request_body_size=17*1024*1024)
    else:
        if not args.invite_file:
            parser.error("Choose a private destination with --invite-file.")
        # Reserve the destination before issuing or replacing the single-use credential.
        try:
            with open(os.open(args.invite_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as f:
                try:
                    f.write(initialize_head(args.db, args.head_name, args.institution, args.command == "recover-head") + "\n")
                except Exception:
                    os.unlink(args.invite_file)
                    raise
        except (ValueError, OSError) as exc:
            parser.error(str(exc))
        print("Head Admin invitation written to the private file. It expires in 24 hours.")


if __name__ == "__main__":
    main()
