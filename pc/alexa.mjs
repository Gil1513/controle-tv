// Voz para a Alexa do Fire TV pelo mesmo canal do aplicativo oficial da Amazon.
// Protocolo documentado pela comunidade: hms-homelab/hms-firetv, LibreControl/fire-tv e allenbina/ha-firetv-voice.
import http from 'node:http';
import tls from 'node:tls';
import { randomBytes } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';

const ARQUIVO = join(homedir(), '.controle-tv', 'alexa.json');
const CHAVE_PUBLICA = '0987654321'; // valor fixo e público do protocolo; quem autoriza é o token do pareamento
const pausa = ms => new Promise(r => setTimeout(r, ms));

// quadro WebSocket do cliente: sempre com máscara
export function quadro(tipo, dados, mascara = randomBytes(4)) {
  if (dados.length > 65535) throw new Error('quadro grande demais');
  const curto = dados.length < 126, h = Buffer.alloc(curto ? 2 : 4);
  h[0] = 0x80 | tipo; h[1] = 0x80 | (curto ? dados.length : 126);
  if (!curto) h.writeUInt16BE(dados.length, 2);
  return Buffer.concat([h, mascara, Buffer.from(dados.map((b, i) => b ^ mascara[i % 4]))]);
}

async function pareados() {
  try { return JSON.parse(await readFile(ARQUIVO, 'utf8')); }
  catch (e) { if (e.code === 'ENOENT') return {}; throw e; }
}
async function guardar(ip, dado) {
  const t = await pareados();
  if (dado) t[ip] = dado; else delete t[ip];
  await mkdir(dirname(ARQUIVO), { recursive: true });
  await writeFile(ARQUIVO, JSON.stringify(t), { mode: 0o600 });
}

// O Fire TV usa certificado próprio: confia no do pareamento e recusa qualquer outro depois
function conectar(ip, porta, cert) {
  return new Promise((ok, no) => {
    const s = tls.connect({ host: ip, port: porta, rejectUnauthorized: false, ALPNProtocols: ['http/1.1'] });
    s.setTimeout(6000, () => s.destroy(new Error('tempo esgotado')));
    s.once('error', no);
    s.once('secureConnect', () => {
      const atual = s.getPeerCertificate().fingerprint256;
      if (cert && cert !== atual) { s.destroy(); no(new Error('certificado diferente do pareado')); return; }
      s.off('error', no); s.on('error', () => {}); // a falha aparece em quem usa a conexão
      ok(Object.assign(s, { cert: atual }));
    });
  });
}
async function acordar(ip, cert) {
  try { return await conectar(ip, 8080, cert); }
  catch (e) { if (e.code !== 'ECONNREFUSED') throw e; }
  await new Promise((ok, no) => {
    const q = http.request({ host: ip, port: 8009, path: '/apps/FireTVRemote', method: 'POST', timeout: 5000, headers: { 'Content-Type': 'text/plain; charset=utf-8', 'Content-Length': 0 } }, r => { r.resume(); ok(); });
    q.on('timeout', () => q.destroy(new Error('tempo esgotado'))); q.on('error', no); q.end();
  });
  for (let i = 0; ; i++) {
    await pausa(300);
    try { return await conectar(ip, 8080, cert); } catch (e) { if (i > 25 || e.code !== 'ECONNREFUSED') throw e; }
  }
}
async function pedir(ip, caminho, { corpo, token, cert, metodo = 'POST' } = {}) {
  const s = await acordar(ip, cert), dados = corpo ? JSON.stringify(corpo) : '';
  return new Promise((ok, no) => {
    const q = http.request({
      createConnection: () => s, host: ip, method: metodo, path: '/v1/FireTV' + caminho,
      headers: { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(dados), 'X-Api-Key': CHAVE_PUBLICA, Connection: 'close', ...(token && { 'X-Client-Token': token }) },
    }, r => {
      let b = ''; r.setEncoding('utf8');
      r.on('data', d => { b += d; if (b.length > 65536) q.destroy(new Error('resposta grande demais')); });
      r.on('end', () => { s.destroy(); ok({ status: r.statusCode, corpo: b, cert: s.cert }); });
    });
    q.on('error', no); q.end(dados);
  });
}

let voz = null; // { ip, p, s }
async function abrirVoz(ip) {
  const p = (await pareados())[ip];
  if (!p) return 401;
  await fecharVoz();
  const r = await pedir(ip, '/voiceCommand?action=start', p);
  if (r.status === 401 || r.status === 403) { await guardar(ip, null); return 401; }
  if (r.status >= 300) throw new Error('HTTP ' + r.status);
  const s = await conectar(ip, 9090, p.cert);
  await new Promise((ok, no) => {
    let b = '';
    const ler = d => {
      b += d.toString('latin1');
      if (!b.includes('\r\n\r\n')) return;
      s.off('data', ler);
      /^HTTP\/1\.1 101 /.test(b) ? ok() : no(new Error('voz recusada: ' + b.split('\r\n')[0]));
    };
    s.on('data', ler); s.once('close', () => no(new Error('conexão encerrada')));
    s.write(`GET / HTTP/1.1\r\nHost: ${ip}:9090\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: ${randomBytes(16).toString('base64')}\r\nSec-WebSocket-Version: 13\r\nX-Api-Key: ${CHAVE_PUBLICA}\r\nX-Client-Token: ${p.token}\r\n\r\n`);
  });
  s.setTimeout(0); s.resume();
  voz = { ip, p, s };
  return 200;
}
async function fecharVoz() {
  if (!voz) return;
  const { ip, p, s } = voz; voz = null;
  s.end(quadro(8, Buffer.from([0x03, 0xe8]))); // 1000: fim normal, encerra a frase
  await Promise.race([new Promise(r => s.once('close', r)), pausa(800)]);
  s.destroy();
  await pedir(ip, '/voiceCommand?action=stop', p);
}

const ACOES = {
  // já deixa o canal acordado, para a voz abrir rápido
  async estado(ip) { const p = (await pareados())[ip]; if (!p) return 401; (await acordar(ip, p.cert)).destroy(); return 200; },
  async pin(ip) { const r = await pedir(ip, '/pin/display', { corpo: { friendlyName: 'Controle da TV' } }); return r.status < 300 ? 200 : 0; },
  async parear(ip, pin) {
    const r = await pedir(ip, '/pin/verify', { corpo: { pin } });
    const token = r.status < 300 ? JSON.parse(r.corpo).description : '';
    if (!token || !/^[\x21-\x7e]{1,500}$/.test(token)) return 403;
    await guardar(ip, { token, cert: r.cert });
    return 200;
  },
  inicio: abrirVoz,
  async audio(ip, base64) { if (!voz || voz.ip !== ip || voz.s.destroyed) return 0; voz.s.write(quadro(2, Buffer.from(base64, 'base64'))); return 200; },
  async fim() { await fecharVoz(); return 200; },
};
export const pedidoValido = (acao, valor) => Object.hasOwn(ACOES, acao)
  && (acao === 'parear' ? /^\d{4,6}$/.test(valor) : acao === 'audio' ? typeof valor === 'string' && valor.length <= 12000 && /^[A-Za-z0-9+/]+=*$/.test(valor) : true);

let fila = Promise.resolve();
// status: 200 ok, 401 falta parear, 403 código errado, 0 sem resposta
export function alexa(ip, acao, valor) {
  return fila = fila.then(async () => {
    try { return { status: await ACOES[acao](ip, valor) }; }
    catch (e) { console.error('Alexa:', e.message); return { status: 0 }; }
  });
}
