import json
import math
import uuid

from flask import Blueprint, Response, abort, flash, g, jsonify, redirect, render_template, request, url_for

from common import (can_manage, campus_id, check_scope, db, digest, field, now, one, operation,
                    private_status, remember, require, rows, staff_role, token, version)
from documents import floor_page, is_pdf, plan_document


maps = Blueprint("maps", __name__)
KINDS = {"Landmark", "FireExit", "FireAssembly", "EarthquakeAssembly", "FloodShelter"}
OPEN = ("Suggested", "Pending")
# A request returned for corrections stays editable so its submitter can fix and resubmit it.
EDITABLE = OPEN + ("Changes requested",)


def log(pid, decision, note=""):
    db().execute("INSERT INTO plan_reviews(plan,decision,note,staff,created) VALUES(?,?,?,?,?)",
                 (pid, decision, note, g.staff["id"] if g.staff else None, now()))


def catalog(campus=None):
    sql = """SELECT p.id,p.campus,p.building,p.floor,i.name AS school FROM plans p
             JOIN institutions i ON i.id=p.campus WHERE p.status='Approved'"""
    if campus is not None:
        return rows(sql + " AND p.campus=? ORDER BY p.building,p.floor", (campus,))
    return rows(sql + " ORDER BY i.name,p.building,p.floor")


def plan_info(pid):
    record = require("""SELECT p.sequence,p.id,p.receipt,p.campus,p.building,p.floor,p.page,p.graph,p.status,p.note,
                        p.version,i.name AS school FROM plans p JOIN institutions i ON i.id=p.campus WHERE p.id=?""", (pid,))
    if record["status"] != "Approved" and not (can_manage(record["campus"]) or private_status(record["receipt"])):
        abort(404)
    return record


def valid_graph(value, original):
    def number(n, low, high):
        if type(n) not in (int, float) or not math.isfinite(n) or not low <= n <= high:
            raise ValueError("A map coordinate or scale is outside its valid range.")
        return n

    def point(p):
        return {"x": number(p["x"], 0, original["width"]), "y": number(p["y"], 0, original["height"])}

    try:
        places, corridors = value["places"], value["corridors"]
        if not isinstance(places, list) or len(places) > 100 or not isinstance(corridors, list) or len(corridors) > 1000:
            raise ValueError("A floor supports 100 markers and 1,000 links.")
        result = {k: original[k] for k in ("width", "height")}
        result["places"], result["corridors"] = [], []
        ids, walkable, links = set(), set(), set()
        for p in places:
            key, label, kind = p["id"], p["name"], p.get("kind", "Landmark")
            if type(key) is not int or not 0 < key < 1000000 or key in ids or kind not in KINDS or not isinstance(label, str) or not 0 < len(label.strip()) <= 80:
                raise ValueError("Each marker needs a unique ID, a name, and a valid symbol.")
            ids.add(key)
            if kind == "Landmark":
                walkable.add(key)
            result["places"].append(dict(id=key, name=label.strip(), point=point(p["point"]), kind=kind))
        for edge in corridors:
            a, b = edge["a"], edge["b"]
            if type(a) is not int or type(b) is not int or a not in walkable or b not in walkable or a == b:
                raise ValueError("Connect two different walking landmarks.")
            links.add(tuple(sorted((a, b))))
        result["corridors"] = [dict(a=a,b=b) for a,b in sorted(links)]
        if value.get("alignment") is not None:
            a = value["alignment"]
            alignment = dict(origin=point(a["origin"]), pixelsPerMetre=number(a["pixelsPerMetre"], .00001, 100000),
                             northAngle=number(a["northAngle"], -4*math.pi, 4*math.pi))
            if a.get("gpsOrigin") is not None:
                geo = a["gpsOrigin"]
                alignment["gpsOrigin"] = dict(latitude=number(geo["latitude"], -90, 90), longitude=number(geo["longitude"], -180, 180))
            result["alignment"] = alignment
        return result
    except (TypeError, KeyError, AttributeError) as exc:
        raise ValueError("The map editor submitted an invalid drawing.") from exc


def map_pin(campus):
    pid = field("plan", required=False)
    if not pid:
        return None, None, None
    p = require("SELECT campus,graph FROM plans WHERE id=? AND status='Approved'", (pid,))
    if campus != p["campus"]:
        raise ValueError("Select a published floor at this institution.")
    graph = json.loads(p["graph"])
    try:
        x, y = float(field("x")), float(field("y"))
    except ValueError:
        raise ValueError("Tap the selected floor to place your pin.") from None
    if not (0 <= x <= graph["width"] and 0 <= y <= graph["height"]):
        raise ValueError("Choose a point inside the drawing.")
    return pid, x, y


