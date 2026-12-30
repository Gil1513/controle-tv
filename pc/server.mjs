// Serve a interface neste computador e repassa os comandos para a TV.
import http from 'node:http';
import os from 'node:os';
import { readFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { alexa, pedidoValido } from './alexa.mjs';
import { comando, fire } from './fire.mjs';

const UI = new URL('../ui/index.html', import.meta.url);
const TV_PORT = 1925;
const GET = new Set(['system', 'audio/volume', 'sources/current', 'ambilight/processed']);
const POST = new Set(['input/key', 'audio/volume']);

export function isPrivateIp(ip) {
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip ?? '');
  if (!m) return false;
  const [a, b, c, d] = m.slice(1).map(Number);
  if ([a, b, c, d].some(n => n > 255)) return false;
  return a === 10 || (a === 192 && b === 168) || (a === 172 && b >= 16 && b <= 31);
}
export const isAllowed = (method, path) => method === 'GET' ? GET.has(path) : method === 'POST' && POST.has(path);

function askTv({ host, port, base = '/1/' }, method, path, body, timeout = 2500) {
  return new Promise((ok, no) => {
    const data = method === 'POST' ? JSON.stringify(body) : undefined;
    const q = http.request({
      host, port, method, path: base + path, signal: AbortSignal.timeout(timeout),
      headers: data ? { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(data) } : {},
    }, r => {
      let b = '';
      r.setEncoding('utf8');
      r.on('data', d => { b += d; if (b.length > 65536) q.destroy(new Error('resposta grande demais')); });
      r.on('end', () => ok({ status: r.statusCode, body: b }));
      r.on('error', no);
    });
    q.on('error', no);
    q.end(data);
  });
}

async function discover(tipo) {
  const nets = Object.values(os.networkInterfaces()).flat().filter(i => i.family === 'IPv4' && isPrivateIp(i.address));
  const prefixes = new Set(nets.map(i => i.address.replace(/\d+$/, '')));
  const ips = [...prefixes].flatMap(p => Array.from({ length: 254 }, (_, i) => p + (i + 1)));
  const found = await Promise.all(ips.map(async ip => {
    try {
      if (tipo === 'fire') {
        const r = await askTv({ host: ip, port: 60000, base: '/' }, 'GET', 'dd.xml');
        const nome = /<friendlyName>([^<]{1,80})</.exec(r.body)?.[1];
        return nome && /<manufacturer>Amazon</.test(r.body) ? { ip, name: nome } : null;
      }
      const r = await askTv({ host: ip, port: TV_PORT }, 'GET', 'system', null, 2500);
      return r.status === 200 ? { ip, name: String(JSON.parse(r.body).name ?? 'TV') } : null;
    } catch { return null; } // endereço sem TV: esperado na busca
  }));
  return found.filter(Boolean);
}

export function createApp({ resolve = ip => ({ host: ip, port: TV_PORT }) } = {}) {
  return http.createServer(async (req, res) => {
    const send = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
    // Host fixo barra DNS rebinding
    if (!/^(localhost|127\.0\.0\.1)(:\d+)?$/.test(req.headers.host ?? '')) return send(403, { error: 'host' });
    if (req.method === 'GET' && req.url === '/') {
      try {
        const page = await readFile(UI);
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'X-Content-Type-Options': 'nosniff', 'X-Frame-Options': 'DENY' });
        return res.end(page);
      } catch (e) { console.error(e); return send(500, { error: 'interface não encontrada' }); }
    }
    if (req.method !== 'POST') return send(404, { error: 'rota' });
    // cabeçalho próprio impede que outros sites enviem comandos (CSRF)
    if (req.headers['x-controle'] !== '1') return send(403, { error: 'origem' });
    if (!['/api/tv', '/api/fire', '/api/alexa', '/api/discover'].includes(req.url)) return send(404, { error: 'rota' });
    let c;
    try {
      let raw = '';
      for await (const d of req) { raw += d; if (raw.length > 16384) return send(413, { error: 'tamanho' }); }
      c = JSON.parse(raw);
    } catch { return send(400, { error: 'json' }); }
    if (req.url === '/api/discover') return send(200, await discover(c?.tipo));
    if (req.url === '/api/fire') {
      const cmd = c && isPrivateIp(c.ip) ? comando(c.acao, c.valor) : null;
      return cmd ? send(200, await fire(c.ip, cmd)) : send(400, { error: 'pedido recusado' });
    }
    if (req.url === '/api/alexa') {
      return c && isPrivateIp(c.ip) && pedidoValido(c.acao, c.valor) ? send(200, await alexa(c.ip, c.acao, c.valor)) : send(400, { error: 'pedido recusado' });
    }
    if (!c || !isPrivateIp(c.ip) || !isAllowed(c.method, c.path)) return send(400, { error: 'pedido recusado' });
    try { send(200, await askTv(resolve(c.ip), c.method, c.path, c.body ?? {})); }
    catch (e) { send(502, { error: e.code ?? e.name }); }
  });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.PORT ?? 4925);
  createApp().listen(port, '127.0.0.1', () => console.log(`Controle aberto em http://localhost:${port}`));
}
