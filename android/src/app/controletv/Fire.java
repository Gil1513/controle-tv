package app.controletv;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPrivateKey;
import java.text.Normalizer;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fala o protocolo ADB com o Fire TV, com uma única sessão de shell aberta. Sem dependência do Android, para ser testável no PC. */
final class Fire implements Closeable {
    static final int OK = 200, SEM_AUTORIZACAO = 401, TELA_ERRADA = 409, SEM_RESPOSTA = 0;

    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
    private static final int LIMITE = 4096;
    private static final long PARADA = 10_000_000_000L; // 10 s sem uso
    private static final byte[] SHA1 = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};
    private static final BigInteger EXPOENTE = BigInteger.valueOf(65537);
    private static final Pattern FIM = Pattern.compile("__fim(\\d+)\n");

    // nome: {código do controle físico, código Android usado se o controle não estiver pareado}
    private static final Map<String, int[]> TECLAS = new HashMap<>();
    static {
        Object[][] t = {{"CursorUp", 103, 19}, {"CursorDown", 108, 20}, {"CursorLeft", 105, 21}, {"CursorRight", 106, 22}, {"Confirm", 96, 23},
            {"Back", 158, 4}, {"Home", 172, 3}, {"Options", 139, 82}, {"PlayPause", 164, 85}, {"Rewind", 168, 89}, {"FastForward", 208, 90},
            {"Delete", 0, 67}, {"Enter", 0, 66}};
        for (Object[] x : t) TECLAS.put((String) x[0], new int[] {(Integer) x[1], (Integer) x[2]});
    }

    // Mesmas funções de pc/fire.mjs
    private static final String INICIO = String.join("\n",
        "_r(){ E=$(getevent -pl 2>/dev/null </dev/null | grep -B1 'Amazon Fire TV Remote' | head -1 | sed 's/.*: //'); }",
        "_s(){ sendevent $E 1 $1 $2; sendevent $E 0 0 0; }",
        "_d(){ [ -c \"$E\" ] || _r; [ -c \"$E\" ] && _s $1 1; }",
        "_u(){ [ -c \"$E\" ] && _s $1 0; }",
        "_k(){ [ -c \"$E\" ] || _r; if [ $1 != 0 ] && [ -c \"$E\" ]; then _s $1 1; _s $1 0; else input keyevent $2 </dev/null; fi; }",
        "_f(){ dumpsys window </dev/null | grep mCurrentFocus | grep -q TextSearch; }",
        "_c(){ { printf '%s\\n' 'type= raw events' 'count= 1' 'speed= 1.0' 'start data >>'; for i in 1 2 3 4 5 6 7 8 9 10; do printf '%s\\n' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)' 'DispatchPress(KEYCODE_DEL)' 'UserWait(30)'; done; } > /data/local/tmp/ctv.txt; monkey -f /data/local/tmp/ctv.txt 1 >/dev/null 2>&1 </dev/null; rm -f /data/local/tmp/ctv.txt; }",
        "_b(){ _f && { _c; return 0; }; _k 172 3; sleep 2; _k 105 21; sleep 2; _k 108 20; sleep 1; _k 96 23; sleep 2; _f; }",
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
        "_m(){ _k 172 3; sleep 1; _d 172 || return 1; sleep 1.3; _u 172; sleep 1.5; for i in 1 2 3; do _k 106 22; sleep 0.4; done; for i in 1 2 3; do sleep 0.4; T=$(_t); printf '%s\\n' \"$T\" | grep -q 'id/hud_' || return 1; if printf '%s\\n' \"$T\" | grep 'focused=\"true\"' | grep -q 'id/hud_mirroring'; then _k 96 23; return 0; fi; _k 106 22; done; return 1; }",
        "_r");

    /** Status acima e o que o comando escreveu. */
    static final class Resposta {
        final int status; final String corpo;
        Resposta(int status, String corpo) { this.status = status; this.corpo = corpo; }
    }

    static String comando(String acao, String valor) {
        switch (acao) {
            case "key": { int[] t = TECLAS.get(valor); return t == null ? null : "_k " + t[0] + " " + t[1]; }
            case "mirror": return "_m";
            case "profiles": return "_l";
            // nome vindo da própria tela do Fire TV; entre aspas simples o shell não interpreta nada
            case "profile": return valor.matches("[^\\p{Cc}]{1,80}") ? "_e '" + valor.replace("'", "'\\''") + "'" : null;
            case "apps": return "_a";
            case "who": return "_q";
            case "whosure": return "_y";
            case "open": return valor.matches("[A-Za-z][\\w.]{0,150}/[\\w.$]{1,150}") ? "_o '" + valor + "'" : null;
            case "search": return "_b";
            case "clear": return "_c";
            case "ping": return "true";
            case "text": return texto(valor);
            default: return null;
        }
    }

    private static String texto(String valor) {
        StringBuilder linhas = new StringBuilder();
        int n = 0;
        for (char c : Normalizer.normalize(valor, Normalizer.Form.NFD).toLowerCase(Locale.ROOT).toCharArray()) {
            int i = " .,-@/".indexOf(c);
            String nome = i >= 0 ? new String[] {"SPACE", "PERIOD", "COMMA", "MINUS", "AT", "SLASH"}[i]
                : (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ? String.valueOf(Character.toUpperCase(c)) : null;
            if (nome == null) continue;
            linhas.append(" 'DispatchPress(KEYCODE_").append(nome).append(")' 'UserWait(80)'");
            if (++n == 100) break;
        }
        // o monkey digita com pausa entre as letras; "input text" perde letras na busca do Fire TV
        return n == 0 ? null : "printf '%s\\n' 'type= raw events' 'count= 1' 'speed= 1.0' 'start data >>'" + linhas + " > /data/local/tmp/ctv.txt; "
            + "monkey -f /data/local/tmp/ctv.txt 1 >/dev/null 2>&1 </dev/null; rm -f /data/local/tmp/ctv.txt";
    }

    private final RSAPrivateKey chave;
    private String alvo;
    private volatile Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private int remoto;
    private String corpo = "";
    private long usada;

    Fire(RSAPrivateKey chave) { this.chave = chave; }

    /** Executa o comando e devolve um dos status acima, com a saída. */
    synchronized Resposta executar(String ip, String cmd) {
        for (int tentativa = 0; ; tentativa++) {
            boolean reaproveitada = socket != null && ip.equals(alvo);
            // o Stick pode ter reiniciado calado: confere a sessão parada (e onde está o controle físico) antes de mandar o comando
            if (reaproveitada && System.nanoTime() - usada > PARADA) {
                try { rodar("_r", 4000); } catch (IOException morta) { close(); reaproveitada = false; }
            }
            try {
                if (!reaproveitada) {
                    close();
                    if (!conectar(ip)) { close(); return new Resposta(SEM_AUTORIZACAO, ""); }
                    alvo = ip;
                    rodar(INICIO, 10000);
                }
                int codigo = rodar(cmd, cmd.startsWith("_k ") || cmd.equals("true") || cmd.equals("_q") ? 10000 : 45000);
                usada = System.nanoTime();
                if (cmd.equals("_m") && codigo == 0) close(); // o Stick sai do Wi-Fi enquanto espelha
                return new Resposta(codigo == 0 || !cmd.matches("(?s)_[bleomqy]\\b.*") ? OK : TELA_ERRADA, corpo);
            } catch (IOException e) {
                close();
                // só refaz quando a sessão antiga foi fechada; se o tempo esgotou, o comando pode ter sido feito
                if (!reaproveitada || tentativa > 0 || e instanceof SocketTimeoutException) return new Resposta(SEM_RESPOSTA, "");
            }
        }
    }

    /** Encerra mesmo que outra thread esteja esperando a autorização. */
    void interromper() {
        Socket s = socket;
        if (s != null) try { s.close(); } catch (IOException jaFechado) { /* nada a fazer */ }
    }

    @Override public synchronized void close() {
        if (socket != null) try { socket.close(); } catch (IOException jaFechado) { /* nada a fazer */ }
        socket = null;
        alvo = null;
    }

    private boolean conectar(String ip) throws IOException {
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress(ip, 5555), 3000);
        socket.setSoTimeout(5000);
        in = new DataInputStream(socket.getInputStream());
        out = socket.getOutputStream();
        enviar(CNXN, 0x01000000, LIMITE, "host::\0".getBytes(StandardCharsets.UTF_8));
        Pacote p = receber();
        if (p.cmd == AUTH) {
            enviar(AUTH, 2, 0, assinar(p.dados));
            p = receber();
            if (p.cmd == AUTH) { // chave nova: o Fire TV mostra o aviso e responde quando a pessoa aceita
                enviar(AUTH, 3, 0, (chavePublica() + " controle-da-tv\0").getBytes(StandardCharsets.UTF_8));
                socket.setSoTimeout(180000); // se a conexão cair, o Fire TV fecha o aviso
                try { p = receber(); } catch (IOException naoAceito) { return false; }
            }
        }
        if (p.cmd != CNXN) return false;
        socket.setSoTimeout(5000);
        enviar(OPEN, 1, 0, "exec:sh\0".getBytes(StandardCharsets.UTF_8));
        p = receber();
        if (p.cmd != OKAY) throw new IOException("shell recusado");
        remoto = p.arg0;
        return true;
    }

    private int rodar(String cmd, int ms) throws IOException {
        socket.setSoTimeout(ms);
        byte[] b = (cmd + "\necho __fim$?\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream saida = new ByteArrayOutputStream(); // em bytes: um acento pode vir partido entre pacotes
        for (int i = 0; i < b.length; i += LIMITE) {
            enviar(WRTE, 1, remoto, java.util.Arrays.copyOfRange(b, i, Math.min(b.length, i + LIMITE)));
            for (Pacote p; (p = receber()).cmd != OKAY; ) tratar(p, saida);
        }
        for (Matcher m; ; ) {
            String s = new String(saida.toByteArray(), StandardCharsets.UTF_8);
            m = FIM.matcher(s);
            if (m.find()) { corpo = s.substring(0, m.start()); return Integer.parseInt(m.group(1)); }
            tratar(receber(), saida);
        }
    }

    private void tratar(Pacote p, ByteArrayOutputStream saida) throws IOException {
        if (p.cmd == CLSE) throw new IOException("shell encerrado");
        if (p.cmd != WRTE) return;
        saida.write(p.dados, 0, p.dados.length);
        enviar(OKAY, 1, remoto, new byte[0]);
    }

    private static final class Pacote { int cmd, arg0; byte[] dados; }

    private Pacote receber() throws IOException {
        byte[] h = new byte[24];
        in.readFully(h);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Pacote p = new Pacote();
        p.cmd = b.getInt();
        p.arg0 = b.getInt();
        b.getInt();
        int n = b.getInt();
        if (n < 0 || n > 1 << 20) throw new IOException("pacote inválido");
        p.dados = new byte[n];
        in.readFully(p.dados);
        return p;
    }

    private void enviar(int cmd, int a, int b, byte[] d) throws IOException {
        int soma = 0;
        for (byte x : d) soma += x & 0xff;
        ByteBuffer p = ByteBuffer.allocate(24 + d.length).order(ByteOrder.LITTLE_ENDIAN);
        p.putInt(cmd).putInt(a).putInt(b).putInt(d.length).putInt(soma).putInt(~cmd).put(d);
        out.write(p.array());
        out.flush();
    }

    private byte[] assinar(byte[] token) {
        byte[] m = new byte[256];
        int ini = m.length - token.length - SHA1.length;
        java.util.Arrays.fill(m, 2, ini - 1, (byte) 0xff);
        m[1] = 1;
        System.arraycopy(SHA1, 0, m, ini, SHA1.length);
        System.arraycopy(token, 0, m, ini + SHA1.length, token.length);
        byte[] r = new BigInteger(1, m).modPow(chave.getPrivateExponent(), chave.getModulus()).toByteArray();
        byte[] s = new byte[256];
        int n = Math.min(r.length, 256);
        System.arraycopy(r, r.length - n, s, 256 - n, n);
        return s;
    }

    /** Formato de chave pública do adb: tamanho, -1/n mod 2^32, n, 2^4096 mod n e expoente. */
    String chavePublica() {
        BigInteger n = chave.getModulus(), r32 = BigInteger.ONE.shiftLeft(32);
        ByteBuffer b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(r32.subtract(n.mod(r32).modInverse(r32)).intValue());
        b.put(invertido(n)).put(invertido(BigInteger.ONE.shiftLeft(4096).mod(n))).putInt(EXPOENTE.intValue());
        return Base64.getEncoder().encodeToString(b.array());
    }

    private static byte[] invertido(BigInteger v) {
        byte[] b = v.toByteArray(), r = new byte[256];
        for (int i = 0; i < 256 && i < b.length; i++) r[i] = b[b.length - 1 - i];
        return r;
    }
}
