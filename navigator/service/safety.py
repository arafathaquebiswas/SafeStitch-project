import json
import uuid
from datetime import timedelta
from html import escape

from flask import Blueprint, Response, abort, current_app, flash, g, redirect, render_template, request, url_for

from common import (can_manage, campus_id, check_scope, db, day, field, local_today, now, one, operation,
                    private_status, remember, require, rows, show_time, staff_role, token, version)
from documents import label_pdf, manual_pdf, paragraphs, pdf_text, photo
from maps import catalog, map_pin


safety = Blueprint("safety", __name__)
STATES = ("Reported","Under review","Repair in progress","Resolved")
URGENCY = ("Routine","Priority","Urgent")
DEFAULT_CHECKLIST = ["Equipment is present at its registered location", "Condition matches the institution's checklist", "Service information is legible"]


def scoped():
    return (None if g.staff["role"] == "platform" else g.staff["campus"])


@safety.route("/track", methods=["GET","POST"])
def track():
    if request.method == "POST":
        ref = field("reference", 100)
        for table, endpoint, key in (("incidents","safety.incident","iid"), ("plans","maps.detail","pid")):
            row = one("SELECT id FROM " + table + " WHERE receipt=?", (ref,))
            if row:
                remember(ref)
                return redirect(url_for(endpoint, **{key:row["id"]}), 303)
        flash("No request matches that reference.")
    return render_template("track.html")


@safety.route("/report", methods=["GET","POST"])
def report():
    if request.method == "GET":
        return render_template("report.html", plans=catalog(), urgencies=URGENCY)
    op = operation()
    existing = one("SELECT id,receipt FROM incidents WHERE operation=?", (op,))
    if existing:
        remember(existing["receipt"])
        return redirect(url_for("safety.incident", iid=existing["id"]),303)
    campus = campus_id()
    pin = map_pin(campus)
    location, description, urgency = field("location",240), field("description",4000), field("urgency")
    if urgency not in URGENCY:
        raise ValueError("Select an urgency.")
    image = photo(request.files.get("photo"))
    iid, ref = uuid.uuid4().hex, token()
    with db():
        result = db().execute("""INSERT OR IGNORE INTO incidents(id,operation,receipt,campus,location,description,urgency,plan,x,y,photo,created)
                                 VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""", (iid,op,ref,campus,location,description,urgency,*pin,image,now()))
        if result.rowcount:
            db().execute("INSERT INTO events(incident,status,note,created) VALUES(?,'Reported','Report received.',?)", (iid,now()))
    saved = require("SELECT id,receipt FROM incidents WHERE operation=?", (op,))
    remember(saved["receipt"])
    return redirect(url_for("safety.incident", iid=saved["id"]),303)


def issue_info(iid):
    item = require("""SELECT id,receipt,campus,location,description,urgency,plan,x,y,photo IS NOT NULL AS has_photo,
                      status,assignee,due,created,source,version FROM incidents WHERE id=?""",(iid,))
    if not (can_manage(item["campus"]) or private_status(item["receipt"])):
        abort(404)
    return item


@safety.get("/incidents/<iid>")
def incident(iid):
    item = issue_info(iid)
    events = rows("SELECT id,status,note,created,photo IS NOT NULL AS has_photo FROM events WHERE incident=? ORDER BY id",(iid,))
    return render_template("incident.html", item=item, events=events, states=STATES,
                           manageable=can_manage(item["campus"]), urgencies=URGENCY)


@safety.get("/incidents/<iid>/report-reference.pdf")
def reference_receipt(iid):
    """A small PDF the reporter can save or share, so the private reference survives a reinstall."""
    item = issue_info(iid)
    school = require("SELECT name FROM institutions WHERE id=?", (item["campus"],))["name"]
    data = pdf_text("Incident report reference", [
        ("Private reference", item["receipt"]), ("Institution", school), ("Location", item["location"]),
        ("Reported (Bangladesh time)", show_time(item["created"])), ("Status when saved", item["status"]),
        ("Campus service", current_app.config["PUBLIC_URL"]),
    ], "<h2>Check progress later</h2><p>Open the campus service, choose Track a request and enter the private reference. "
       "Keep this file private: anyone who has the reference can see the report and its photos.</p>")
    response = Response(data, mimetype="application/pdf")
    response.headers["Content-Disposition"] = 'attachment; filename="report-reference.pdf"'
    return response


@safety.get("/incidents/<iid>/photo/<int:event>")
def incident_photo(iid,event):
    issue_info(iid)
    record = (one("SELECT photo FROM incidents WHERE id=?",(iid,)) if event==0 else
              one("SELECT photo FROM events WHERE id=? AND incident=?",(event,iid)))
    if not record or not record[0]:
        abort(404)
    return Response(record[0], mimetype="image/jpeg")


