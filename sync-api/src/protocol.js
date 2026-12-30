import crypto from "node:crypto";

export const MAX_BATCH = 50;
export const MAX_BODY_BYTES = 32 * 1024;
export const MAX_VALUE_BYTES = 16 * 1024;
const IMAGE_KEY = /(^|_)(img|image|imagem|foto|photo|picture|thumbnail|avatar|logo|base64)(_|$)/i;

export function canonical(method, path, timestamp, body = "") {
  return [method.toUpperCase(), path, String(timestamp), body].join("\n");
}

export function verifySignature({ method, path, timestamp, body, key, signature }) {
  if (!key || !signature || !/^\d{10,13}$/.test(String(timestamp))) return false;
  const ms = String(timestamp).length === 10 ? Number(timestamp) * 1000 : Number(timestamp);
  if (!Number.isFinite(ms) || Math.abs(Date.now() - ms) > 5 * 60 * 1000) return false;
  const expected = crypto.createHmac("sha256", key)
    .update(canonical(method, path, timestamp, body)).digest();
  let supplied;
  try { supplied = Buffer.from(String(signature), "hex"); } catch { return false; }
  return supplied.length === expected.length && crypto.timingSafeEqual(supplied, expected);
}

function hasImagePayload(value, depth = 0) {
  if (depth > 12) return true;
  if (typeof value === "string") return /^data:image\//i.test(value) || value.length > MAX_VALUE_BYTES;
  if (Array.isArray(value)) return value.some(v => hasImagePayload(v, depth + 1));
  if (value && typeof value === "object") {
    return Object.entries(value).some(([k, v]) => IMAGE_KEY.test(k) || hasImagePayload(v, depth + 1));
  }
  return false;
}

export function validateOperation(op, companyId, deviceId) {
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
  const bytes = Buffer.byteLength(JSON.stringify(op.value));
  if (bytes > MAX_VALUE_BYTES) return "valor demasiado grande";
  return null;
}
