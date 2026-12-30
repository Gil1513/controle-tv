// Controla o Fire TV pelo adb, com uma única sessão de shell aberta para as teclas responderem rápido.
import { spawn, execFile } from 'node:child_process';
import { join } from 'node:path';
import { promisify } from 'node:util';

const run = promisify(execFile);
const ADB = process.env.ANDROID_HOME ? join(process.env.ANDROID_HOME, 'platform-tools', 'adb') : 'adb';

// nome: [código do controle físico, código Android usado se o controle não estiver pareado]
const TECLAS = new Map(Object.entries({
  CursorUp: [103, 19], CursorDown: [108, 20], CursorLeft: [105, 21], CursorRight: [106, 22], Confirm: [96, 23],
  Back: [158, 4], Home: [172, 3], Options: [139, 82], PlayPause: [164, 85], Rewind: [168, 89], FastForward: [208, 90],
  Delete: [0, 67], Enter: [0, 66],
}));
const SINAIS = { ' ': 'SPACE', '.': 'PERIOD', ',': 'COMMA', '-': 'MINUS', '@': 'AT', '/': 'SLASH' };

// "input" do Android leva 2 s por tecla; escrever no controle físico leva 0,1 s
// nomes com _ porque o shell do Android reserva atalhos de uma letra, como "r"
export const INICIO = [
  "_r(){ E=$(getevent -pl 2>/dev/null </dev/null | grep -B1 'Amazon Fire TV Remote' | head -1 | sed 's/.*: //'); }",
  '_s(){ sendevent $E 1 $1 $2; sendevent $E 0 0 0; }',
  '_d(){ [ -c "$E" ] || _r; [ -c "$E" ] && _s $1 1; }',
  '_u(){ [ -c "$E" ] && _s $1 0; }',
  '_k(){ [ -c "$E" ] || _r; if [ $1 != 0 ] && [ -c "$E" ]; then _s $1 1; _s $1 0; else input keyevent $2 </dev/null; fi; }',
  '_f(){ dumpsys window </dev/null | grep mCurrentFocus | grep -q TextSearch; }',
  // apaga até 40 letras
  "_c(){ { printf '%s\\n' 'type= raw events' 'count= 1' 'speed= 1.0' 'start data >>'; for i in 1 2 3 4 5 6 7 8 9 10; do printf '%s\\n' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)'; done; } > /data/local/tmp/ctv.txt; monkey -f /data/local/tmp/ctv.txt 1 >/dev/null 2>&1 </dev/null; rm -f /data/local/tmp/ctv.txt; }",
  // abre a busca da tela inicial e só devolve sucesso se ela abriu mesmo
  '_b(){ _f && { _c; return 0; }; _k 172 3; sleep 2; _k 105 21; sleep 2; _k 108 20; sleep 1; _k 96 23; sleep 2; _f; }',
  // perfis: _t lê a tela com textos, _p abre o seletor, _l lista, _e escolhe; _a lista aplicativos, _o abre um
  "_t(){ uiautomator dump /data/local/tmp/ctv$1.xml >/dev/null 2>&1 </dev/null; tr '>' '\\n' </data/local/tmp/ctv$1.xml 2>/dev/null; rm -f /data/local/tmp/ctv$1.xml; }",
  // _g lê onde está o foco (0,06 s; não traz textos), _i em qual perfil ele está, _c1 quantos há; _w lê e guarda os nomes (leva uns 5 s)
  "_g(){ G=$(dumpsys activity com.amazon.tv.launcher </dev/null); }",
  "_f1(){ printf '%s\\n' \"$G\" | grep 'id/profile_icon}' | grep -q ' [P.]F'; }",
  "_c1(){ printf '%s\\n' \"$G\" | grep -c 'id/profile_group}'; }",
  "_i(){ printf '%s\\n' \"$G\" | grep 'id/profile_group}' | grep -n ' [P.]F' | head -1 | cut -d: -f1; }",
  "_w(){ T=$(_t); printf '%s\\n' \"$T\" | grep -E 'id/(avatar|profile_name)\"' | grep -A1 'id/avatar\"' | grep 'id/profile_name\"' | sed 's/.* text=\"\\([^\"]*\\)\".*/\\1/' > /data/local/tmp/ctv_nomes; [ -s /data/local/tmp/ctv_nomes ]; }",
  "_o1(){ grep -nxF -- \"$1\" /data/local/tmp/ctv_nomes | head -1 | cut -d: -f1; }",
  "_p(){ _k 172 3; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do sleep 0.3; _g; case \"$G\" in *id/profile_group*) ;; *mResumed=true*id/profile_icon*) break;; esac; done; sleep 0.1; for i in 1 2 3; do _k 105 21; sleep 0.12; done; for i in 1 2 3 4 5 6 7 8 9 10; do _g; _f1 && break; _k 105 21; sleep 0.15; done; _f1 || return 1; _k 96 23; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do sleep 0.3; _g; [ $(_c1) -gt 0 ] && break; done; for i in 1 2 3 4 5 6; do [ -n \"$(_i)\" ] && return 0; [ $(_c1) -gt 0 ] || return 1; _k 108 20; sleep 0.25; _g; done; return 1; }",
  "_l(){ _p && _w || return 1; _j \"$(_x)\"; printf 'A%s\\n' \"$(_x)\"; sed 's/^/P/' /data/local/tmp/ctv_nomes; }",
  "_e(){ case \"$(_v)\" in \"A$1,\"*) return 0;; esac; _p || return 1; a=; [ \"$(_c1)\" = \"$(grep -c . /data/local/tmp/ctv_nomes 2>/dev/null)\" ] && a=$(_o1 \"$1\"); [ -n \"$a\" ] || { _w; a=$(_o1 \"$1\"); }; [ -n \"$a\" ] || return 1; for i in 1 2 3 4; do b=$(_i); [ -n \"$b\" ] || return 1; [ $b = $a ] && break; while [ $b -lt $a ]; do _k 106 22; b=$((b+1)); sleep 0.12; done; while [ $b -gt $a ]; do _k 105 21; b=$((b-1)); sleep 0.12; done; sleep 0.1; _g; done; [ \"$(_i)\" = \"$a\" ] || return 1; rm -f /data/local/tmp/ctv_perfil; _k 96 23; sleep 1.5; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do sleep 0.4; _g; case \"$G\" in *id/profile_group*) ;; *mResumed=true*id/profile_icon*) ( sleep 2; T=$(_t 2); _j \"$(_x)\" ) >/dev/null 2>&1 </dev/null & return 0;; esac; done; return 1; }",
  // perfil em uso: _x lê da tela, _j anota no Stick para todos os aparelhos, _v só confia na nota se ninguém voltou à tela inicial depois dela,
  // _q confere sem mexer na TV e _y vai à tela inicial se for preciso
  "_x(){ printf '%s\\n' \"$T\" | grep 'id/profile_icon\"' | sed 's/.* content-desc=\"\\([^\"]*\\)\".*/\\1/' | head -1; }",
  "_j(){ [ -z \"$1\" ] || printf '%s\\n' \"$(date '+%F %T %s') $1\" > /data/local/tmp/ctv_perfil; }",
  "_v(){ L=$(dumpsys usagestats </dev/null | grep -E 'type=MOVE_TO.* package=com.amazon.(tv.launcher|ftv.profilepicker) ' | tail -1); [ -n \"$L\" ] && [ -f /data/local/tmp/ctv_perfil ] || return 1; read -r D H S N < /data/local/tmp/ctv_perfil; case \"$L\" in *FOREGROUND*) [ $(( $(date +%s) - S )) -lt 8 ] || return 1;; esac; t=${L#*\\\"}; t=${t%%\\\"*}; [[ \"$D $H\" > \"$t\" ]] || return 1; printf 'A%s\\n' \"$N\"; }",
  "_q(){ _v && return 0; case \"$L\" in *FOREGROUND*) ( T=$(_t 2); _j \"$(_x)\" ) >/dev/null 2>&1 </dev/null & ;; esac; return 1; }",
  "_y(){ _v && return 0; case \"$L\" in *FOREGROUND*) ;; *) _k 172 3; sleep 2;; esac; for i in 1 2; do T=$(_t); N=$(_x); [ -n \"$N\" ] && { _j \"$N\"; printf 'A%s\\n' \"$N\"; return 0; }; _k 172 3; sleep 2; done; return 1; }",
  "_a(){ for c in LEANBACK_LAUNCHER LAUNCHER; do echo \"#$c\"; cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.$c </dev/null | grep /; done; echo '#3'; pm list packages -3 </dev/null; }",
  "_o(){ V=$(_v); am start -a android.intent.action.MAIN -n \"$1\" </dev/null 2>&1 | grep -q Error && return 1; [ -z \"$V\" ] || ( sleep 3; _j \"${V#A}\" ) >/dev/null 2>&1 </dev/null & return 0; }",
  // segura Início e escolhe Espelhamento no menu rápido
  "_m(){ _k 172 3; sleep 1; _d 172 || return 1; sleep 1.3; _u 172; sleep 1.5; for i in 1 2 3; do _k 106 22; sleep 0.4; done; for i in 1 2 3; do sleep 0.4; T=$(_t); printf '%s\\n' \"$T\" | grep -q 'id/hud_' || return 1; if printf '%s\\n' \"$T\" | grep 'focused=\"true\"' | grep -q 'id/hud_mirroring'; then _k 96 23; return 0; fi; _k 106 22; done; return 1; }",
  '_r',
].join('\n');