@safety.get("/incidents/<iid>/drawing.png")
def incident_drawing(iid):
    item = issue_info(iid)
    image = require("SELECT image FROM plans WHERE id=?", (item["plan"],))
    return Response(image[0], mimetype="image/png")


@safety.post("/incidents/<iid>/update")
@staff_role()
def update_incident(iid):
    check_scope(issue_info(iid)["campus"])
    target, note = field("status"), field("note",4000)
    assignee, due, urgency = field("assignee",120,False), day("due"), field("urgency")
    if target not in STATES or urgency not in URGENCY:
        raise ValueError("Choose a listed status and urgency.")
    image = photo(request.files.get("photo"))
    with db():
        db().execute("BEGIN IMMEDIATE")
        item = issue_info(iid)
        version(item)
        db().execute("""UPDATE incidents SET status=?,assignee=?,due=?,urgency=?,version=version+1 WHERE id=?""",
                     (target,assignee,due,urgency,iid))
        db().execute("INSERT INTO events(incident,status,note,photo,staff,created) VALUES(?,?,?,?,?,?)",
                     (iid,target,note,image,g.staff["id"],now()))
    return redirect(url_for("safety.incident",iid=iid),303)


def get_asset(aid):
    return require("SELECT e.*,i.name AS school FROM equipment e JOIN institutions i ON i.id=e.campus WHERE e.id=?", (aid,))


@safety.get("/equipment")
def equipment():
    items = rows("""SELECT e.id,e.name,e.code,e.location,e.campus,i.name AS school FROM equipment e
                    JOIN institutions i ON i.id=e.campus ORDER BY i.name,e.code""")
    return render_template("equipment.html", items=items)


@safety.route("/equipment/new", methods=["GET","POST"])
@safety.route("/equipment/<aid>/edit", methods=["GET","POST"])
@staff_role()
def asset_form(aid=None):
    item = get_asset(aid) if aid else None
    if item:
        check_scope(item["campus"])
    if request.method == "GET":
        return render_template("asset_form.html", a=item, plans=catalog(scoped()),
                               questions=json.loads(item["checklist"]) if item else DEFAULT_CHECKLIST)
    campus = item["campus"] if item else campus_id()
    check_scope(campus)
    pin = map_pin(campus)
    name, code, location = field("name",100), field("code",70), field("location",240)
    purchased, expiry, service = day("purchased",True), day("expiry"), day("service")
    if expiry and expiry < purchased:
        raise ValueError("The expiry date must be on or after the purchase date.")
    manual = field("manual",24000)
    questions = [v.strip() for v in field("checklist",4500).splitlines() if v.strip()]
    if not 1 <= len(questions) <= 30 or any(len(q)>220 or not q.lstrip("!").strip() for q in questions):
        raise ValueError("Enter 1 to 30 checklist questions of up to 220 characters each.")
    fields = (code,name,location,purchased,expiry,service,manual,json.dumps(questions),*pin)
    with db():
        db().execute("BEGIN IMMEDIATE")
        if item:
            version(get_asset(aid))
            db().execute("""UPDATE equipment SET code=?,name=?,location=?,purchased=?,expiry=?,service=?,manual=?,checklist=?,
                         plan=?,x=?,y=?,version=version+1 WHERE id=?""", (*fields,aid))
        else:
            aid = uuid.uuid4().hex
            db().execute("""INSERT INTO equipment(id,campus,code,name,location,purchased,expiry,service,manual,checklist,plan,x,y)
                             VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""", (aid,campus,*fields))
    return redirect(url_for("safety.asset",aid=aid),303)


@safety.get("/equipment/<aid>")
def asset(aid):
    item = get_asset(aid)
    manage = can_manage(item["campus"])
    history = rows("SELECT id,created,result FROM inspections WHERE asset=? ORDER BY created DESC",(aid,)) if manage else []
    return render_template("asset.html", a=item, manageable=manage, history=history)


@safety.get("/equipment/<aid>/manual.pdf")
def manual(aid):
    item = get_asset(aid)
    return Response(manual_pdf(item,item["school"]), mimetype="application/pdf")


@safety.get("/equipment/<aid>/label.pdf")
def label(aid):
    item = get_asset(aid)
    return Response(label_pdf(item,current_app.config["PUBLIC_URL"]+url_for("safety.manual",aid=aid)), mimetype="application/pdf")


