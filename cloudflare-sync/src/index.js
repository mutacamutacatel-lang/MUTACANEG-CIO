const MAX_BATCH = 50;
const MAX_BODY_BYTES = 32 * 1024;
const MAX_VALUE_BYTES = 16 * 1024;
const IMAGE_KEY = /(^|_)(img|image|imagem|foto|photo|picture|thumbnail|avatar|logo|base64)(_|$)/i;

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" }
  });
}
function constantTimeEqual(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}
function bytesToHex(bytes) {
  return [...new Uint8Array(bytes)].map(x => x.toString(16).padStart(2, "0")).join("");
}
async function hashKey(key, salt) {
  const data = new TextEncoder().encode(salt + ":" + key);
  return bytesToHex(await crypto.subtle.digest("SHA-256", data));
}
async function readBody(request) {
  const text = await request.text();
  if (new TextEncoder().encode(text).byteLength > MAX_BODY_BYTES) throw new Error("BODY_TOO_LARGE");
  return text ? JSON.parse(text) : {};
}
function hasImagePayload(value, depth = 0) {
  if (depth > 12) return true;
  if (typeof value === "string") return /^data:image\//i.test(value) || new TextEncoder().encode(value).byteLength > MAX_VALUE_BYTES;
  if (Array.isArray(value)) return value.some(v => hasImagePayload(v, depth + 1));
  if (value && typeof value === "object") {
    return Object.entries(value).some(([k, v]) => IMAGE_KEY.test(k) || hasImagePayload(v, depth + 1));
  }
  return false;
}
function validateOperation(op, companyId, deviceId) {
  if (!op || typeof op !== "object" || Array.isArray(op)) return "operação inválida";
  const required = ["opId", "entity", "entityId", "field", "version", "value"];
  if (required.some(k => op[k] === undefined || op[k] === null)) return "campos obrigatórios em falta";
  if (String(op.opId).length > 160 || String(op.entity).length > 60 ||
      String(op.entityId).length > 180 || String(op.field).length > 180) return "identificador demasiado longo";
  if (op.companyId && String(op.companyId) !== companyId) return "empresa divergente";
  if (op.deviceId && String(op.deviceId) !== deviceId) return "dispositivo divergente";
  if (!op.version || !Number.isSafeInteger(Number(op.version.counter)) ||
      Number(op.version.counter) < 0 || String(op.version.deviceId || deviceId) !== deviceId) return "versão inválida";
  if (hasImagePayload(op.value)) return "imagens e payloads de imagem não são permitidos";
  if (new TextEncoder().encode(JSON.stringify(op.value)).byteLength > MAX_VALUE_BYTES) return "valor demasiado grande";
  return null;
}
async function authenticate(request, env) {
  const companyId = String(request.headers.get("x-mcb-company") || "");
  const deviceId = String(request.headers.get("x-mcb-device") || "");
  const key = String(request.headers.get("x-mcb-key") || "");
  if (!companyId || companyId.length > 180 || !deviceId || deviceId.length > 180 ||
      key.length < 32 || key.length > 512) return null;
  const row = await env.DB.prepare(
    "SELECT key_salt, key_hash FROM mcb_sync_companies WHERE company_id = ?"
  ).bind(companyId).first();
  if (!row) return null;
  const actual = await hashKey(key, row.key_salt);
  return constantTimeEqual(actual, row.key_hash) ? { companyId, deviceId } : null;
}
async function enrollmentAllowed(request, env) {
  const expected = String(env.MCB_SYNC_ENROLLMENT_KEY || "");
  const supplied = String(request.headers.get("x-mcb-enrollment") || "");
  return expected.length >= 32 && constantTimeEqual(supplied, expected);
}
async function health(env) {
  await env.DB.prepare("SELECT 1 AS ok").first();
  return json({ ok: true, service: "MUTACABIZ-SYNC", database: "connected", protocol: 1 });
}
async function enroll(request, env) {
  if (!(await enrollmentAllowed(request, env))) return json({ error: "código de activação inválido" }, 401);
  const body = await readBody(request);
  const { companyId, deviceId, companyKey, role } = body || {};
  if (role !== "ADMIN" || !companyId || String(companyId).length > 180 ||
      !deviceId || String(deviceId).length > 180 || typeof companyKey !== "string" ||
      companyKey.length < 32 || companyKey.length > 512) {
    return json({ error: "enrollment requer dispositivo ADMIN e chave válida da empresa" }, 400);
  }
  const saltBytes = crypto.getRandomValues(new Uint8Array(16));
  const salt = bytesToHex(saltBytes);
  const keyHash = await hashKey(companyKey, salt);
  try {
    await env.DB.prepare(
      "INSERT INTO mcb_sync_companies(company_id,key_salt,key_hash) VALUES(?,?,?)"
    ).bind(String(companyId), salt, keyHash).run();
    return json({ ok: true, enrolled: true }, 201);
  } catch (error) {
    if (String(error).includes("UNIQUE")) return json({ error: "empresa já registada; não substituir a chave automaticamente" }, 409);
    throw error;
  }
}
async function push(request, env) {
  const who = await authenticate(request, env);
  if (!who) return json({ error: "empresa/dispositivo não autenticado" }, 401);
  const body = await readBody(request);
  const ops = body?.operations;
  if (!Array.isArray(ops) || ops.length < 1 || ops.length > MAX_BATCH)
    return json({ error: "lote deve conter 1 a 50 operações" }, 400);
  for (const op of ops) {
    const error = validateOperation(op, who.companyId, who.deviceId);
    if (error) return json({ error, opId: op?.opId || null }, 400);
  }
  const statements = ops.map(op => env.DB.prepare(`
    INSERT INTO mcb_sync_ops
      (company_id,op_id,device_id,entity,entity_id,field,version_counter,version_device,value_json,deleted)
    VALUES(?,?,?,?,?,?,?,?,?,?)
    ON CONFLICT(company_id,op_id) DO NOTHING
    RETURNING seq, op_id
  `).bind(
    who.companyId, String(op.opId), who.deviceId, String(op.entity), String(op.entityId),
    String(op.field), Number(op.version.counter), who.deviceId, JSON.stringify(op.value),
    op.deleted === true ? 1 : 0
  ));
  const results = await env.DB.batch(statements);
  const accepted = [], duplicates = [];
  for (let i = 0; i < results.length; i++) {
    const row = results[i]?.results?.[0];
    if (row) accepted.push({ opId: String(ops[i].opId), seq: Number(row.seq) });
    else {
      const prior = await env.DB.prepare(
        "SELECT seq FROM mcb_sync_ops WHERE company_id=? AND op_id=?"
      ).bind(who.companyId, String(ops[i].opId)).first();
      duplicates.push({ opId: String(ops[i].opId), seq: Number(prior?.seq || 0) });
    }
  }
  const head = await env.DB.prepare(
    "SELECT COALESCE(MAX(seq),0) AS seq FROM mcb_sync_ops WHERE company_id=?"
  ).bind(who.companyId).first();
  return json({ ok: true, accepted, duplicates, head: Number(head?.seq || 0) });
}
async function pull(request, env) {
  const who = await authenticate(request, env);
  if (!who) return json({ error: "empresa/dispositivo não autenticado" }, 401);
  const url = new URL(request.url);
  const since = Number(url.searchParams.get("since") || 0);
  if (!Number.isSafeInteger(since) || since < 0) return json({ error: "cursor inválido" }, 400);
  const rawLimit = Number(url.searchParams.get("limit") || 200);
  if (!Number.isFinite(rawLimit)) return json({ error: "limite inválido" }, 400);
  const limit = Math.min(500, Math.max(1, Math.trunc(rawLimit)));
  const result = await env.DB.prepare(`
    SELECT seq,op_id,device_id,entity,entity_id,field,version_counter,version_device,
           value_json,deleted,created_at
    FROM mcb_sync_ops
    WHERE company_id=? AND seq>? AND device_id<>?
    ORDER BY seq ASC LIMIT ?
  `).bind(who.companyId, since, who.deviceId, limit).all();
  const head = await env.DB.prepare(
    "SELECT COALESCE(MAX(seq),0) AS seq FROM mcb_sync_ops WHERE company_id=?"
  ).bind(who.companyId).first();
  const rows = result.results || [];
  const operations = rows.map(r => ({
    seq: Number(r.seq), opId: r.op_id, deviceId: r.device_id, entity: r.entity,
    entityId: r.entity_id, field: r.field,
    version: { counter: Number(r.version_counter), deviceId: r.version_device },
    value: r.value_json == null ? null : JSON.parse(r.value_json),
    deleted: Boolean(r.deleted), timestamp: r.created_at
  }));
  const nextSeq = rows.length ? Number(rows[rows.length - 1].seq) : since;
  return json({ ok: true, operations, nextSeq, head: Number(head?.seq || 0), hasMore: rows.length === limit });
}
export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      if (request.method === "GET" && url.pathname === "/health") return await health(env);
      if (request.method === "POST" && url.pathname === "/v1/company/enroll") return await enroll(request, env);
      if (request.method === "POST" && url.pathname === "/v1/sync/push") return await push(request, env);
      if (request.method === "GET" && url.pathname === "/v1/sync/pull") return await pull(request, env);
      return json({ error: "rota não encontrada" }, 404);
    } catch (error) {
      if (error?.message === "BODY_TOO_LARGE") return json({ error: "pedido demasiado grande" }, 413);
      if (error instanceof SyntaxError) return json({ error: "JSON inválido" }, 400);
      return json({ error: "erro interno" }, 500);
    }
  }
};