// nome vindo da própria tela do Fire TV; entre aspas simples o shell não interpreta nada
const aspas = s => `'${s.replaceAll("'", "'\\''")}'`;

export function comando(acao, valor) {
  if (acao === 'profiles') return '_l';
  if (acao === 'profile') return typeof valor === 'string' && /^[^\p{Cc}]{1,80}$/u.test(valor) ? `_e ${aspas(valor)}` : null;
  if (acao === 'apps') return '_a';
  if (acao === 'who') return '_q';
  if (acao === 'whosure') return '_y';
  if (acao === 'open') return /^[A-Za-z][\w.]{0,150}\/[\w.$]{1,150}$/.test(valor) ? `_o '${valor}'` : null;
  if (acao === 'key') { const t = TECLAS.get(valor); return t ? `_k ${t[0]} ${t[1]}` : null; }
  if (acao === 'mirror') return '_m';
  if (acao === 'search') return '_b';
  if (acao === 'clear') return '_c';
  if (acao === 'ping') return 'true';
  if (acao !== 'text') return null;
  const nomes = [...String(valor).normalize('NFD').toLowerCase()].slice(0, 200)
    .map(c => SINAIS[c] ?? (/^[a-z0-9]$/.test(c) ? c.toUpperCase() : null)).filter(Boolean).slice(0, 100);
  if (!nomes.length) return null;
  // o monkey digita com pausa entre as letras; "input text" perde letras na busca do Fire TV
  const linhas = nomes.map(n => `'DispatchPress(KEYCODE_${n})' 'UserWait(80)'`).join(' ');
  return `printf '%s\\n' 'type= raw events' 'count= 1' 'speed= 1.0' 'start data >>' ${linhas} > /data/local/tmp/ctv.txt; `
    + 'monkey -f /data/local/tmp/ctv.txt 1 >/dev/null 2>&1 </dev/null; rm -f /data/local/tmp/ctv.txt';
}

