import hashlib
import io
import json
import re
import secrets
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from threading import Barrier, Thread

import pymupdf
from PIL import Image

from campus import app_for, initialize_head


def example_pdf():
    with pymupdf.open() as d:
        p = d.new_page(width=400,height=240)
        p.draw_rect(pymupdf.Rect(12,12,388,228));p.draw_line((180,12),(180,120))
        d.new_page(width=240,height=400)
        return d.tobytes()


def example_photo():
    out=io.BytesIO()
    Image.new("RGB",(60,40),"teal").save(out,"JPEG")
    return out.getvalue()


class CampusWorkflows(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path=str(Path(self.tmp.name)/"service.sqlite")
        invitation=initialize_head(self.path,"Campus owner","North Campus")
        self.app=app_for(self.path,"http://localhost:8766")
        self.app.testing=True
        self.n=0
        self.password=secrets.token_urlsafe(12)
        self.head,self.student,self.facilities,self.other,self.peer=[self.app.test_client() for _ in range(5)]
        self.pair(self.head,invitation,"head.admin")
        self.post(self.head,"/staff",action="campus",name="South Campus")
        self.pair(self.facilities,self.invite(self.head,"Facilities","institution",1),"facilities")
        self.pair(self.peer,self.invite(self.head,"Deputy","platform"),"deputy")
        self.pair(self.other,self.invite(self.peer,"South facilities","institution",2),"south.facilities")

    def post(self,client,path,**fields):
        client.get("/")
        with client.session_transaction() as s:
            csrf=s["csrf"]
        self.n+=1
        return client.post(path,data={"csrf":csrf,"request_id":str(self.n),**fields})

    def activate(self,client,code,username,password=None):
        password=password or self.password
        return self.post(client,"/activate",invitation=code,username=username,password=password,confirm=password)

    def pair(self,client,code,username=None):
        self.n+=1
        self.assertEqual(self.activate(client,code,username or "staff"+str(self.n)).status_code,303)

    def sign_in(self,client,username,password=None):
        return self.post(client,"/signin",username=username,password=password or self.password)

    def invite(self,client,name,role,campus=None):
        response=self.post(client,"/staff",name=name,action=role,campus=campus or "")
        self.assertEqual(response.status_code,200,response.data)
        return re.search(rb"<code data-invite>([^<]+)",response.data)[1].decode()

    def submit_plan(self,client,page=1):
        return self.post(client,"/plans",campus="1",building="Teaching block",floor="Ground",page=str(page),
                         pdf=(io.BytesIO(example_pdf()),"drawing.pdf"))

    def plan_graph(self,client,path):
        return json.loads(re.search(rb'<script id="floor-data" type="application/json">([^<]+)',client.get(path).data)[1])

    def published(self,page=1):
        r=self.submit_plan(self.facilities,page)
        self.assertEqual(r.status_code,303,r.data)
        path=r.location
        raw=self.plan_graph(self.facilities,path)
        raw.update(places=[dict(id=i,name="Point "+str(i),kind="Landmark",point=dict(x=x,y=200)) for i,x in [(1,100),(2,500)]],
                   corridors=[dict(a=1,b=2)],alignment=dict(origin=dict(x=100,y=200),pixelsPerMetre=20,northAngle=0))
        self.assertEqual(self.post(self.facilities,path+"/edit",version="1",graph=json.dumps(raw)).status_code,303)
        self.assertEqual(self.post(self.peer,path.replace("plans","reviews"),decision="Approved",version="2").status_code,303)
        return path.split("/")[-1]

    def test_roles_and_head(self):
        with self.assertRaises(ValueError):
            initialize_head(self.path,"Second head","Other")
        code=self.invite(self.peer,"Another admin","platform")
        self.pair(self.app.test_client(),code)
        self.assertEqual(self.activate(self.student,code,"student.try").status_code,403)
        self.assertEqual(self.facilities.get("/staff").status_code,403)
        self.assertEqual(self.student.get("/dashboard").status_code,403)
        self.assertEqual(self.post(self.peer,"/staff/1/revoke").status_code,403)
        self.assertEqual(self.post(self.peer,"/staff",name="Another",action="head").status_code,400)
        with closing(sqlite3.connect(self.path)) as con:
            self.assertEqual(con.execute("SELECT count(*) FROM staff WHERE head=1").fetchone()[0],1)
            staff=con.execute("SELECT id FROM staff WHERE name='Facilities'").fetchone()[0]
        self.assertEqual(self.post(self.peer,"/staff/"+str(staff)+"/revoke").status_code,303)
        self.assertEqual(self.facilities.get("/dashboard").status_code,403)

    def test_sign_in_and_out(self):
        self.assertIn(b"Staff sign in",self.student.get("/").data)
        self.assertIn(b"Campus owner \xc2\xb7 Head Admin",self.head.get("/").data)
        self.assertIn(b"Facilities \xc2\xb7 Institution Administrator",self.facilities.get("/").data)
        self.assertEqual(self.post(self.head,"/signout").status_code,303)
        self.assertEqual(self.head.get("/staff").status_code,403)
        self.assertIn(b"Staff sign in",self.head.get("/").data)
        self.assertEqual(self.sign_in(self.head,"head.admin","wrong-password-1").status_code,401)
        self.assertEqual(self.sign_in(self.head,"nobody.here").status_code,401)
        self.assertEqual(self.sign_in(self.head,"HEAD.ADMIN").status_code,303)
        self.assertEqual(self.head.get("/staff").status_code,200)
        # Signing out on one phone leaves the person signed in on another.
        laptop=self.app.test_client()
        self.assertEqual(self.sign_in(laptop,"head.admin").status_code,303)
        self.post(laptop,"/signout")
        self.assertEqual(laptop.get("/staff").status_code,403)
        self.assertEqual(self.head.get("/staff").status_code,200)
        self.assertEqual(self.app.test_client().get("/device").status_code,302)

    def test_lockout_after_wrong_passwords(self):
        phone=self.app.test_client()
        for _ in range(5):
            self.assertEqual(self.sign_in(phone,"facilities","not-the-password").status_code,401)
        self.assertEqual(self.sign_in(phone,"facilities").status_code,429)
        with closing(sqlite3.connect(self.path)) as con, con:
            con.execute("UPDATE staff SET locked=0 WHERE username='facilities'")
        self.assertEqual(self.sign_in(phone,"facilities").status_code,303)

    def test_activation_rules(self):
        code=self.invite(self.head,"New admin","platform")
        phone=self.app.test_client()
        self.assertEqual(self.activate(phone,code,"x").status_code,400)
        self.assertEqual(self.activate(phone,code,"new.admin","short").status_code,400)
        self.assertEqual(self.post(phone,"/activate",invitation=code,username="new.admin",password=self.password,
                                   confirm=self.password+"x").status_code,400)
        self.assertEqual(self.activate(phone,code,"new.admin","new.admin").status_code,400)
        self.assertEqual(self.activate(phone,code,"Deputy").status_code,400)
        self.assertEqual(self.activate(phone,code,"new.admin").status_code,303)
        self.assertEqual(self.activate(self.app.test_client(),code,"other.name").status_code,403)
        with closing(sqlite3.connect(self.path)) as con:
            stored=con.execute("SELECT password FROM staff WHERE username='new.admin'").fetchone()[0]
        self.assertNotIn(self.password,stored)

    def test_reset_revoke_and_password_change(self):
        with closing(sqlite3.connect(self.path)) as con:
            person=str(con.execute("SELECT id FROM staff WHERE username='facilities'").fetchone()[0])
        r=self.post(self.peer,"/staff/"+person+"/reset")
        self.assertEqual(r.status_code,200)
        code=re.search(rb"<code data-invite>([^<]+)",r.data)[1].decode()
        self.assertEqual(self.facilities.get("/dashboard").status_code,403)
        self.assertEqual(self.sign_in(self.app.test_client(),"facilities").status_code,401)
        fresh=self.password+"-new"
        self.assertEqual(self.activate(self.facilities,code,"facilities",fresh).status_code,303)
        self.assertEqual(self.facilities.get("/dashboard").status_code,200)
        # A new password signs the person out on their other phones.
        tablet=self.app.test_client()
        self.assertEqual(self.sign_in(tablet,"facilities",fresh).status_code,303)
        self.assertEqual(self.post(self.facilities,"/account",current="wrong-password",password=self.password,
                                   confirm=self.password).status_code,400)
        self.assertEqual(self.post(self.facilities,"/account",current=fresh,password=self.password,
                                   confirm=self.password).status_code,303)
        self.assertEqual(tablet.get("/dashboard").status_code,403)
        self.assertEqual(self.facilities.get("/dashboard").status_code,200)
        self.assertEqual(self.post(self.peer,"/staff/1/reset").status_code,403)
        self.assertEqual(self.post(self.facilities,"/staff/"+person+"/reset").status_code,403)
        self.assertEqual(self.post(self.peer,"/staff/"+person+"/revoke").status_code,303)
        self.assertEqual(self.facilities.get("/dashboard").status_code,403)
        self.assertEqual(self.sign_in(self.app.test_client(),"facilities").status_code,401)

    def test_head_recovery_and_upgraded_phones(self):
        code=initialize_head(self.path,"","",recover=True)
        self.assertEqual(self.head.get("/staff").status_code,403)
        self.assertEqual(self.sign_in(self.app.test_client(),"head.admin").status_code,401)
        self.assertEqual(self.activate(self.head,code,"head.admin",self.password+"-2").status_code,303)
        self.assertEqual(self.head.get("/staff").status_code,200)
        # A phone authorized before staff sign-in existed stays signed in after the upgrade.
        secret=secrets.token_urlsafe(24)
        with closing(sqlite3.connect(self.path)) as con, con:
            con.execute("INSERT INTO staff(name,role,campus,credential) VALUES('Old phone','institution',1,?)",
                        (hashlib.sha256(secret.encode()).hexdigest(),))
        app_for(self.path,"http://localhost:8766")
        old=self.app.test_client()
        old.set_cookie("campus_device",secret)
        self.assertEqual(old.get("/dashboard").status_code,200)
        self.assertIn(b"Choose your username and password",old.get("/account").data)
        self.assertEqual(self.post(old,"/account",username="old.phone",password=self.password,confirm=self.password).status_code,303)
        self.assertEqual(self.sign_in(self.app.test_client(),"old.phone").status_code,303)

    def test_moderation_and_versions(self):
        r=self.submit_plan(self.student)
        path=r.location;self.assertIn(b"Suggested",self.student.get(path).data)
        self.assertEqual(self.app.test_client().get(path+"/blueprint.pdf").status_code,404)
        self.assertEqual(self.other.get(path).status_code,404)
        self.assertNotIn(b"Teaching block",self.student.get("/plans").data)
        review=path.replace("plans","reviews")
        self.assertEqual(self.post(self.facilities,review,decision="Approved",version="1").status_code,403)
        self.assertEqual(self.post(self.student,review,decision="Approved",version="1").status_code,403)
        self.assertEqual(self.post(self.facilities,review,decision="Pending",version="1").status_code,303)
        self.assertEqual(self.post(self.head,review,decision="Approved",version="1").status_code,409)
        self.assertEqual(self.post(self.head,review,decision="Changes requested",note="Please clarify the page.",version="2").status_code,303)
        self.assertIn(b"Please clarify the page",self.student.get(path).data)
        self.assertEqual(self.submit_plan(self.facilities,page=3).status_code,400)
        old=self.published()
        data=self.student.get("/api/floors/"+old).json
        self.assertEqual(len(data["corridors"]),1)
        self.assertEqual(data["width"],1600)
        self.assertEqual(self.student.get("/plans/"+old+"/drawing.png").mimetype,"image/png")
        new=self.published()
        self.assertNotEqual(old,new)
        self.assertEqual(self.app.test_client().get("/api/floors/"+old).status_code,404)
        self.assertEqual(self.student.get("/api/floors/"+new).json["publicationKey"],data["publicationKey"])

    def test_photo_and_repair_receipt(self):
        pid=self.published()
        data=dict(campus=1,location="Level 1, desk",description="Light cover is loose",urgency="Priority",plan=pid,x="100",y="200",request_id="same-report")
        first=self.post(self.student,"/report",photo=(io.BytesIO(example_photo()),"before.jpg"),**data)
        self.assertEqual(first.status_code,303,first.data)
        path=first.location
        self.assertEqual(self.post(self.student,"/report",**data).location,path)
        reporter=self.app.test_client()
        self.assertEqual(reporter.get(path).status_code,404)
        receipt=re.search(rb"<code data-reference>([^<]+)",self.student.get(path).data)[1].decode()
        self.assertEqual(self.post(reporter,"/track",reference=receipt).location,path)
        self.assertEqual(reporter.get(path+"/photo/0").mimetype,"image/jpeg")
        self.assertEqual(self.other.get(path).status_code,404)
        for version,status in enumerate(("Under review","Repair in progress","Resolved"),1):
            update=dict(version=str(version),status=status,note="Update "+str(version),urgency="Priority",assignee="Facilities team",due="2027-01-15")
            result=self.post(self.facilities,path+"/update",photo=(io.BytesIO(example_photo()),"after.jpg"),**update)
            self.assertEqual(result.status_code,303,result.data)
        self.assertIn(b"Resolved",reporter.get(path).data)
        self.assertIn(b"Facilities team",reporter.get(path).data)
        self.assertIn(b"Light cover is loose",self.facilities.get("/dashboard").data)

    def test_equipment_label_manual_and_inspection(self):
        pid=self.published()
        data=dict(campus=1,code="LT-1",name="Test inspection light",location="Reception",purchased="2025-01-12",
                  expiry="2028-02-15",service="",manual="First authored line.\nSecond authored line.",checklist="Housing labelled\n!Mount secure",plan=pid,x=100,y=200)
        self.assertEqual(self.post(self.student,"/equipment/new",**data).status_code,403)
        self.assertEqual(self.post(self.other,"/equipment/new",**data).status_code,403)
        request=self.post(self.facilities,"/equipment/new",**data)
        self.assertEqual(request.status_code,303,request.data)
        asset=request.location
        self.assertIn(b"First authored line",self.student.get(asset).data)
        manual=asset+"/manual.pdf"
        def pdf_text(content):
            with pymupdf.open(stream=content,filetype="pdf") as d:
                return " ".join(p.get_text() for p in d)
        for expected in ("12 Jan 2025","15 Feb 2028","Second authored line"):
            self.assertIn(expected,pdf_text(self.student.get(manual).data))
        label=self.student.get(asset+"/label.pdf").data
        self.assertIn("LT-1",pdf_text(label))
        published=self.student.get("/api/floors/"+pid).json
        self.assertEqual(published["places"][-1]["assetId"],asset.split("/")[-1])
        data.update(manual="Revised text for this asset.",version="1")
        self.assertEqual(self.post(self.facilities,asset+"/edit",**data).status_code,303)
        self.assertIn("Revised text",pdf_text(self.student.get(manual).data))
        answers=dict(version="2",result_0="Pass",note_0="",result_1="Fail",note_1="Bracket loose",request_id="same-inspection")
        report=self.post(self.facilities,asset+"/inspect",photo=(io.BytesIO(example_photo()),"evidence.jpg"),**answers)
        self.assertEqual(report.status_code,303,report.data)
        self.assertEqual(self.post(self.facilities,asset+"/inspect",**answers).location,report.location)
        self.assertIn(b"Fail",self.facilities.get(report.location).data)
        self.assertIn("Bracket loose",pdf_text(self.facilities.get(report.location+"/report.pdf").data))
        self.assertEqual(self.other.get(report.location+"/report.pdf").status_code,403)
        self.assertIn(b"Bracket loose",self.facilities.get("/dashboard").data)
        with closing(sqlite3.connect(self.path)) as con:
            self.assertEqual(con.execute("SELECT count(*) FROM incidents WHERE source IS NOT NULL").fetchone()[0],1)

    def test_changes_requested_then_resubmitted(self):
        path=self.submit_plan(self.facilities).location
        review=path.replace("plans","reviews")
        self.assertEqual(self.post(self.peer,review,decision="Changes requested",note="Mark the stairs.",version="1").status_code,303)
        # Platform Admins wait for the resubmission; visitors and other institutions cannot act on the request.
        self.assertEqual(self.post(self.head,review,decision="Approved",version="2").status_code,409)
        self.assertEqual(self.post(self.student,review,decision="Pending",version="2").status_code,403)
        self.assertEqual(self.post(self.other,review,decision="Pending",version="2").status_code,404)
        raw=self.plan_graph(self.facilities,path)
        raw.update(places=[dict(id=1,name="Stairs",kind="Landmark",point=dict(x=100,y=200)),
                           dict(id=2,name="Far corner",kind="Landmark",point=dict(x=1500,y=300))],corridors=[dict(a=1,b=2)])
        self.assertEqual(self.post(self.facilities,path+"/edit",version="2",graph=json.dumps(raw)).status_code,303)
        # Page 2 is portrait (960 x 1600), so the marker at x=1500 no longer fits and its corridor goes with it.
        replaced=self.post(self.facilities,path+"/drawing",version="3",page="2",pdf=(io.BytesIO(example_pdf()),"fixed.pdf"))
        self.assertEqual(replaced.status_code,303,replaced.data)
        graph=self.plan_graph(self.facilities,path)
        self.assertEqual((graph["width"],graph["height"]),(960,1600))
        self.assertEqual([p["name"] for p in graph["places"]],["Stairs"])
        self.assertEqual(graph["corridors"],[])
        self.assertEqual(self.post(self.facilities,review,decision="Pending",note="Stairs marked.",version="4").status_code,303)
        self.assertEqual(self.post(self.peer,review,decision="Approved",version="5").status_code,303)
        staff_view=self.facilities.get(path).data
        for entry in (b"Submitted for approval",b"Changes requested",b"Mark the stairs.",b"Drawing replaced",
                      b"Resubmitted after corrections",b"Stairs marked.",b"Approved",b"Deputy"):
            self.assertIn(entry,staff_view)
        public_view=self.student.get(path).data
        self.assertIn(b"Resubmitted after corrections",public_view)
        self.assertNotIn(b"Deputy",public_view)

    def test_equipment_follows_new_floor_version(self):
        old=self.published()
        data=dict(campus=1,code="EX-7",name="Corridor extinguisher",location="Corridor",purchased="2025-03-01",expiry="",
                  service="",manual="Pull the pin.",checklist="Pressure in green",plan=old,x=100,y=200)
        near=self.post(self.facilities,"/equipment/new",**data).location.split("/")[-1]
        far=self.post(self.facilities,"/equipment/new",**dict(data,code="EX-8",x=1500,y=900)).location.split("/")[-1]
        new=self.published(page=2)
        floor=self.student.get("/api/floors/"+new).json
        self.assertEqual((floor["building"],floor["level"]),("North Campus · Teaching block","Ground"))
        pinned=[p.get("assetId") for p in floor["places"]]
        self.assertIn(near,pinned)
        self.assertNotIn(far,pinned)
        with closing(sqlite3.connect(self.path)) as con:
            self.assertEqual(dict(con.execute("SELECT code,plan FROM equipment").fetchall()),{"EX-7":new,"EX-8":None})

    def test_overdue_repairs_on_dashboard(self):
        path=self.post(self.student,"/report",campus=1,location="Stair B",description="Handrail loose",urgency="Urgent").location
        update=dict(version="1",status="Repair in progress",note="Contractor booked",urgency="Urgent",assignee="Estates",due="2026-01-01")
        self.assertEqual(self.post(self.facilities,path+"/update",**update).status_code,303)
        def overdue():
            return self.facilities.get("/dashboard").data.decode().split("<h2>Overdue repairs</h2>")[1].split("<h2>")[0]
        self.assertIn("Stair B",overdue())
        self.assertIn("Due 1 Jan 2026 · Estates",overdue())
        self.assertEqual(self.post(self.facilities,path+"/update",**dict(update,version="2",status="Resolved",note="Fixed")).status_code,303)
        self.assertIn("No repairs are past their deadline.",overdue())

    def test_times_display_in_bangladesh_time(self):
        from common import show_date, show_time
        # 18:30 UTC is 00:30 the next day in Dhaka (UTC+6).
        self.assertEqual(show_time("2026-12-01T18:30:00+00:00"),"2 Dec 2026, 12:30 AM")
        self.assertEqual(show_time("2026-12-01T06:05:00+00:00"),"1 Dec 2026, 12:05 PM")
        self.assertEqual(show_date("2027-01-15"),"15 Jan 2027")
        self.assertEqual(show_date(""),"")
        path=self.post(self.student,"/report",campus=1,location="Gate",description="Light out",urgency="Routine").location
        with closing(sqlite3.connect(self.path)) as con, con:
            con.execute("UPDATE events SET created='2026-12-01T18:30:00+00:00'")
        page=self.student.get(path).data.decode()
        self.assertIn('<time datetime="2026-12-01T18:30:00+00:00">2 Dec 2026, 12:30 AM</time>',page)
        self.assertIn("Bangladesh time",page)

    def test_overdue_uses_the_bangladesh_date(self):
        import common, safety
        from datetime import date
        path=self.post(self.student,"/report",campus=1,location="Lab",description="Leak",urgency="Urgent").location
        update=dict(version="1",status="Repair in progress",note="Plumber booked",urgency="Urgent",assignee="Estates",due="2026-12-01")
        self.assertEqual(self.post(self.facilities,path+"/update",**update).status_code,303)
        original=safety.local_today
        try:
            safety.local_today=lambda: date(2026,12,1)   # still the due date in Dhaka
            self.assertNotIn("Lab · Repair in progress",self.facilities.get("/dashboard").data.decode().split("<h2>Overdue repairs</h2>")[1].split("<h2>")[0])
            safety.local_today=lambda: date(2026,12,2)   # past midnight in Dhaka
            self.assertIn("Lab · Repair in progress",self.facilities.get("/dashboard").data.decode().split("<h2>Overdue repairs</h2>")[1].split("<h2>")[0])
        finally:
            safety.local_today=original

    def test_reference_can_be_copied_and_saved_privately(self):
        path=self.post(self.student,"/report",campus=1,location="Stair C",description="Exit sign dark",urgency="Priority").location
        page=self.student.get(path).data.decode()
        receipt=re.search(r"<code data-reference>([^<]+)",page)[1]
        self.assertIn("data-copy-reference",page)
        self.assertIn(path+"/report-reference.pdf",page)
        pdf=self.student.get(path+"/report-reference.pdf")
        self.assertEqual(pdf.mimetype,"application/pdf")
        self.assertIn("attachment",pdf.headers["Content-Disposition"])
        with pymupdf.open(stream=pdf.data,filetype="pdf") as d:
            text=" ".join(p.get_text() for p in d)
        for expected in (receipt,"Stair C","Track a request","Bangladesh time"):
            self.assertIn(expected,text)
        self.assertNotIn("Exit sign dark",text)   # the receipt leaves out the report details
        self.assertEqual(self.app.test_client().get(path+"/report-reference.pdf").status_code,404)
        self.assertEqual(self.other.get(path+"/report-reference.pdf").status_code,404)
        self.assertEqual(self.facilities.get(path+"/report-reference.pdf").status_code,200)

    def test_evacuation_plan_picture_becomes_a_floor(self):
        out=io.BytesIO(); Image.new("RGBA",(300,200),(0,0,0,0)).save(out,"PNG")   # transparent background
        r=self.post(self.facilities,"/plans",campus="1",building="Annex",floor="Ground",page="3",
                    pdf=(io.BytesIO(out.getvalue()),"evacuation.png"))
        self.assertEqual(r.status_code,303,r.data)   # the page number is ignored for a picture
        graph=self.plan_graph(self.facilities,r.location)
        self.assertEqual(graph["width"],1600)
        self.assertLessEqual(abs(graph["height"]-1067),1)
        original=self.facilities.get(r.location+"/blueprint.pdf")
        self.assertEqual(original.mimetype,"application/pdf")
        self.assertTrue(original.data.startswith(b"%PDF"))
        drawing=Image.open(io.BytesIO(self.facilities.get(r.location+"/drawing.png").data)).convert("RGB")
        self.assertEqual(drawing.getpixel((10,10)),(255,255,255))   # transparency becomes white paper
        jpg=io.BytesIO(); Image.new("RGB",(200,300),"white").save(jpg,"JPEG")
        self.assertEqual(self.post(self.facilities,"/plans",campus="1",building="Annex",floor="First",page="1",
                                   pdf=(io.BytesIO(jpg.getvalue()),"plan.jpg")).status_code,303)
        self.assertEqual(self.post(self.facilities,"/plans",campus="1",building="Annex",floor="Roof",page="1",
                                   pdf=(io.BytesIO(b"GIF89a not supported"),"plan.gif")).status_code,400)

    def test_racing_head_initialization(self):
        path=str(Path(self.tmp.name)/"race.sqlite")
        from campus import database
        database(path)
        gate=Barrier(2);created=[]
        def create():
            gate.wait()
            try: initialize_head(path,"Owner","Campus");created.append(True)
            except ValueError: created.append(False)
        workers=[Thread(target=create),Thread(target=create)]
        for worker in workers: worker.start()
        for worker in workers: worker.join()
        self.assertEqual(sorted(created),[False,True])


if __name__=="__main__":
    unittest.main()
