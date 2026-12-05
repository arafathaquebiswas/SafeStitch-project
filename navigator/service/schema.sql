PRAGMA foreign_keys=ON;
CREATE TABLE IF NOT EXISTS config (name TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS institutions (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE);
CREATE TABLE IF NOT EXISTS staff (
 id INTEGER PRIMARY KEY, name TEXT NOT NULL, role TEXT NOT NULL CHECK(role IN ('institution','platform')),
 campus INTEGER REFERENCES institutions, head INTEGER NOT NULL DEFAULT 0 CHECK(head IN (0,1)),
 invitation TEXT UNIQUE, expires INTEGER, credential TEXT UNIQUE, revoked INTEGER NOT NULL DEFAULT 0, issued_operation TEXT UNIQUE,
 username TEXT COLLATE NOCASE, password TEXT, failed INTEGER NOT NULL DEFAULT 0, locked INTEGER NOT NULL DEFAULT 0,
 CHECK((role='platform' AND campus IS NULL) OR (role='institution' AND campus IS NOT NULL)),
 CHECK(head=0 OR (role='platform' AND revoked=0))
);
-- One row per signed-in phone. token is the SHA-256 of the cookie; created and expires are Unix seconds.
CREATE TABLE IF NOT EXISTS sessions (
 token TEXT PRIMARY KEY, staff INTEGER NOT NULL REFERENCES staff ON DELETE CASCADE,
 created INTEGER NOT NULL, expires INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS staff_sessions ON sessions(staff);
CREATE UNIQUE INDEX IF NOT EXISTS single_head ON staff(head) WHERE head=1;
CREATE TRIGGER IF NOT EXISTS retain_head BEFORE DELETE ON staff WHEN OLD.head=1
 BEGIN SELECT RAISE(ABORT,'The Head Admin must be retained'); END;
CREATE TRIGGER IF NOT EXISTS protect_head BEFORE UPDATE OF head ON staff WHEN OLD.head<>NEW.head
 BEGIN SELECT RAISE(ABORT,'The head designation is fixed'); END;
CREATE TABLE IF NOT EXISTS plans (
 sequence INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE, operation TEXT NOT NULL UNIQUE,
 receipt TEXT NOT NULL UNIQUE, campus INTEGER NOT NULL REFERENCES institutions,
 building TEXT NOT NULL COLLATE NOCASE, floor TEXT NOT NULL COLLATE NOCASE,
 page INTEGER NOT NULL, graph TEXT NOT NULL, pdf BLOB NOT NULL, image BLOB NOT NULL,
 status TEXT NOT NULL CHECK(status IN ('Suggested','Pending','Approved','Changes requested','Rejected','Superseded')),
 note TEXT NOT NULL DEFAULT '', author INTEGER REFERENCES staff, reviewer INTEGER REFERENCES staff,
 version INTEGER NOT NULL DEFAULT 1, created TEXT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS published_floor ON plans(campus,building,floor) WHERE status='Approved';
CREATE TABLE IF NOT EXISTS plan_reviews (
 id INTEGER PRIMARY KEY, plan TEXT NOT NULL REFERENCES plans(id), decision TEXT NOT NULL,
 note TEXT NOT NULL DEFAULT '', staff INTEGER REFERENCES staff, created TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS plan_history ON plan_reviews(plan,id);
CREATE TABLE IF NOT EXISTS equipment (
 id TEXT PRIMARY KEY, campus INTEGER NOT NULL REFERENCES institutions, code TEXT NOT NULL COLLATE NOCASE,
 name TEXT NOT NULL, location TEXT NOT NULL, purchased TEXT NOT NULL, expiry TEXT NOT NULL,
 service TEXT NOT NULL, manual TEXT NOT NULL, checklist TEXT NOT NULL,
 plan TEXT REFERENCES plans(id), x REAL, y REAL, version INTEGER NOT NULL DEFAULT 1,
 UNIQUE(campus,code)
);
CREATE TABLE IF NOT EXISTS inspections (
 id TEXT PRIMARY KEY, operation TEXT NOT NULL UNIQUE, asset TEXT NOT NULL REFERENCES equipment,
 inspector INTEGER NOT NULL REFERENCES staff, created TEXT NOT NULL, name TEXT NOT NULL, code TEXT NOT NULL,
 location TEXT NOT NULL, answers TEXT NOT NULL, score INTEGER NOT NULL, result TEXT NOT NULL, photo BLOB
);
CREATE TABLE IF NOT EXISTS incidents (
 id TEXT PRIMARY KEY, operation TEXT NOT NULL UNIQUE, receipt TEXT NOT NULL UNIQUE,
 campus INTEGER NOT NULL REFERENCES institutions, location TEXT NOT NULL, description TEXT NOT NULL,
 urgency TEXT NOT NULL, plan TEXT REFERENCES plans(id), x REAL, y REAL, photo BLOB,
 status TEXT NOT NULL DEFAULT 'Reported', assignee TEXT NOT NULL DEFAULT '', due TEXT NOT NULL DEFAULT '',
 created TEXT NOT NULL, source TEXT REFERENCES inspections(id), version INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS campus_issues ON incidents(campus,status);
CREATE TABLE IF NOT EXISTS events (
 id INTEGER PRIMARY KEY, incident TEXT NOT NULL REFERENCES incidents, status TEXT NOT NULL,
 note TEXT NOT NULL, photo BLOB, staff INTEGER REFERENCES staff, created TEXT NOT NULL
);
