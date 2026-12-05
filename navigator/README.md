# Campus Navigator

Campus Navigator has two parts:

- **The Android app** (`navigator/src`). It holds an offline, floor-by-floor walking map. It opens with a fictional campus you can explore immediately.
- **The campus safety service** (`navigator/service`). It is a small web service that an institution runs. It holds the approved blueprints, the safety equipment register, inspections and incident reports. The app opens it from **Campus safety and approved maps**.

## Who uses it

| Role | Signs in? | What they do |
|---|---|---|
| Normal user | No. Open the app and use it. | Browse approved floor plans and navigate. Scan equipment QR labels. Report a problem with a photo, a pin on the floor and an urgency, then follow it with the private reference. Suggest a blueprint PDF. |
| Institution Administrator | Yes, with a username and password (**Staff sign in**). | Manage their own institution only. Submit blueprint PDFs for approval and mark them up. Register equipment and write its instructions. Run inspections. Review incident reports, assign repairs and post progress and repair photos. |
| Platform Admin | Yes, the same way. | Add Institution Administrators, other Platform Admins and institutions. Approve, request changes to, or reject blueprint requests. Reset a staff member's sign-in or revoke their access. |

Exactly one Platform Admin is the **Head Admin**. The Head Admin is created on the server by `campus.py init` and nowhere else. The database allows only one, and a Head Admin cannot be revoked, deleted or demoted. Other Platform Admins can add more Platform Admins, but none of them becomes a second Head Admin.

## How requests move

**Blueprints are approved before anyone navigates with them.**

1. An Institution Administrator submits the floor plan for each building and floor: a PDF (choose the page), or a JPG/PNG picture such as a photo or scan of the evacuation plan on the wall. A normal user can also suggest one; the Institution Administrator forwards it.
2. The submitter marks landmarks, corridors, fire exits, assembly points and shelters, and aligns the scale.
3. A Platform Admin approves it, rejects it, or requests changes with a note.
4. After a change request, the submitter edits the markers or replaces the drawing, then chooses **Resubmit for approval**.
5. Once approved, the floor appears under **Floor plans** and the app can save it for offline use. A newer approved version replaces the old one. Registered equipment moves to the new version, unless its pin falls outside the new drawing.

Each request keeps a history of who submitted, forwarded, reviewed and resubmitted it. Normal users see the decisions and notes, but not staff names.

**Incident reports go straight to the Institution Administrator.** For example, a student photographs a broken emergency light and pins it to the sixth floor. The Institution Administrator moves it through **Reported → Under review → Repair in progress → Resolved**. They set a responsible person and a deadline and attach a repair photo. The student checks the outcome under **Track a request** with their reference. The report page has **Copy reference** and **Save or share as PDF**, so the reference can be kept outside the app (notes, email, Files) and still works after the app is reinstalled. Anyone with the reference can see the report, so it should be shared only with people the reporter trusts. A failed inspection item opens a repair the same way.

## Run the campus service

```bash
cd navigator/service
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt

# Once: create the database, the first institution and the Head Admin.
.venv/bin/python campus.py init --db instance/campus.sqlite \
    --head-name "Head Admin's name" --institution "Institution name" --invite-file ~/head-invite.txt

# Start the service.
.venv/bin/python campus.py serve --db instance/campus.sqlite \
    --public-url https://campus.example.edu --bind 127.0.0.1 --port 8766
```

- `init` writes a one-time Head Admin invitation to a new private file (mode 600). The invitation expires in 24 hours. If the Head Admin's phone is lost, `campus.py recover-head --db … --invite-file …` issues a new invitation.
- `--public-url` is the address phones use. It is printed in every equipment QR label, so choose it before printing labels. Shared installations must use HTTPS; plain http is accepted only for `localhost`, `127.0.0.1` and the emulator address `10.0.2.2`.
- The defaults (`http://10.0.2.2:8766`, port 8766) suit the Android emulator on the same Mac.
- `instance/` and `.venv/` are git-ignored. Back up the database file. It holds the blueprints and photos.
- Times are stored in UTC and shown in Bangladesh time (Asia/Dhaka, UTC+6), for example "1 Dec 2026, 6:26 PM". Deadlines and expiry warnings use the date in Bangladesh.

**Staff sign-in.** Staff open **Campus safety, maps and staff sign-in** in the app and choose **Staff sign in**. The header then shows their name and role (Head Admin, Platform Admin or Institution Administrator) and a **Sign out** button; signing out ends the session on the server.

