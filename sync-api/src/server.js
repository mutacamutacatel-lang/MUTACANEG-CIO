import Fastify from "fastify";
import pg from "pg";
import { MAX_BATCH, MAX_BODY_BYTES, validateOperation, verifySignature } from "./protocol.js";

const { Pool } = pg;
const app = Fastify({ logger: true, bodyLimit: MAX_BODY_BYTES });
const pool = new Pool({
  connectionString: process.env.DATABASE_URL,
  ssl: process.env.PGSSL === "disable" ? false : { rejectUnauthorized: false },
  max: Number(process.env.PGPOOL_MAX || 10),
  idleTimeoutMillis: 30_000,
  connectionTimeoutMillis: 10_000
});

async function schema() {
  await pool.query(`
    CREATE TABLE IF NOT EXISTS mcb_sync_heads (
      company_id text PRIMARY KEY,
      seq bigint NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS mcb_sync_ops (
      company_id text NOT NULL,
      seq bigint NOT NULL,
      op_id text NOT NULL,
      device_id text NOT NULL,
      entity text NOT NULL,
      entity_id text NOT NULL,
      field text NOT NULL,
      version_counter bigint NOT NULL,
      version_device text NOT NULL,
      value jsonb,
      deleted boolean NOT NULL DEFAULT false,
      created_at timestamptz NOT NULL DEFAULT now(),
      PRIMARY KEY (company_id, seq),
      UNIQUE (company_id, op_id)
    );
    CREATE INDEX IF NOT EXISTS mcb_sync_ops_pull_idx
      ON mcb_sync_ops(company_id, seq);
    CREATE INDEX IF NOT EXISTS mcb_sync_ops_entity_idx
      ON mcb_sync_ops(company_id, entity, entity_id, field, seq DESC);
  `);
}

function auth(req, bodyText = "") {
  const companyId = String(req.headers["x-mcb-company"] || "");
  const deviceId = String(req.headers["x-mcb-device"] || "");
  const timestamp = String(req.headers["x-mcb-time"] || "");
  const signature = String(req.headers["x-mcb-signature"] || "");
  if (!companyId || companyId.length > 180 || !deviceId || deviceId.length > 180) return null;
  const key = process.env.MCB_SYNC_MASTER_KEY;
  if (!key) throw new Error("MCB_SYNC_MASTER_KEY não configurada no servidor");
  const valid = verifySignature({ method: req.method, path: req.url, timestamp, body: bodyText, key: deriveCompanyKey(key, companyId), signature });
  return valid ? { companyId, deviceId } : null;
}

import crypto from "node:crypto";
function deriveCompanyKey(master, companyId) {
  return crypto.createHmac("sha256", master).update("MUTACABIZ|"+companyId).digest("hex");
}

app.get("/health", async () => {
  await pool.query("SELECT 1");
  return { ok: true, service: "MUTACABIZ-SYNC", database: "connected", protocol: 1 };
});

app.post("/v1/sync/push", async (req, reply) => {
  const bodyText = req.body === undefined ? "" : JSON.stringify(req.body);
  const who = auth(req, bodyText);
  if (!who) return reply.code(401).send({ error: "assinatura inválida" });
  const ops = req.body?.operations;
  if (!Array.isArray(ops) || ops.length < 1 || ops.length > MAX_BATCH) return reply.code(400).send({ error: "lote deve conter 1 a 50 operações" });
  for (const op of ops) {
    const error = validateOperation(op, who.companyId, who.deviceId);
    if (error) return reply.code(400).send({ error, opId: op?.opId || null });
  }

  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    await client.query("INSERT INTO mcb_sync_heads(company_id,seq) VALUES($1,0) ON CONFLICT(company_id) DO NOTHING", [who.companyId]);
    await client.query("SELECT seq FROM mcb_sync_heads WHERE company_id=$1 FOR UPDATE", [who.companyId]);
    const accepted = [], duplicates = [];
    for (const op of ops) {
      const prior = await client.query("SELECT seq FROM mcb_sync_ops WHERE company_id=$1 AND op_id=$2", [who.companyId, String(op.opId)]);
      if (prior.rowCount) { duplicates.push({ opId: String(op.opId), seq: Number(prior.rows[0].seq) }); continue; }
      const head = await client.query("UPDATE mcb_sync_heads SET seq=seq+1 WHERE company_id=$1 RETURNING seq", [who.companyId]);
      const seq = Number(head.rows[0].seq);
      await client.query(`INSERT INTO mcb_sync_ops
        (company_id,seq,op_id,device_id,entity,entity_id,field,version_counter,version_device,value,deleted)
        VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10::jsonb,$11)`,
        [who.companyId, seq, String(op.opId), who.deviceId, String(op.entity), String(op.entityId),
         String(op.field), Number(op.version.counter), who.deviceId, JSON.stringify(op.value),
         op.deleted === true]);
      accepted.push({ opId: String(op.opId), seq });
    }
    const h = await client.query("SELECT seq FROM mcb_sync_heads WHERE company_id=$1", [who.companyId]);
    await client.query("COMMIT");
    return { ok: true, accepted, duplicates, head: Number(h.rows[0].seq) };
  } catch (e) {
    await client.query("ROLLBACK");
    req.log.error(e);
    return reply.code(500).send({ error: "falha ao guardar lote" });
  } finally { client.release(); }
});

app.get("/v1/sync/pull", async (req, reply) => {
  const who = auth(req, "");
  if (!who) return reply.code(401).send({ error: "assinatura inválida" });
  const since = Math.max(0, Number(req.query.since || 0));
  if (!Number.isSafeInteger(since)) return reply.code(400).send({ error: "cursor inválido" });
  const limit = Math.min(500, Math.max(1, Number(req.query.limit || 200)));
  const result = await pool.query(`
    SELECT seq,op_id,device_id,entity,entity_id,field,version_counter,version_device,value,deleted,created_at
    FROM mcb_sync_ops WHERE company_id=$1 AND seq>$2 AND device_id<>$3
    ORDER BY seq ASC LIMIT $4`, [who.companyId, since, who.deviceId, limit]);
  const head = await pool.query("SELECT seq FROM mcb_sync_heads WHERE company_id=$1", [who.companyId]);
  const operations = result.rows.map(r => ({
    seq: Number(r.seq), opId: r.op_id, deviceId: r.device_id, entity: r.entity,
    entityId: r.entity_id, field: r.field,
    version: { counter: Number(r.version_counter), deviceId: r.version_device },
    value: r.value, deleted: r.deleted, timestamp: r.created_at
  }));
  const nextSeq = result.rowCount ? Number(result.rows[result.rowCount - 1].seq) : since;
  return { ok: true, operations, nextSeq, head: Number(head.rows[0]?.seq || 0), hasMore: result.rowCount === limit };
});

app.setErrorHandler((error, req, reply) => {
  req.log.error(error);
  const status = error.statusCode === 413 ? 413 : 500;
  reply.code(status).send({ error: status === 413 ? "pedido demasiado grande" : "erro interno" });
});

const port = Number(process.env.PORT || 8080);
try {
  await schema();
  await app.listen({ host: "0.0.0.0", port });
} catch (error) {
  app.log.error(error);
  process.exit(1);
}