@safety.route("/equipment/<aid>/inspect", methods=["GET","POST"])
@staff_role()
def inspect(aid):
    item = get_asset(aid)
    check_scope(item["campus"])
    questions = json.loads(item["checklist"])
    if request.method=="GET":
        return render_template("inspection.html", a=item, questions=questions)
    op = operation()
    old = one("SELECT id FROM inspections WHERE operation=?",(op,))
    if old:
        return redirect(url_for("safety.inspection_view",sid=old["id"]),303)
    answers, failed = [], []
    for i,q in enumerate(questions):
        answer, note = field("result_"+str(i)), field("note_"+str(i),1200,False)
        if answer not in ("Pass","Fail","N/A") or (answer=="Fail" and not note):
            raise ValueError("Answer each item and describe every failure.")
        answers.append({"question":q.lstrip("!").strip(),"critical":q.startswith("!"),"result":answer,"note":note})
        if answer=="Fail":
            failed.append(answers[-1])
    count = sum(a["result"]!="N/A" for a in answers)
    score = 100*(count-len(failed))//count if count else 100
    result = "Fail" if score<80 or any(f["critical"] for f in failed) else "Pass"
    image = photo(request.files.get("photo"))
    sid, stamp = uuid.uuid4().hex, now()
    with db():
        db().execute("BEGIN IMMEDIATE")
        existing = one("SELECT id FROM inspections WHERE operation=?", (op,))
        if existing:
            return redirect(url_for("safety.inspection_view",sid=existing["id"]),303)
        version(get_asset(aid))
        db().execute("""INSERT INTO inspections(id,operation,asset,inspector,created,name,code,location,answers,score,result,photo)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                     (sid,op,aid,g.staff["id"],stamp,item["name"],item["code"],item["location"],json.dumps(answers),score,result,image))
        for index,f in enumerate(failed):
            iid = uuid.uuid4().hex
            db().execute("""INSERT INTO incidents(id,operation,receipt,campus,location,description,urgency,plan,x,y,created,source)
                         VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                         (iid,sid+str(index),token(),item["campus"],item["location"],f["question"]+"\n"+f["note"],
                          "Urgent" if f["critical"] else "Priority",item["plan"],item["x"],item["y"],stamp,sid))
            db().execute("INSERT INTO events(incident,status,note,staff,created) VALUES(?,'Reported','Created from a failed inspection item.',?,?)",
                         (iid,g.staff["id"],stamp))
    return redirect(url_for("safety.inspection_view",sid=sid),303)


def inspected(sid):
    s = require("""SELECT s.*,e.campus,u.name AS inspector_name FROM inspections s JOIN equipment e ON e.id=s.asset
                   JOIN staff u ON u.id=s.inspector WHERE s.id=?""",(sid,))
    check_scope(s["campus"])
    return s


@safety.get("/inspections/<sid>")
@staff_role()
def inspection_view(sid):
    record = inspected(sid)
    return render_template("inspection_result.html", s=record, answers=json.loads(record["answers"]),
                           tasks=rows("SELECT id,description,status FROM incidents WHERE source=?",(sid,)))


@safety.get("/inspections/<sid>/report.pdf")
@staff_role()
def inspection_pdf(sid):
    s = inspected(sid)
    body = "<h2>Checklist findings</h2>"
    for a in json.loads(s["answers"]):
        body += "<p><b>"+escape(a["result"])+"</b> &nbsp; "+escape(a["question"])+"</p>"+paragraphs(a["note"])
    data = pdf_text("Equipment inspection", [("Equipment",s["name"]),("Equipment ID",s["code"]),("Location",s["location"]),
                    ("Inspector",s["inspector_name"]),("Recorded (Bangladesh time)",show_time(s["created"])),("Result",s["result"]+" · "+str(s["score"])+"%")],
                    body,s["photo"])
    return Response(data,mimetype="application/pdf")


@safety.get("/dashboard")
@staff_role()
def dashboard():
    campus = scoped()
    query = request.args.get("q","").strip().lower()[:120]
    issues = rows("""SELECT id,description,location,status,due,urgency,assignee FROM incidents
                  WHERE (? IS NULL OR campus=?) ORDER BY created DESC,rowid DESC""", (campus,campus))
    checks = rows("""SELECT s.id,s.name,s.code,s.result,s.created FROM inspections s JOIN equipment e ON e.id=s.asset
                  WHERE (? IS NULL OR e.campus=?) ORDER BY s.created DESC,s.rowid DESC""",(campus,campus))
    today = local_today()
    expiries = rows("""SELECT id,code,name,expiry FROM equipment WHERE expiry<>'' AND expiry<=?
                       AND (? IS NULL OR campus=?) ORDER BY expiry""", ((today+timedelta(days=30)).isoformat(),campus,campus))
    active = [i for i in issues if i["status"]!="Resolved"]
    late = sorted((i for i in active if i["due"] and i["due"]<today.isoformat()), key=lambda i: i["due"])
    def matches(row):
        return any(query in str(value).lower() for value in row)
    return render_template("dashboard.html", open_count=len(active), overdue=len(late), overdue_items=late, check_count=len(checks),
                           expiries=expiries, issues=filter(matches,issues), checks=filter(matches,checks), q=query)
