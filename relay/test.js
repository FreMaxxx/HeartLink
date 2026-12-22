const WebSocket = require('ws');
process.env.ALLOW_ANY = '1';
const { server } = require('./server');
const assert = require('assert');
const KEY = 'TESTKEYTESTKEY1234';
server.listen(0, async () => {
  const port = server.address().port, base = `http://127.0.0.1:${port}`;
  const push = (key, body) => fetch(base + '/push', { method: 'POST', headers: { 'X-Device-Key': key }, body: JSON.stringify(body) });
  try {
    assert.strictEqual((await push('short', {})).status, 404);
    let r = await push(KEY, { online: true, health: 14, max: 20, absorption: 0 });
    assert.deepStrictEqual(await r.json(), { delivered: false });
    // пристрій підключається і одразу отримує останній стан
    const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`, { headers: { 'X-Device-Key': KEY } });
    const msgs = [];
    ws.on('message', (m) => msgs.push(JSON.parse(m)));
    await new Promise((res) => ws.on('open', res));
    await new Promise((res) => setTimeout(res, 100));
    assert.deepStrictEqual(msgs[0], { o: 1, h: 14, m: 20, a: 0 });
    r = await push(KEY, { online: true, health: 6, max: 20, absorption: 4 });
    assert.deepStrictEqual(await r.json(), { delivered: true });
    await new Promise((res) => setTimeout(res, 100));
    assert.deepStrictEqual(msgs[1], { o: 1, h: 6, m: 20, a: 4 });
    // чужий ключ не отримує
    await push('OTHERKEYOTHERKEY1234', { online: true, health: 1 });
    await new Promise((res) => setTimeout(res, 100));
    assert.strictEqual(msgs.length, 2);
    // без ключа WS відхиляється
    await new Promise((res) => { const bad = new WebSocket(`ws://127.0.0.1:${port}/ws`); bad.on('error', res); bad.on('unexpected-response', res); });
    // rate limit
    let last; for (let i = 0; i < 15; i++) last = (await push(KEY, { online: true, health: 5 })).status;
    assert.strictEqual(last, 429);
    console.log('relay tests OK');
    ws.close();
  } catch (e) { console.error('FAIL', e); process.exitCode = 1; }
  server.close(); setTimeout(() => process.exit(), 200);
});
