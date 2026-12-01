# Campus Navigator

Campus Navigator has two parts:

- **The Android app** (`navigator/src`). It holds an offline, floor-by-floor walking map. It opens with a fictional campus you can explore immediately.
- **The campus safety service** (`navigator/service`). It is a small web service that an institution runs. It holds the approved blueprints, the safety equipment register, inspections and incident reports. The app opens it from **Campus safety and approved maps**.

## Who uses it

| Role | Signs in? | What they do |
|---|---|---|
| Normal user | No. Open the app and use it. | Browse approved floor plans and navigate. Scan equipment QR labels. Report a problem with a photo, a pin on the floor and an urgency, then follow it with the private reference. Suggest a blueprint PDF. |
| Institution Administrator | No sign-in screen. Their phone is authorized once with an invitation. | Manage their own institution only. Submit blueprint PDFs for approval and mark them up. Register equipment and write its instructions. Run inspections. Review incident reports, assign repairs and post progress and repair photos. |
| Platform Admin | Same as above. | Add Institution Administrators, other Platform Admins and institutions. Approve, request changes to, or reject blueprint requests. Revoke a staff device. |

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

**Authorize a staff phone.** A Platform Admin opens **Staff**, enters the person's name and role (and institution, for an Institution Administrator), and gets a one-time invitation code valid for 24 hours. The staff member opens **Campus safety** in the app, chooses **Set up a staff device** and enters the code. That phone then stays authorized for a year, and the app has no sign-in or sign-out screens. **Revoke device** on the Staff page withdraws it.

## Make a floor navigable

1. Choose **Import plan**, select a photo, image, or PDF, and give the floor a name and, optionally, a building. For a multi-page PDF, select the page to import. A flat, evenly lit overhead drawing gives the best results.
2. In **Edit paths**, tap to place names at destinations, corridor turns and junctions. Tap an existing pin to edit or remove it.
3. Choose **Suggest links from drawing**. The app looks for straight, unobstructed lines between nearby landmarks. A label or shadow can obscure a corridor, and open paper can resemble walkable space. Inspect the dashed proposals. Tap two endpoints to omit a proposal, then choose **Accept shown links**. **Link places** lets you add or remove a connection manually.
4. In **Navigate**, choose a start and destination. The app draws the shortest connected walking path along the accepted segments. Use **Building** and **Floor** to switch maps. Routes are calculated within the selected floor.

Approved floors from the campus service are marked up on the service, so the app shows them read-only. Pinch to zoom and drag to pan on any floor.

With a calibrated floor and a position on the route, **Navigate** shows your next landmark and the estimated distance left to your destination. When a phone fix is too broad, the app displays its accuracy and lets you confirm your location at a landmark.

## In an emergency

On any floor with a fire exit, the red **Emergency: show my nearest fire exit** button above the map turns on location and draws a red line from where the person is to the closest fire exit along the marked corridors. The line and the distance update as they move, so it switches to another exit when that one becomes closer. Indoors, where GPS is often too weak, tap **I’m at …** at a known landmark (and optionally **Estimate as I walk**); the red line then starts from that point. The emergency line follows the corridors the administrator marked, so mark every corridor that leads to an exit.

While someone has a live position, a blue card above the map gives Google-style directions, for example "In 14 m, turn right towards Fire Exit 2", with a large arrow that points the way to walk (using the phone's compass) and a beam on the dot showing where the phone faces. The route is always rebuilt from where the person is, so after a missed turn the card says "You left the route" and shows the new way, or switches to another exit when that one is closer. Within 3 m of the destination (2 m with the walking estimate) it says "You have reached …".

## Show your position

- **Live phone location.** Select **Use phone location** and grant foreground location access. The app displays coordinates and horizontal accuracy as Android provides fixes. To show the dot on your floor, use **Edit paths → Align scale and north → Geographic coordinates** with two widely separated landmarks of known latitude and longitude. Select the physical floor yourself.
- **Indoor walking estimate.** Align the map using those coordinates or the measured straight-line distance and magnetic bearing between two landmarks. In **Navigate**, select your actual starting landmark and tap **I’m at…**. Set your approximate metres per step, then select **Estimate as I walk**. Hold the phone flat with the top pointing forward. The app counts steps with the phone's step sensor, or with the accelerometer on phones that have none (or when physical activity access is off), and reads the heading from the compass sensors. While you walk along a marked corridor the estimate stays on that corridor; turning into a room leaves it. The screen stays on during a walk or live location, because a screen time-out would pause it. Confirm another known point to correct drift.
- **Safety symbols.** Add a fire exit, fire assembly point, earthquake assembly point, or flood shelter using the designation on the current campus safety plan. Registered equipment appears on approved floors too. Fire exits, assembly points and shelters can be chosen under **To**, or with **Route to nearest fire exit**. The route follows the corridors to the landmark nearest the marker and finishes with a short straight line to it, which the app points out, so place a landmark close to each exit for the best route.

Imported drawings, map alignment and reviewed corridors are saved in the app’s private storage. Live positions stay in memory. Location and motion listeners run while the app is in the foreground.

## Where each feature lives

| # | Feature | Where |
|---|---|---|
| 1 | Administrator management, institution permissions, one Head Admin | Service: **Staff** page; `campus.py`, `schema.sql` |
| 2 | Blueprint submission, review and publication, with a history for each request | Service: **Floor plans**, **Plan reviews**; `maps.py` |
| 3 | Offline floor library: building and floor selection, zoom, pan | App: `MainActivity.kt`, `FloorStore.kt`, `FloorCanvas.kt` |
| 4 | Blueprint-to-map editor: landmarks, corridors, calibration | App **Edit paths**; service plan page (`static/campus.js`) |
| 5 | Live location and walking estimate from a confirmed landmark | App: `Positioning.kt` |
| 6 | Walking directions: next landmark, distance left, off-route notice | App: `FloorPlan.kt` (`route`, `walkingProgress`) |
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
