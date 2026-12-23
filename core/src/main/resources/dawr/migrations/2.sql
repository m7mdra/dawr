ALTER TABLE leases ADD COLUMN session_id TEXT;  -- the Claude Code session where the key of the lease was used last
ALTER TABLE leases ADD COLUMN agent_id TEXT;    -- the agent in that session, null for the main one

CREATE TABLE requests (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  lease_id   INTEGER NOT NULL REFERENCES leases(id),   -- the holder that is asked
  ticket_id  INTEGER NOT NULL REFERENCES tickets(id),  -- the one who asks
  reason     TEXT NOT NULL,
  asked_at   INTEGER NOT NULL,
  told_at    INTEGER,           -- when it reached the holder
  declined_at INTEGER,
  message    TEXT               -- why the holder declined
);
CREATE INDEX requests_by_lease ON requests(lease_id);
