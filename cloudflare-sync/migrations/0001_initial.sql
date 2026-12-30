CREATE TABLE IF NOT EXISTS mcb_sync_companies (
  company_id TEXT PRIMARY KEY,
  key_salt TEXT NOT NULL,
  key_hash TEXT NOT NULL,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);

CREATE TABLE IF NOT EXISTS mcb_sync_ops (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  company_id TEXT NOT NULL,
  op_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  entity TEXT NOT NULL,
  entity_id TEXT NOT NULL,
  field TEXT NOT NULL,
  version_counter INTEGER NOT NULL,
  version_device TEXT NOT NULL,
  value_json TEXT,
  deleted INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  UNIQUE(company_id, op_id),
  FOREIGN KEY(company_id) REFERENCES mcb_sync_companies(company_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS mcb_sync_ops_company_seq_idx
  ON mcb_sync_ops(company_id, seq);
CREATE INDEX IF NOT EXISTS mcb_sync_ops_entity_idx
  ON mcb_sync_ops(company_id, entity, entity_id, field, seq DESC);
