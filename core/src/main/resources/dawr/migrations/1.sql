CREATE TABLE devices (
  id         TEXT PRIMARY KEY,  -- 'android:avd:Pixel_7', 'ios:<udid>', 'manual:<name>'
  kind       TEXT NOT NULL,     -- android_emu | android_real | ios_sim | ios_real | desktop
  native_id  TEXT NOT NULL,     -- current adb serial or simulator or iPhone UDID
  name       TEXT NOT NULL,
  os         TEXT,              -- display string, e.g. 'Android 14'
  os_num     INTEGER,           -- API level on Android, major version on iOS
  state      TEXT NOT NULL,     -- online | shutdown | offline | unauthorized | out_of_service
  manual     INTEGER NOT NULL DEFAULT 0,
  last_seen  INTEGER NOT NULL,
  note       TEXT
);

CREATE TABLE leases (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,  -- also the fencing token
  device_id     TEXT NOT NULL REFERENCES devices(id),
  owner         TEXT NOT NULL,   -- agent label, or the human's name
  owner_kind    TEXT NOT NULL,   -- agent | human
  purpose       TEXT,
  bound_pid     INTEGER,         -- optional: end the lease when this pid dies
  granted_at    INTEGER NOT NULL,
  token_hash    TEXT,            -- hash of the secret suffix, null until the owner collects the lease
  confirmed_at  INTEGER,         -- null until the owner collects or uses it
  last_activity INTEGER NOT NULL,
  idle_secs     INTEGER,         -- null for human leases with no idle expiry
  expires_at    INTEGER,         -- fixed end for human leases, e.g. '2h'
  ending_at     INTEGER,         -- set while a command still runs on an ending lease
  ended_at      INTEGER,
  end_reason    TEXT,            -- released | idle_expired | owner_dead | unclaimed | revoked | taken_over
  end_message   TEXT             -- shown to the agent, e.g. the revoke reason
);
CREATE UNIQUE INDEX one_active_lease ON leases(device_id) WHERE ended_at IS NULL;

CREATE TABLE execs (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  lease_id    INTEGER NOT NULL REFERENCES leases(id),
  exec_pid    INTEGER NOT NULL,  -- the `dawr exec` process
  child_pid   INTEGER NOT NULL,  -- the command, and its process group on macOS and Linux
  child_start INTEGER NOT NULL,  -- start time, so a reused pid is not mistaken for it
  started_at  INTEGER NOT NULL,
  ended_at    INTEGER
);

CREATE TABLE tickets (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  owner      TEXT NOT NULL,
  owner_kind TEXT NOT NULL,
  purpose    TEXT,
  want       TEXT NOT NULL,     -- JSON: platform, kind, device, min_os
  idle_secs  INTEGER,
  priority   INTEGER NOT NULL DEFAULT 0,  -- the app's 'move to front'
  waiter_pid INTEGER,           -- pid of the running `dawr wait`, if any
  waiter_seen INTEGER,          -- last time a waiter was alive
  created_at INTEGER NOT NULL,
  lease_id   INTEGER REFERENCES leases(id),  -- set when granted
  token_hash TEXT NOT NULL,     -- hash of the ticket's secret suffix
  status     TEXT NOT NULL      -- waiting | granted | cancelled
);

CREATE TABLE events (
  id        INTEGER PRIMARY KEY AUTOINCREMENT,
  ts        INTEGER NOT NULL,
  type      TEXT NOT NULL,
  device_id TEXT,
  lease_id  INTEGER,
  ticket_id INTEGER,
  owner     TEXT,
  detail    TEXT
);
