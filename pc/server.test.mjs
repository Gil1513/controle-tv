import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { isPrivateIp, isAllowed, createApp } from './server.mjs';

test('aceita somente IPv4 de rede local', () => {
  for (const ip of ['192.168.15.49', '10.0.0.2', '172.16.0.1', '172.31.255.254']) assert.equal(isPrivateIp(ip), true, ip);
  for (const ip of ['8.8.8.8', '127.0.0.1', '172.32.0.1', '192.168.1.256', '192.168.1', 'tv.example', '192.168.1.1@8.8.8.8', '', null]) assert.equal(isPrivateIp(ip), false, String(ip));
});
test('aceita somente os caminhos usados pelo controle', () => {
  assert.equal(isAllowed('GET', 'audio/volume'), true);
  assert.equal(isAllowed('POST', 'input/key'), true);
  assert.equal(isAllowed('POST', 'audio/volume'), true);
  assert.equal(isAllowed('POST', 'system'), false);
  assert.equal(isAllowed('POST', 'sources/current'), false);
  assert.equal(isAllowed('GET', '../6/system'), false);
  assert.equal(isAllowed('DELETE', 'input/key'), false);
});

let app, tv, port, seen = [];
before(async () => {
  tv = http.createServer((q, r) => { let b = ''; q.on('data', d => b += d).on('end', () => { seen.push([q.method, q.url, b]); r.end('{"current":22}'); }); });
  await new Promise(r => tv.listen(0, '127.0.0.1', r));
  // a TV falsa substitui apenas o endereço de rede
  app = createApp({ resolve: () => ({ host: '127.0.0.1', port: tv.address().port }) });
  await new Promise(r => app.listen(0, '127.0.0.1', r));
  port = app.address().port;
});
after(() => { app.close(); tv.close(); });

const call = (body, headers = {}, path = '/api/tv') => new Promise((ok, no) => {
  const q = http.request({ host: '127.0.0.1', port, path, method: 'POST', headers: { 'X-Controle': '1', ...headers } }, r => {
    let b = ''; r.on('data', d => b += d).on('end', () => ok({ status: r.statusCode, body: b }));
  });
  q.on('error', no); q.end(JSON.stringify(body));
});
const key = { ip: '192.168.15.49', method: 'POST', path: 'input/key', body: { key: 'Mute' } };

test('repassa o comando para a TV', async () => {
  const r = await call(key);
  assert.equal(r.status, 200);
  assert.deepEqual(JSON.parse(r.body), { status: 200, body: '{"current":22}' });
  assert.deepEqual(seen.at(-1), ['POST', '/1/input/key', '{"key":"Mute"}']);
});
test('recusa outro site, outro Host, IP público e JSON inválido', async () => {
  const n = seen.length;
  assert.equal((await call(key, { 'X-Controle': '' })).status, 403);
  assert.equal((await call(key, { Host: 'invasor.example' })).status, 403);
  assert.equal((await call({ ...key, ip: '8.8.8.8' })).status, 400);
  assert.equal((await call(null)).status, 400);
  assert.equal((await call({ ip: '192.168.15.11', acao: 'key', valor: 'Home' }, { 'X-Controle': '' }, '/api/fire')).status, 403);
  assert.equal((await call({ ip: '8.8.8.8', acao: 'key', valor: 'Home' }, {}, '/api/fire')).status, 400);
  assert.equal((await call({ ip: '192.168.15.11', acao: 'shell', valor: 'ls' }, {}, '/api/fire')).status, 400);
  assert.equal((await call({ ip: '192.168.15.11', acao: 'inicio' }, { 'X-Controle': '' }, '/api/alexa')).status, 403);
  assert.equal((await call({ ip: '8.8.8.8', acao: 'inicio' }, {}, '/api/alexa')).status, 400);
  assert.equal((await call({ ip: '192.168.15.11', acao: 'shell' }, {}, '/api/alexa')).status, 400);
  assert.equal(seen.length, n);
});