let sessao = null; // { alvo, proc, usada }
const PARADA = 10000; // ms sem uso
let fila = Promise.resolve();

async function abrir(ip) {
  const alvo = `${ip}:5555`;
  if (sessao?.alvo === alvo && sessao.proc.exitCode === null) return sessao;
  sessao?.proc.kill();
  sessao = null;
  const estadoAdb = async () => (await run(ADB, ['devices'], { timeout: 8000 })).stdout.split('\n').find(l => l.startsWith(alvo))?.trim().split(/\s+/)[1];
  if (await estadoAdb() !== 'device') {
    await run(ADB, ['disconnect', alvo], { timeout: 8000 }).catch(() => {}); // não havia conexão: tudo bem
    await run(ADB, ['connect', alvo], { timeout: 8000 });
    const e = await estadoAdb();
    if (e === 'unauthorized') return { status: 401 };
    if (e !== 'device') return { status: 0 };
  }
  const proc = spawn(ADB, ['-s', alvo, 'shell', '-T', 'sh'], { stdio: ['pipe', 'pipe', 'ignore'] });
  proc.on('error', () => {}); proc.stdin.on('error', () => {}); // a falha aparece em executar()
  proc.stdout.setEncoding('utf8');
  sessao = { alvo, proc };
  await executar(INICIO, 10000);
  return sessao;
}
// o adb demora a notar que o Stick sumiu e segue dizendo "device": é preciso desconectar
async function derrubar() {
  const s = sessao;
  sessao = null;
  if (!s) return;
  s.proc.kill();
  await run(ADB, ['disconnect', s.alvo], { timeout: 8000 }).catch(() => {}); // já desconectado: tudo bem
}
function executar(cmd, ms) {
  const { proc } = sessao;
  return new Promise((ok, no) => {
    let saida = '';
    const fim = (f, v) => { clearTimeout(t); proc.stdout.off('data', ler); proc.off('exit', caiu); f(v); };
    const ler = d => { saida += d; const m = /__fim(\d+)\r?\n/.exec(saida); if (m) fim(ok, { codigo: Number(m[1]), corpo: saida.slice(0, m.index) }); };
    const caiu = () => fim(no, new Error('conexão encerrada'));
    const t = setTimeout(() => { proc.kill(); fim(no, new Error('tempo esgotado')); }, ms);
    proc.stdout.on('data', ler); proc.on('exit', caiu);
    proc.stdin.write(`${cmd}\necho __fim$?\n`);
  });
}
// status: 200 ok, 401 falta autorizar na TV, 409 a tela esperada não abriu, 0 sem resposta
export function fire(ip, cmd) {
  const r = fila.then(async () => {
    try {
      let s = await abrir(ip);
      // o Stick pode ter reiniciado calado: confere a sessão parada (e onde está o controle físico) antes de mandar o comando
      if (s.usada && Date.now() - s.usada > PARADA) {
        try { await executar('_r', 4000); } catch { await derrubar(); s = await abrir(ip); }
      }
      if (s.status !== undefined) return { status: s.status };
      const { codigo, corpo } = await executar(cmd, /^(_k |true$|_q$)/.test(cmd) ? 10000 : 45000);
      sessao.usada = Date.now();
      if (cmd === '_m' && codigo === 0) { sessao.proc.kill(); sessao = null; } // o Stick sai do Wi-Fi enquanto espelha
      return { status: codigo === 0 || !/^_[bleomqy]\b/.test(cmd) ? 200 : 409, body: corpo };
    } catch { await derrubar(); return { status: 0 }; }
  });
  fila = r;
  return r;
}
