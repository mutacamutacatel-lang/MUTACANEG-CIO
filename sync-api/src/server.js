import Fastify from "fastify";
import websocket from "@fastify/websocket";

const app = Fastify({ logger: true, bodyLimit: 16 * 1024 });
await app.register(websocket);

const PORT = Number(process.env.PORT || 8080);
const WINDOW_MS = 24 * 60 * 60 * 1000;
const DEVICE_BUDGET = 100 * 1024 * 1024;
const MAX_FRAME = 16 * 1024;
const HEARTBEAT_MS = 2_000;
const DEAD_AFTER_MS = 4_500;
const rooms = new Map();
const budgets = new Map();
const sockets = new Map();

function roomPeers(room) { return rooms.get(room) || new Set(); }
function charge(peer, bytes) {
  const now = Date.now();
  let b = budgets.get(peer.deviceKey);
  if (!b || now - b.startedAt >= WINDOW_MS) {
    b = { startedAt: now, used: 0 };
    budgets.set(peer.deviceKey, b);
  }
  if (b.used + bytes > DEVICE_BUDGET) return false;
  b.used += bytes;
  return true;
}
function send(ws, payload) {
  if (ws.readyState !== 1) return false;
  const wire = JSON.stringify(payload);
  const peer = sockets.get(ws);
  if (!peer || !charge(peer, Buffer.byteLength(wire))) {
    try { ws.close(4008, "limite diário de dados atingido"); } catch {}
    return false;
  }
  ws.send(wire);
  return true;
}
function broadcast(room, except, payload) {
  for (const ws of roomPeers(room)) if (ws !== except) send(ws, payload);
}
function validId(v) {
  return typeof v === "string" && v.length > 0 && v.length <= 128 && /^[a-zA-Z0-9._:-]+$/.test(v);
}
function cleanFrame(frame) {
  if (!frame || typeof frame !== "object" || Array.isArray(frame)) return false;
  const raw = JSON.stringify(frame);
  if (Buffer.byteLength(raw) > MAX_FRAME) return false;
  if (/"(?:image|imagem|photo|foto|avatar|logo|base64|dataUrl|html|pageHtml)"\s*:/i.test(raw) || /data:image\//i.test(raw)) return false;
  return true;
}

app.get("/health", async () => ({
  ok: true, service: "MUTACABIZ-RELAY", mode: "stateless-relay",
  persistentStorage: false, deviceBudgetBytesPerDay: DEVICE_BUDGET
}));

app.get("/v1/relay", { websocket: true }, (socket) => {
  let peer = null;
  socket.isAlive = true;
  socket.lastSeenAt = Date.now();
  socket.on("pong", () => { socket.isAlive = true; socket.lastSeenAt = Date.now(); });
  socket.on("message", (raw) => {
    const incomingBytes = raw.length;
    socket.lastSeenAt = Date.now();
    if (incomingBytes > MAX_FRAME) return socket.close(1009, "quadro demasiado grande");
    if (peer && !charge(peer, incomingBytes)) return socket.close(4008, "limite diário de dados atingido");
    let frame;
    try { frame = JSON.parse(raw.toString()); } catch { return socket.close(1007, "JSON inválido"); }

    if (!peer) {
      if (frame.type !== "hello" || !validId(frame.company) || !validId(frame.device) ||
          typeof frame.roomToken !== "string" || !/^[a-f0-9]{64}$/.test(frame.roomToken)) {
        return socket.close(4001, "identificação inválida");
      }
      peer = { company: frame.company, device: frame.device, room: frame.roomToken,
        deviceKey: frame.roomToken + ":" + frame.device };
      sockets.set(socket, peer);
      if (!rooms.has(peer.room)) rooms.set(peer.room, new Set());
      rooms.get(peer.room).add(socket);
      send(socket, { type: "hello:ok", heartbeatMs: HEARTBEAT_MS,
        budgetBytesPerDay: DEVICE_BUDGET, storage: "none" });
      broadcast(peer.room, socket, { type: "presence:online", device: peer.device });
      broadcast(peer.room, socket, { type: "presence:request", from: peer.device });
      return;
    }

    if (!cleanFrame(frame) || typeof frame.type !== "string")
      return send(socket, { type: "error", code: "INVALID_OR_FORBIDDEN_PAYLOAD" });
    if (frame.type === "ping") return send(socket, { type: "pong", at: Date.now() });
    const allowed = new Set(["presence:request", "showcase:announce", "showcase:heartbeat", "showcase:withdraw",
      "message:deliver", "sms:deliver", "comment:deliver", "like:deliver", "delivery:ack"]);
    if (!allowed.has(frame.type)) return send(socket, { type: "error", code: "UNKNOWN_EVENT" });
    broadcast(peer.room, socket, { ...frame, from: peer.device, relayAt: Date.now() });
  });

  socket.on("close", () => {
    if (!peer) return;
    const set = rooms.get(peer.room);
    if (set) { set.delete(socket); if (!set.size) rooms.delete(peer.room); }
    sockets.delete(socket);
    broadcast(peer.room, null, { type: "presence:offline", device: peer.device });
  });
  socket.on("error", () => {});
});

const heartbeat = setInterval(() => {
  for (const [socket] of sockets) {
    if (socket.readyState !== 1) continue;
    if (!socket.isAlive || Date.now() - socket.lastSeenAt > DEAD_AFTER_MS) { try { socket.terminate(); } catch {} continue; }
    socket.isAlive = false;
    try { socket.ping(); } catch { try { socket.terminate(); } catch {} }
  }
}, HEARTBEAT_MS);
heartbeat.unref();
app.addHook("onClose", async () => clearInterval(heartbeat));

try { await app.listen({ host: "0.0.0.0", port: PORT }); }
catch (error) { app.log.error(error); process.exit(1); }