- **Add a staff member.** A Platform Admin opens **Staff**, enters the person's name and role (and institution, for an Institution Administrator), and gets a one-time invitation code valid for 24 hours. The new staff member chooses **Activate with an invitation**, enters the code and chooses a username and a password of at least 10 characters. They are signed in, and from then on they sign in with that username and password on any phone.
- **The Head Admin** activates the same way with the invitation that `campus.py init` writes to the private file.
- **Forgotten password.** A Platform Admin chooses **Reset sign-in** on the Staff page. The old password and every session stop working, and a new invitation lets the person choose a new password. The Head Admin uses `campus.py recover-head` instead.
- **Change password** under **My account** (tap your name in the header). Other phones signed in to the account are signed out.
- **Revoke access** signs the person out everywhere and stops them signing in. It cannot be undone; invite them again if needed.
- After 5 wrong passwords an account is locked for 15 minutes. A session lasts 30 days. Passwords are stored only as salted scrypt hashes.
- A phone authorized with an invitation before sign-in existed stays signed in after the upgrade. Under **My account** its owner chooses a username and password, so they can sign in again after signing out.

## Make a floor navigable

1. Choose **Import plan**, select a photo, image, or PDF, and give the floor a name and, optionally, a building. For a multi-page PDF, select the page to import. A flat, evenly lit overhead drawing gives the best results.
2. In **Edit paths**, tap to place names at destinations, corridor turns and junctions. Tap an existing pin to edit or remove it.
3. Choose **Suggest links from drawing**. The app looks for straight, unobstructed lines between nearby landmarks. A label or shadow can obscure a corridor, and open paper can resemble walkable space. Inspect the dashed proposals. Tap two endpoints to omit a proposal, then choose **Accept shown links**. **Link places** lets you add or remove a connection manually.
4. In **Navigate**, choose a start and destination. The app draws the shortest connected walking path along the accepted segments. Use **Building** and **Floor** to switch maps. Routes are calculated within the selected floor.

Approved floors from the campus service are marked up on the service, so the app shows them read-only. Pinch to zoom and drag to pan on any floor.

With a calibrated floor and a position on the route, **Navigate** shows your next landmark and the estimated distance left to your destination. When a phone fix is too broad, the app displays its accuracy and lets you confirm your location at a landmark.

## In an emergency

On any floor with a fire exit, the red **Emergency: show my nearest fire exit** button above the map turns on location. The red line is drawn only when the app has a position it can use and a route it can check against the plan. Otherwise the screen says **Safe route unavailable** and gives the reason. It never draws a straight line across the drawing instead.

- **A known position.** Tap **I'm at …** at a landmark (and optionally **Estimate as I walk**), or use a phone fix of ±10 m or better on a floor aligned to geographic coordinates. A broader fix still shows the dot but is not used for a route.
- **Joined to a marked corridor.** The position must be within 3 m of a marked corridor. The straight stretch to that corridor must not cross a wall on the drawing; dark lines on the floor image count as walls.
- **Along marked corridors only.** From there the route follows the corridors the administrator marked. Corridors that are not connected to each other give no route.
- **Exits joined to the corridors.** An exit, assembly point or shelter is reached by a final straight stretch of at most 5 m from a corridor. That stretch must not cross a wall on the drawing. The 0.75 m around the marker is not checked, because the marker sits on the door frame. Exits that fail this are listed in red in **Navigate** and in **Edit paths**, and no route ends there. Place a landmark at each exit door and link it to the corridor. **Edit paths** also lists marked links that cross a dark line on the drawing, so they can be checked.

