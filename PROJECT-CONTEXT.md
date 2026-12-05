# SafeStitch: project context

*Last reviewed 1 December 2026. This file sums up what the project is, how it is built, the rules
it follows and what is still open. The full user guide is [README.md](README.md); the short guide is
[docs/QUICK-START.md](docs/QUICK-START.md).*

---

## 1. What SafeStitch is

SafeStitch is a native Android app for **safety and equipment inspections in garment factories**.
Staff scan a QR label on a piece of equipment (fire extinguisher, electrical panel, emergency exit,
boiler…), answer its checklist, take photos, and get a branded A4 PDF report. Failed items become
tracked corrective actions, and any worker can report a hazard with a photo.

The app is **offline-first**: everything is stored on the phone and works in airplane mode. The
internet is only used by an optional server sync (off by default; see
[section 8](#8-network-and-offline-behaviour)). The app has no AI features and needs no API key.

| | |
|---|---|
| Application ID | `com.safestitch.inspection` (debug: `com.safestitch.inspection.debug`), **not yet confirmed** |
| Kotlin package / namespace | `com.safestitch.app` |
| Version | `1.0.0`, versionCode `1` ([version.properties](version.properties)) |
| Android versions | minSdk 28 (Android 9), targetSdk and compileSdk 36 (Android 16) |
| Status | Debug APK built and tested on the emulator; not yet uploaded to Google Play |

The repository also holds **Campus Navigator** ([section 13](#13-campus-navigator-and-the-campus-safety-service)),
a separate app for campus floor maps and campus safety, with its own web service.

**Origin.** The project began as a Google AI Studio app and was rebuilt as a native Kotlin app
from 9 November 2026. The Gemini chat and voice transcription from that version, and the Node
server they needed, were removed on 1 December 2026. The client's original brief was never available; the feature set was inferred,
then extended on 30 November 2026 from a client brief for a field inspection app.

## 2. Who uses it

The first person to open the app creates the **admin** account. Admins add everyone else.
All role rules live in one place, `UserRole` in
[domain/Models.kt](app/src/main/java/com/safestitch/app/domain/Models.kt), and the repositories
enforce them as well as the screens.

| Role | Can do |
|---|---|
| Admin | Everything: users, locations, equipment, checklists, branding, sync, SQL inspector; verifies fixes |
| Inspector | Inspects all equipment, registers new equipment, triages hazard reports, starts and resolves corrective actions |
| Security officer | Fire patrol: inspects fire safety equipment only (extinguishers, alarms, detectors, call points, sounders, exits, emergency lights, fire water) |
| Garment employee | Factory worker: no inspections; reports hazards and fixes the actions assigned to them |

Passwords are stored only on the phone, as PBKDF2-HMAC-SHA256 hashes with a random salt per user.

## 3. Main workflows

**Inspection**
1. Find the equipment: scan its QR label, read a QR code from a picture, type the code, or search
   by location. An unknown code offers "Register equipment"; an unfinished inspection is resumed.
2. Answer each checklist item Pass / Fail / N/A. A failed item needs a note, priority, due date and
   responsible person. Items marked **Photo required** need a photo before submitting.
3. Submit. A failed **critical** item fails the whole check; otherwise the pass mark is 80%.
4. The PDF report is generated at once: open it in the app, share it, or save a copy.

Drafts are saved as you go. Each inspection keeps a snapshot of its questions, equipment and
location, so later checklist edits never change past reports.

**Corrective actions.** Submitting creates exactly one action per failed item (submitting twice
never duplicates). Status: **Open → In progress → Resolved → Verified**. Only an admin verifies or
sends it back. Every step records who and when.

**Hazard reports.** Anyone reports a hazard (photo, category, where, urgency), optionally
anonymously (no name stored). Status: **Reported → Being fixed → Fixed, waiting for check →
Verified**. Admins and inspectors assign or dismiss; the responsible person fixes it with an
after-fix photo; an admin verifies.

## 4. Feature list

- **Equipment types:** fire extinguisher, electrical panel, fire alarm panel, smoke/heat detector,
  manual call point, alarm sounder, emergency exit, boiler, emergency light, fire water. Older
  types (sewing line, fire safety point, general work area) are kept for existing equipment.
- **Locations:** factory › building › floor › area.
- **Checklists:** editable by admins (add, edit, reorder, switch off, Critical, Photo required) and
  importable/exportable as JSON (format in [docs/QUICK-START.md](docs/QUICK-START.md)).
- **Photos:** compressed at capture to at most 1600 px (JPEG quality 80); PDFs recompress images.
- **PDF reports:** result, score, findings, corrective actions with history, photos, QR code and
  sign-off lines; company logo, name and footer set in Admin › Report branding.
- **QR label sheets** for printing.
- **Dashboard (Home):** inspection totals, pass rate, average score, actions by status, overdue
  items, pass rate per building.
- **History** with filters (status, result, period, location, inspector, type, text).
- **Captured inspections:** camera photos with status tags (Needs review, Pass, Fail, Follow up)
  exported as their own PDF.
  - A photo is linked to equipment only by an exact match: chosen by a person, the same photo file
    used in an inspection, or a tag equal to one equipment code. Anything else shows "Not linked".
  - A missing or unreadable photo file shows a red "PHOTO EVIDENCE MISSING / UNREADABLE" warning, and
    no picture is put in its place.
  - A fresh install has no sample records: the three invented sample rows were removed on 5 Dec 2026.
    Rows already on a phone are kept, and they now show "Photo missing".
- **SQL inspector (admin):** table statistics and read-only queries. Queries run on a separate connection
  that SQLite opens read-only, with `query_only` on. Writable `PRAGMA`s, `ATTACH` and `VACUUM INTO` are refused.
- **Optional sync** to the client's own server (section 8).

Bottom navigation has four tabs: **Home, Inspect, Actions, History**. Admin tools, Settings,
Hazard reports, Sync and the SQL inspector open from there.

## 5. Technology

| Area | Choice (versions from [gradle/libs.versions.toml](gradle/libs.versions.toml)) |
|---|---|
| Language / UI | Kotlin 2.2.10, Jetpack Compose (BOM 2025.05.00) with Material 3, Navigation Compose 2.9.0 |
| Build | Gradle Kotlin DSL, Android Gradle Plugin 9.1.1 (built-in Kotlin), KSP 2.3.5, Java 17 |
| Database | Room 2.7.1 on SQLite, schemas exported to `app/schemas/` |
| Camera / QR | CameraX 1.4.2, ZXing 3.5.4 (no Google Play services needed) |
| PDF | Android `PdfDocument` and PDFBox-Android 2.0.27.0 |
| Background work | WorkManager 2.10.1, kotlinx-serialization 1.8.1 |
| Tests | JUnit 4, Robolectric 4.16.1, AndroidX Test, Room testing |
| Dependency injection | None: a hand-written `AppContainer` holds one instance of each service |

## 6. Code map

```
app/src/main/java/com/safestitch/app/
  AppContainer.kt   creates the database, repositories, report, branding, hazard and sync services
  domain/           pure Kotlin rules: roles and types (Models.kt), scoring, findings, checklist
                    templates and JSON, dashboard maths, history filters, QR payload, password hashing
  data/             repositories (auth, catalog, inspections, hazards), photo files, report branding
  data/db/          Room entities, DAOs, migrations, seed data, SQL inspector
  pdf/              inspection report, captured-inspection export, QR label sheet, image compression
  qr/               QR encode/decode and the CameraX analyser
  sync/             optional upload queue, payload format, WorkManager worker
  ui/               Compose screens by feature (dashboard, inspect, inspection, scan, camera,
                    checkpoint, actions, hazard, history, report, admin, auth, settings)
  util/             file sharing, image helpers
app/src/test/         JVM unit tests (17 files)
app/src/androidTest/  device/emulator tests: repository, migrations, roles, PDF, hazards (7 files)
scripts/              build, signing, version, device test, sync test server
docs/                 quick start, ER diagrams, wireflow diagrams, project summary PDF
```

Size: about 15,300 lines of app code and 2,900 lines of tests.

## 7. Database

Room database `safestitch.db`, currently **version 5**, 15 tables.

| Version | Change |
|---|---|
| 1 | Checkpoints, inspections, checklist items, photos |
| 2 | Users, locations, editable questions, priorities and due dates, corrective actions, sync bookkeeping, captured inspections (automatic migration from v1) |
| 3 | Same tables as v2; `Migration2To3` repairs phones holding one of three early v2 layouts (v2 changed without a version bump and crashed the app on launch) |
| 4 | "Photo required" on questions and items (automatic migration) |
| 5 | Hazard reports and their history (automatic migration) |

On every open, `DatabaseSeed.seedMissingTypes` adds the built-in checklist for any equipment type an
update introduced.

## 8. Network and offline behaviour

- **Offline by default.** All data is saved on the phone first.
- **Sync (optional, off by default).** An admin enters a server address and API key in Admin › Sync.
  Submitted inspections, corrective-action changes and photos are queued in the database and
  uploaded by WorkManager when online, with retries. Uploads are idempotent (no duplicates);
  conflicts are listed on the Sync screen; accounts and password hashes are never uploaded.
  A reference server for local testing is [scripts/sync-test-server.py](scripts/sync-test-server.py).
- **https only in release builds.** Debug builds also allow plain http to `10.0.2.2` and `localhost`
  ([debug network config](app/src/debug/res/xml/network_security_config.xml)).
- **No AI service.** The Gemini chat, voice transcription and the Node server they used were removed
  on 1 December 2026. The app needs no `GEMINI_API_KEY`, no Node.js and no AI server, and Gradle no
  longer starts any background server.

## 9. Build, test and release

```bash
./gradlew :app:lintDebug :app:testDebugUnitTest   # lint and unit tests
./gradlew :app:connectedDebugAndroidTest          # device/emulator tests
./gradlew :app:assembleDebug                      # debug APK only
./scripts/build-deliverables.sh [--device-test]   # checked debug APK + signed release AAB in deliverables/
./scripts/bump-version.sh 1.0.1                   # versionCode +1, versionName 1.0.1
./scripts/create-upload-key.sh                    # create the Play upload key (run in your own Terminal)
```

Release signing reads `~/.android-keystores/safestitch/signing.properties` and the password from the
macOS Keychain item `SafeStitch-upload-keystore`, or from the `SAFESTITCH_UPLOAD_KEYSTORE_PASSWORD`
environment variable. Release builds never fall back to the debug key. The build never creates a key,
contains no password, and ignores any `storePassword` line in `signing.properties` (fixed 5 Dec 2026).

**Testing setup.** Testing is done on the Android emulator (AVD `SafeStitch_Disposable_API36`),
because the phone cannot be connected over USB. Live QR scanning works on the emulator with the
virtual-scene back camera and a host GPU.

## 10. Documentation and diagrams

| Path | What |
|---|---|
| `docs/project-diagrams/` | The university submission: **exactly four files**, `01-Full-Application-Wireflow.{drawio,pdf,png,svg}` |
| `docs/project-diagrams-backup/` | Everything else: module and role diagrams, reports, archives, and the diagram generators |
| `docs/SafeStitch-ER-Diagram.drawio` | ER diagram of the database (13 tables) |
| `docs/SafeStitch-ER-Diagram-Extended.drawio` | Design-only proposal for a larger schema (27 tables); not built into the app |
| `docs/SafeStitch-Project-Summary.pdf` | Project summary |
| `docs/QUICK-START.md` | Short user and developer guide (current) |

Diagrams are regenerated, not hand-edited, from `docs/project-diagrams-backup/generator/`:
`build.py` for the wireflow (needs Chrome) and `er.py` for the ER diagram (reads the schema JSON).

## 11. Project rules

1. **Never rename an enum constant** in `CheckpointType`, `UserRole`, `Priority`, `ActionStatus` or
   `ItemResult`. They are stored by name in the database.
2. **Every database entity change** needs a higher Room `version` and a migration, so inspections
   already on phones are kept. Commit the exported schema in `app/schemas/`.
3. **Role rules live only in `UserRole`.** Screens and repositories both ask it.
4. **No secrets in the repository or in `deliverables/`.** Signing material lives in
   `~/.android-keystores/safestitch/`; passwords are typed by the owner in their own Terminal and
   kept in the Keychain, never pasted into chat or files.
5. **`docs/project-diagrams/` holds exactly the four wireflow files.** Put anything else in
   `docs/project-diagrams-backup/`.
6. **After app or schema changes, rerun the diagram generators** so the diagrams match the code.
7. Confirm the application ID before the first Play upload; it can never change afterwards.

## 12. Known issues and open decisions

| # | Issue | Where |
|---|---|---|
| 1 | **Upload key must be replaced (owner action).** The hardcoded password was removed from the build and from `create-upload-key.sh` on 5 Dec 2026, and plaintext passwords are no longer read. The key made on 15 Nov 2026 still uses the old password. That password is in pushed commit `ae57d7c`, and the key's `signing.properties` holds it in plain text. Until the owner replaces the key (README, *Replace the upload key made on 15 November 2026*), release builds stop with a clear message. | `~/.android-keystores/safestitch/` |
| 2 | **Application ID not confirmed** (`com.safestitch.inspection`). | `app/build.gradle.kts`, `safeStitchApplicationId` |
| 3 | **README out of date:** lists 5 equipment types and 2 roles (code has 10 and 4); its library versions do not match `libs.versions.toml`; its `cd` path says "SafeStitch project" instead of "SafeStitch-project". | [README.md](README.md) |
| 4 | **Diagrams out of date:** the wireflow and ER diagrams show only Admin and Inspector, and the generated module and role diagrams in `docs/project-diagrams-backup/` still show the removed AI chat and voice note, and the ER diagram has 13 tables while the database now has 15 (hazard reports added in v5). | `docs/` |
| 5 | **Needs the client:** the PDF cannot match the client's mock-up until the mock-up and logo are supplied, and sync needs the client's server address. | — |
| 6 | **Feature scope is inferred.** The original brief was never seen; check the features against it when it is available. | — |
| 7 | `data/safestitch.sqlite` was the old preview server's database. No code uses it since that server was removed; it is kept so its records are not lost. Delete it once they are no longer needed. | `data/` |

## 13. Campus Navigator and the campus safety service

`navigator/` is a second Android app (`com.safestitch.navigator`, version 0.2) with its own web
service, built on 1 December 2026 from the revised three-role, 13-feature scope. It shares only the
QR codec with SafeStitch, which is copied from `app/` at build time. The full guide is
[navigator/README.md](navigator/README.md).

| Part | What |
|---|---|
| App (`navigator/src`) | Offline floor library with building and floor selection, zoom and pan; map editor; walking routes; phone location and walking estimate. It opens the service in a WebView, reads equipment QR labels from a photo, and views, saves and prints PDFs. |
| Service (`navigator/service`) | Python Flask with SQLite (PyMuPDF, Pillow, segno, waitress). Roles, blueprint approval, equipment register, QR labels and manuals, inspections, incident reports and repairs, dashboard. |

| Role | Can do |
|---|---|
| Normal user | No login. Navigate approved floors, scan labels, report a problem with a photo and floor pin, track it with a reference, suggest a blueprint |
| Institution Administrator | Their institution only: submit and mark up blueprints, register equipment, inspect, handle incident reports and repairs, dashboard |
| Platform Admin | Add Institution Administrators, Platform Admins and institutions; approve, request changes to or reject blueprints; reset a staff sign-in or revoke access |

Exactly one Platform Admin is the **Head Admin**. The database enforces this with a unique index and
triggers, and only `campus.py init` on the server creates it. Staff sign in with a username and password
(`navigator/service/accounts.py`) and sign out from the header, which shows their name and role. A new
staff member chooses the username and password once with a one-time invitation from a Platform Admin; a
Platform Admin resets a forgotten password the same way. Sessions are rows in `sessions` (SHA-256 of the
cookie, 30 days), passwords are scrypt hashes, and 5 wrong passwords lock an account for 15 minutes.

Live phone location moves the dot with the person's steps between fixes; each new fix only pulls the dot
back inside its accuracy circle (`keepWithin` in `FloorPlan.kt`), because indoors a fix hardly changes.

Blueprint requests move **Suggested → Pending → Approved**, or to **Changes requested** (then edited
and resubmitted) or **Rejected**. Each decision is kept in `plan_reviews`. Incident reports move
**Reported → Under review → Repair in progress → Resolved**.

Tests: `bash gradlew :navigator:testDebugUnitTest :navigator:lintDebug` (19 JVM tests, including the
routing safety checks) and `python -m unittest test_campus` in `navigator/service` (17 workflow tests,
including sign-in, sign-out, lockout, password reset and the upgrade of phones paired before sign-in).

**Emergency routing (5 Dec 2026).**
- Routes start only from a confirmed landmark, a walking estimate from one, or a phone fix of ±10 m or better.
- The position must join a marked corridor within 3 m without crossing a wall on the drawing.
- Routes follow marked corridors only.
- An exit must be within 5 m of a corridor, with no wall in between.
- Otherwise the app shows **Safe route unavailable** with the reason, never a straight line.

Walls are read from dark pixels on the drawing. There is no data for restricted or closed areas: a
corridor is closed only by removing it. **Not validated for real emergency use**: the app says so
on the emergency screen.

Open points:
- Choose the service's final HTTPS address before printing QR labels, because every label contains it.
- No hosting has been chosen for the service yet. The debug app defaults to `http://10.0.2.2:8766` (the Mac, as seen from the emulator).
- The diagrams in `docs/` cover SafeStitch only.
