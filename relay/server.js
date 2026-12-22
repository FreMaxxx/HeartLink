// HeartLink relay: плагін (HTTPS POST /push) -> relay -> ESP8266 (WebSocket /ws)
// Запускати за reverse-proxy з TLS (Caddy/nginx), який проксує HTTP+WebSocket на PORT.
const http = require('http');
const fs = require('fs');
const { WebSocketServer } = require('ws');

const PORT = parseInt(process.env.PORT || '8080', 10);
const KEYS_FILE = process.env.KEYS_FILE || './keys.json';
const ALLOW_ANY = process.env.ALLOW_ANY === '1'; // лише для розробки
const KEY_RE = /^[A-Za-z0-9]{16,64}$/;
const RATE_PER_SEC = 10;

let allowed = new Set();
function loadKeys() {
  try {
    allowed = new Set(JSON.parse(fs.readFileSync(KEYS_FILE, 'utf8')));
    console.log(`keys loaded: ${allowed.size}`);
  } catch (e) {
    console.warn('keys file not loaded:', e.message);
  }
}
loadKeys();
fs.watchFile(KEYS_FILE, { interval: 5000 }, loadKeys); // нові ключі підхоплюються без рестарту

const isValidKey = (k) => typeof k === 'string' && KEY_RE.test(k) && (ALLOW_ANY || allowed.has(k));

const devices = new Map(); // key -> ws
const lastState = new Map(); // key -> string
const buckets = new Map(); // key -> {t, n}

function rateOk(key) {
  const now = Date.now();
  let b = buckets.get(key);
  if (!b || now - b.t >= 1000) { b = { t: now, n: 0 }; buckets.set(key, b); }
  return ++b.n <= RATE_PER_SEC;
}

function readBody(req, limit, cb) {
  let size = 0; const chunks = [];
  req.on('data', (c) => {
    size += c.length;
    if (size > limit) { req.destroy(); return; }
    chunks.push(c);
  });
  req.on('end', () => cb(Buffer.concat(chunks).toString('utf8')));
}

const server = http.createServer((req, res) => {
  const reply = (code, body = '') => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(body); };

  if (req.method === 'GET' && req.url === '/health') return reply(200, '{"ok":true}');

  if (req.method === 'POST' && req.url === '/push') {
    const key = req.headers['x-device-key'];
    if (!isValidKey(key)) return reply(404, '{"error":"unknown device"}');
    if (!rateOk(key)) return reply(429, '{"error":"rate limit"}');
    return readBody(req, 1024, (raw) => {
      let j;
      try { j = JSON.parse(raw); } catch { return reply(400, '{"error":"bad json"}'); }
      // пропускаємо лише очікувані поля, чисті числа/булеві
      const msg = JSON.stringify({
        o: j.online ? 1 : 0,
        h: Math.max(0, Math.min(2048, Number(j.health) || 0)),
        m: Math.max(1, Math.min(2048, Number(j.max) || 20)),
        a: Math.max(0, Math.min(2048, Number(j.absorption) || 0)),
      });
      lastState.set(key, msg);
      const ws = devices.get(key);
      const delivered = ws && ws.readyState === 1;
      if (delivered) ws.send(msg);
      reply(200, JSON.stringify({ delivered: !!delivered }));
    });
  }
  reply(404, '{"error":"not found"}');
});

const wss = new WebSocketServer({ noServer: true, maxPayload: 256 });
server.on('upgrade', (req, socket, head) => {
  const u = new URL(req.url, 'http://x');
  const key = req.headers['x-device-key'] || u.searchParams.get('key');
  if (u.pathname !== '/ws' || !isValidKey(key)) {
    socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); socket.destroy(); return;
  }
  wss.handleUpgrade(req, socket, head, (ws) => {
    const old = devices.get(key);
    if (old) old.terminate();
    devices.set(key, ws);
    ws.isAlive = true;
    ws.on('pong', () => { ws.isAlive = true; });
    ws.on('error', () => {});
    ws.on('close', () => { if (devices.get(key) === ws) devices.delete(key); });
    const last = lastState.get(key);
    if (last) ws.send(last);
  });
});

setInterval(() => {
  for (const ws of devices.values()) {
    if (!ws.isAlive) { ws.terminate(); continue; }
    ws.isAlive = false; ws.ping();
  }
}, 20000);

if (require.main === module) {
  server.listen(PORT, () => console.log(`HeartLink relay on :${PORT}`));
}
module.exports = { server };