While someone has a usable position, the line and the distance update as they move, and the route switches to another exit when that one becomes closer. A blue card above the map gives directions, for example "In 14 m, turn right towards Fire Exit 2". It has a large arrow that points the way to walk (using the phone's compass) and a beam on the dot showing where the phone faces. After a missed turn the card says "You left the route" and shows the new way from where the person is. Within 3 m of the destination (2 m with the walking estimate) it says "You have reached …".

**What it does not do.** The route follows the plan as drawn and marked. It has not been checked on site. The app knows nothing about fire, smoke, crowds, locked or blocked doors, or closed areas. A corridor can only be closed by removing it from the plan; there is no "closed" or "restricted" marking. Walls are read from the drawing, not from the building:
- Text, furniture and dark room colours can count as walls. The app then refuses a route rather than guessing.
- Walls drawn in very pale colours are not seen.

The emergency screen says this every time. **Campus Navigator has not been validated for real emergency use.** Use it only as a guide alongside exit signs, alarms and instructions from staff, never instead of them.

## Show your position

- **Live phone location.** Select **Use phone location** and grant foreground location access. The app displays coordinates and horizontal accuracy as Android provides fixes. To show the dot on your floor, use **Edit paths → Align scale and north → Geographic coordinates** with two widely separated landmarks of known latitude and longitude. Select the physical floor yourself. Indoors a phone fix hardly changes over a few metres, so the dot starts at the first precise fix and then moves with your steps, in the direction the top of the phone points. Each new fix pulls the dot back only when it has left that fix's shaded accuracy circle. To go back, turn around and walk: a step counter cannot tell a step backwards from a step forwards. Turning the phone on the spot only turns the arrow.
- **Indoor walking estimate.** Align the map using those coordinates or the measured straight-line distance and magnetic bearing between two landmarks. In **Navigate**, select your actual starting landmark and tap **I’m at…**. Set your approximate metres per step, then select **Estimate as I walk**. Hold the phone flat with the top pointing forward. The app counts steps with the phone's step sensor, or with the accelerometer on phones that have none (or when physical activity access is off), and reads the heading from the compass sensors. While you walk along a marked corridor the estimate stays on that corridor; turning into a room leaves it. The screen stays on during a walk or live location, because a screen time-out would pause it. Confirm another known point to correct drift.
- **Safety symbols.** Add a fire exit, fire assembly point, earthquake assembly point, or flood shelter using the designation on the current campus safety plan. Registered equipment appears on approved floors too. Fire exits, assembly points and shelters can be chosen under **To**. The route follows the marked corridors and finishes with a straight stretch of at most 5 m to the marker, which must not cross a wall on the drawing and which the app points out. A marker further from every corridor gets no route, so place a landmark at each exit door and link it.

Imported drawings, map alignment and reviewed corridors are saved in the app’s private storage. Live positions stay in memory. Location and motion listeners run while the app is in the foreground.

## Where each feature lives

| # | Feature | Where |
|---|---|---|
| 1 | Administrator management, institution permissions, one Head Admin | Service: **Staff** page; `campus.py`, `schema.sql` |
| 2 | Blueprint submission, review and publication, with a history for each request | Service: **Floor plans**, **Plan reviews**; `maps.py` |
| 3 | Offline floor library: building and floor selection, zoom, pan | App: `MainActivity.kt`, `FloorStore.kt`, `FloorCanvas.kt` |
| 4 | Blueprint-to-map editor: landmarks, corridors, calibration | App **Edit paths**; service plan page (`static/campus.js`) |
| 5 | Live location and walking estimate from a confirmed landmark | App: `Positioning.kt` |
| 6 | Walking directions: next landmark, distance left, off-route notice; "Safe route unavailable" with the reason | App: `FloorPlan.kt` (`route`, `routeFrom`, `nearestSafetyFrom`, `DrawingWalls`, `walkingProgress`) |
| 7 | Safety map: exits, assembly points, shelters, registered equipment | App and service map symbols; equipment pins in `/api/floors/<id>` |
| 8 | Equipment register: ID, location, purchase and expiry dates, instructions | Service: **Equipment**; `safety.py` |
| 9 | Printable QR labels and PDF manuals | Service: label and manual PDFs (`documents.py`). The label links to the manual address, so editing the manual never needs a new label. App **Scan label** reads a label photo. |
| 10 | Inspections: checklist, photo, result, PDF report | Service: **Start inspection** on an equipment record |
| 11 | Photo incident reports with map pin, urgency and reference | Service: **Report a problem**, **Track a request** |
| 12 | Repair assignment and status updates with evidence | Service: incident page (staff only) |
| 13 | Safety dashboard and history | Service: **Dashboard**: open issues, overdue repairs, expiries in the next 30 days, inspection history |

## Build and test

```bash
bash gradlew :navigator:assembleDebug                         # debug APK
bash gradlew :navigator:testDebugUnitTest :navigator:lintDebug # routing, coordinate and library tests; lint
cd navigator/service && .venv/bin/python -m unittest test_campus   # service workflows
```

You can also select the `navigator` run configuration in Android Studio.

`FloorPlanTest` (18 tests) includes the routing safety checks:
- a wall between the person and the corridor;
- a person too far from any corridor;
- exits too far away, or behind a wall;
- corridors that are not connected;
- a corridor taken out of the plan (the route goes round, or there is none);
- links drawn through a wall;
- the reserved route-stop ids.

One test walks a grid of positions over a copy of the example floor and its walls. It checks that every leg of every route either lies on a marked corridor or is a short stretch that crosses no wall.

### Still needs testing on real phones and buildings

These tests use drawings and positions made up in code. They do not show how the app behaves in a real building. Before relying on it, check on site:
- GPS accuracy indoors (usually worse than ±10 m, so routes need "I'm at …");
- step counting and compass drift during **Estimate as I walk**;
- how well the wall reading works on each real floor drawing (text, door arcs, coloured rooms);
- that every marked corridor is really walkable and every exit door really opens;
- screen-on behaviour and battery use during a long walk.
