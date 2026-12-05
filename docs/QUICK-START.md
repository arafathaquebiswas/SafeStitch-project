# SafeStitch — Quick start

SafeStitch is an offline-first Android app (Kotlin, Jetpack Compose, Android 9+) for field inspections:
pick or create an asset, answer its checklist, take the required photos, and submit to get a branded PDF
report that can be shared or saved on the phone.

## 1. Build

Requirements: Android Studio (or the Android SDK command-line tools) and JDK 17+.

```bash
./gradlew :app:assembleDebug          # installable test APK
./gradlew :app:testDebugUnitTest      # unit tests (no device needed)
./gradlew :app:connectedDebugAndroidTest   # device/emulator tests
```

The test APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

What the tests cover, and what they cannot:
- **Unit tests (JVM)** include:
  - photo evidence: no invented records, exact equipment links only, warning PDFs for missing or
    unreadable photos;
  - SQL inspector security: every kind of write is refused, and the database file is compared
    before and after.
- **Device tests (emulator)** cover database upgrades, the PDF report, roles, hazards, corrective
  actions, and the SQL inspector on Android's own SQLite.
- **Only a real phone can show:**
  - the camera (QR scanning and photos);
  - opening and sharing PDFs with other apps;
  - sync with your real server.
Release builds (signed AAB/APK for Google Play) are described in the main [README](../README.md).

## 2. Install and first run

1. Copy `app-debug.apk` to the phone and open it (allow "Install unknown apps"), or run
   `adb install -r app/build/outputs/apk/debug/app-debug.apk` with the phone connected by USB.
2. The first person to open the app creates the **admin** account.
3. Admin › **Users**: add the other people and choose their role:

| Role | Can do |
|---|---|
| Admin | Everything: users, locations, equipment, checklists, branding; verifies fixes |
| Inspector | Inspects all equipment; starts and resolves corrective actions |
| Security officer | Inspects fire safety equipment only: extinguishers, alarms, exits, emergency lights, fire water |
| Garment employee | Takes hazard photos; fixes the corrective actions assigned to them |

Everything is stored on the phone, so the app works without a signal.

## 3. The inspection workflow

1. **Select or create an asset**: scan its QR label (Home or Inspect › Scan), or pick it in Inspect ›
   Find equipment. An unknown code offers **Register equipment**.
2. **Fill in the form**: Pass / Fail / N/A for each point. A fail needs a note, a responsible person,
   a priority and a due date.
3. **Take the photos**: tap the camera on a point. Points marked **Photo required** must have a photo
   before the inspection can be submitted (unless answered N/A). Photos are shrunk to at most
   1600 px (about 200–400 KB each) so reports stay light.
4. **Submit**: missing answers or photos are listed. The PDF is generated straight away with the answers,
   notes, photo thumbnails, date/time and inspector name, then **Open PDF**, **Share** or **Save a copy…**.

## Hazard reports (anyone, often garment workers)

Home › **Report a hazard**: photo, what is wrong (blocked exit, smoke, sparks, broken fire equipment…), where
(equipment or floor and area), how urgent. Tick **Report anonymously** to send it without a name. Each report is a
tracked task, not a chat message:

1. **Reported** – an admin or inspector makes one person responsible, with a priority and due date.
2. **Being fixed** – that person starts work, then marks it fixed with a note and an after-fix photo.
3. **Fixed – waiting for check** – an admin verifies it (or sends it back with the reason).
4. **Verified** – closed. Every step is kept in the report's history (who, what, when).

Home › **Hazard reports** shows *My reports* and *Assigned to me* to everyone; admins and inspectors also see
*To assign*, *Open*, *Waiting for check* and *Closed*. Overdue reports are marked in red.

## 4. Change the inspection points (form fields)

**In the app:** Admin › **Checklist questions** › choose the equipment type. Add, edit, reorder or switch
off questions, and tick **Critical** or **Photo required**. Changes apply to new inspections; inspections
already started keep their questions.

**As a JSON file:** in the same screen tap **Export** to save the current questions, edit the file on a
computer, then tap **Import**. For every equipment type in the file, that file becomes the type's
checklist (the previous questions are switched off, not deleted). Format:

```json
{
  "format": "safestitch-checklist",
  "version": 1,
  "questions": [
    {
      "type": "FIRE_EXTINGUISHER",
      "section": "Condition",
      "question": "Pin and tamper seal intact",
      "critical": true,
      "photoRequired": true,
      "active": true
    }
  ]
}
```

`type` is one of `FIRE_EXTINGUISHER`, `ELECTRICAL`, `FIRE_ALARM` (alarm panel), `SMOKE_DETECTOR`, `CALL_POINT`,
`ALARM_SOUNDER`, `EMERGENCY_EXIT`, `BOILER`, `EMERGENCY_LIGHT`, `FIRE_WATER` (plus the older
`SEWING_LINE`, `FIRE_SAFETY`, `GENERAL_AREA`). Only `type`, `section` and `question` are required;
`critical` and `photoRequired` default to `false`, `active` to `true`.

## 5. Logo, company name and footer on the PDF

Admin › **Report branding**: choose the logo (PNG or JPG), the company name and a footer line (for example
address, phone or licence number). Every new report uses them; on an older report tap **Regenerate**.

The report template is code: `app/src/main/java/com/safestitch/app/pdf/ReportPdfWriter.kt`
(title bar, details, result, checklist, corrective actions, photos, sign-off) with shared colours and
fonts in `pdf/PdfDrawing.kt` (`PdfStyle.BRAND` is the title-bar colour).

## 6. Offline and sync

All data is saved on the phone first. To also upload to a server, an admin turns on Admin › **Sync** and
enters the server address; uploads wait for a connection and retry automatically, and nothing on the
phone is deleted by a failed or conflicting upload.

## 7. Where things are in the code

```
app/src/main/java/com/safestitch/app/
  domain/   rules: roles (Models.kt), completion rules, checklist JSON, QR format
  data/     Room database, repositories, photos, report branding
  pdf/      PDF report, QR labels
  qr/       ZXing QR/barcode decoding for the camera
  ui/       Compose screens
```

When a database table changes, raise `version` in `data/db/SafeStitchDatabase.kt` and add a migration,
so inspections already on phones are kept.