@maps.route("/plans", methods=["GET", "POST"])
def library():
    if request.method == "GET":
        return render_template("plans.html", plans=catalog())
    campus, building, floor = campus_id(), field("building", 90), field("floor", 90)
    if g.staff:
        check_scope(campus)
    op = operation()
    old = one("SELECT id,receipt FROM plans WHERE operation=?", (op,))
    if old:
        remember(old["receipt"])
        return redirect(url_for("maps.detail", pid=old["id"]), 303)
    file = request.files.get("pdf")
    if not file:
        raise ValueError("Select a floor plan: a PDF, PNG or JPEG.")
    upload = file.read(12 * 1024 * 1024 + 1)
    data = plan_document(upload)
    page = int(field("page")) if is_pdf(upload) else 1   # a picture is always one page
    image, width, height = floor_page(data, page)
    graph = json.dumps(dict(width=width,height=height,places=[],corridors=[]))
    pid, receipt = uuid.uuid4().hex, token()
    status = "Pending" if g.staff else "Suggested"
    with db():
        added = db().execute("""INSERT OR IGNORE INTO plans(id,operation,receipt,campus,building,floor,page,graph,pdf,image,status,author,created)
                     VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                     (pid,op,receipt,campus,building,floor,page,graph,data,image,status,g.staff["id"] if g.staff else None,now()))
        if added.rowcount:
            log(pid, "Submitted for approval" if g.staff else "Suggested by a visitor")
    saved = require("SELECT id,receipt FROM plans WHERE operation=?", (op,))
    remember(saved["receipt"])
    return redirect(url_for("maps.detail", pid=saved["id"]), 303)


@maps.get("/plans/<pid>")
def detail(pid):
    p = plan_info(pid)
    manage = can_manage(p["campus"])
    history = rows("""SELECT r.decision,r.note,r.created,s.name AS staff_name FROM plan_reviews r
                      LEFT JOIN staff s ON s.id=r.staff WHERE r.plan=? ORDER BY r.id""", (pid,))
    return render_template("plan.html", p=p, editable=manage and p["status"] in EDITABLE, manage=manage,
                           history=history, graph=json.loads(p["graph"]))


@maps.get("/plans/<pid>/drawing.png")
def drawing(pid):
    plan_info(pid)
    return Response(require("SELECT image FROM plans WHERE id=?", (pid,))[0], mimetype="image/png")


@maps.get("/plans/<pid>/blueprint.pdf")
def document(pid):
    plan_info(pid)
    return Response(require("SELECT pdf FROM plans WHERE id=?", (pid,))[0], mimetype="application/pdf")


@maps.post("/plans/<pid>/edit")
@staff_role()
def edit(pid):
    with db():
        db().execute("BEGIN IMMEDIATE")
        p = plan_info(pid)
        check_scope(p["campus"])
        if p["status"] not in EDITABLE:
            abort(409, "Submit a revision to change a published floor.")
        version(p)
        graph = valid_graph(json.loads(field("graph", 150000)), json.loads(p["graph"]))
        db().execute("UPDATE plans SET graph=?,version=version+1 WHERE id=?", (json.dumps(graph), pid))
    flash("Map changes saved.")
    return redirect(url_for("maps.detail", pid=pid),303)


@maps.post("/plans/<pid>/drawing")
@staff_role()
def replace_drawing(pid):
    file = request.files.get("pdf")
    if not file:
        raise ValueError("Select a floor plan: a PDF, PNG or JPEG.")
    upload = file.read(12 * 1024 * 1024 + 1)
    data = plan_document(upload)
    page = int(field("page")) if is_pdf(upload) else 1   # a picture is always one page
    image, width, height = floor_page(data, page)
    with db():
        db().execute("BEGIN IMMEDIATE")
        p = plan_info(pid)
        check_scope(p["campus"])
        if p["status"] not in EDITABLE:
            abort(409, "Submit a revision to change a published floor.")
        version(p)
        old = json.loads(p["graph"])
        if (old["width"], old["height"]) == (width, height):
            graph, note = dict(old), "Drawing replaced; markers kept."
        else:
            # A different page size changes the scale, so keep only markers that still fit and ask for a new alignment.
            places = [m for m in old["places"] if m["point"]["x"] <= width and m["point"]["y"] <= height]
            kept = {m["id"] for m in places}
            corridors = [c for c in old["corridors"] if c["a"] in kept and c["b"] in kept]
            graph = dict(width=width, height=height, places=places, corridors=corridors)
            note = "Drawing replaced; check marker positions and apply the alignment again."
        db().execute("UPDATE plans SET pdf=?,image=?,page=?,graph=?,version=version+1 WHERE id=?",
                     (data, image, page, json.dumps(graph), pid))
        log(pid, "Drawing replaced", "PDF page " + str(page))
    flash(note)
    return redirect(url_for("maps.detail", pid=pid), 303)


@maps.get("/reviews")
@staff_role()
def queue():
    where, args = ("1=1", ()) if g.staff["role"] == "platform" else ("p.campus=?", (g.staff["campus"],))
    q = rows("""SELECT p.id,p.floor,p.building,p.status,i.name school FROM plans p JOIN institutions i ON i.id=p.campus
               WHERE """ + where + " ORDER BY (p.status IN ('Pending','Suggested')) DESC,p.sequence DESC", args)
    return render_template("reviews.html", plans=q)


@maps.post("/reviews/<pid>")
@staff_role()
def review(pid):
    action, note = field("decision"), field("note", 1500, False)
    with db():
        db().execute("BEGIN IMMEDIATE")
        p = plan_info(pid)
        check_scope(p["campus"])
        version(p)
        if p["status"] not in EDITABLE:
            abort(409, "A decision has already been made.")
        if action == "Pending":
            # Staff forward a visitor's suggestion, or resubmit a request after making the requested corrections.
            if p["status"] == "Suggested":
                entry = "Forwarded for approval"
            elif p["status"] == "Changes requested":
                entry = "Resubmitted after corrections"
            else:
                abort(409, "This request is already waiting for a Platform Admin.")
        elif action in ("Approved","Rejected","Changes requested"):
            if g.staff["role"] != "platform":
                abort(403)
            if p["status"] not in OPEN:
                abort(409, "The submitter has not resubmitted this request yet.")
            if action != "Approved" and not note:
                raise ValueError("Give the submitter a reason.")
            entry = action
        else:
            abort(400)
        if action == "Approved":
            slot = (p["campus"],p["building"],p["floor"])
            current = one("SELECT sequence,id FROM plans WHERE campus=? AND building=? AND floor=? AND status='Approved'", slot)
            if current and current["sequence"] > p["sequence"]:
                abort(409, "A newer version of this floor has already been published.")
            db().execute("UPDATE plans SET status='Superseded',version=version+1 WHERE campus=? AND building=? AND floor=? AND status='Approved'",slot)
            if current:
                # Registered equipment follows the floor to its new version; pins outside the new drawing are cleared.
                size = json.loads(p["graph"])
                db().execute("""UPDATE equipment SET plan=?,version=version+1
                                WHERE plan=? AND x BETWEEN 0 AND ? AND y BETWEEN 0 AND ?""",
                             (pid, current["id"], size["width"], size["height"]))
                db().execute("UPDATE equipment SET plan=NULL,x=NULL,y=NULL,version=version+1 WHERE plan=?", (current["id"],))
        db().execute("UPDATE plans SET status=?,note=?,reviewer=?,version=version+1 WHERE id=?", (action,note,g.staff["id"],pid))
        log(pid, entry, note)
    return redirect(url_for("maps.detail",pid=pid),303)


@maps.get("/api/floors/<pid>")
def manifest(pid):
    p = plan_info(pid)
    if p["status"] != "Approved":
        abort(404)
    graph = json.loads(p["graph"])
    assets = rows("SELECT id,name,x,y FROM equipment WHERE plan=? ORDER BY id",(pid,))
    for i, asset in enumerate(assets):
        graph["places"].append(dict(id=-(i+1),kind="Equipment",name=asset["name"],assetId=asset["id"],
                                    point=dict(x=asset["x"],y=asset["y"])))
    graph.update(id=pid,name=" · ".join([p["school"], p["building"], p["floor"]]),
                 building=p["school"] + " · " + p["building"], level=p["floor"],
                 publicationKey=digest(json.dumps([p["campus"],p["building"].casefold(),p["floor"].casefold()])),
                 revisionId=pid)
    return jsonify(graph)


@maps.get("/offline/<pid>")
def offline(pid):
    p = plan_info(pid)
    if p["status"] != "Approved":
        abort(404)
    return render_template("offline.html", p=p)
