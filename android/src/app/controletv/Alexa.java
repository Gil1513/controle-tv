package app.controletv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Voz para a Alexa do Fire TV; mesma lógica de pc/alexa.mjs. Sem dependência do Android, para ser testável no PC. */
final class Alexa {
    static final int OK = 200, FALTA_PAREAR = 401, CODIGO_ERRADO = 403;

    /** Onde ficam o token e o certificado de cada Fire TV pareado. */
    interface Cofre { String ler(String nome); void gravar(String nome, String valor); }

    private static final String CHAVE_PUBLICA = "0987654321"; // valor fixo e público do protocolo; quem autoriza é o token
    private static final Pattern DESCRICAO = Pattern.compile("\"description\"\\s*:\\s*\"([!#-\\[\\]-~]{1,500})\"");
    private final SecureRandom acaso = new SecureRandom();
    private final Cofre cofre;
    private volatile SSLSocket voz;
    private String ipVoz;

    Alexa(Cofre cofre) { this.cofre = cofre; }

    /** Já deixa o canal acordado, para a voz abrir rápido. */
    int estado(String ip) throws IOException {
        if (cofre.ler("token " + ip) == null) return FALTA_PAREAR;
        acordar(ip);
        return OK;
    }

    int mostrarCodigo(String ip) throws IOException {
        acordar(ip);
        return pedir(ip, "/pin/display", "{\"friendlyName\":\"Controle da TV\"}", null, new Confianca(null)).status < 300 ? OK : 0;
    }

    int parear(String ip, String codigo) throws IOException {
        if (!codigo.matches("\\d{4,6}")) return CODIGO_ERRADO;
        acordar(ip);
        Confianca c = new Confianca(null);
        Resultado r = pedir(ip, "/pin/verify", "{\"pin\":\"" + codigo + "\"}", null, c);
        Matcher m = DESCRICAO.matcher(r.corpo);
        if (r.status >= 300 || !m.find()) return CODIGO_ERRADO;
        cofre.gravar("cert " + ip, c.visto);
        cofre.gravar("token " + ip, m.group(1));
        return OK;
    }

    int iniciar(String ip) throws IOException {
        String token = cofre.ler("token " + ip);
        if (token == null) return FALTA_PAREAR;
        terminar();
        acordar(ip);
        Confianca c = new Confianca(cofre.ler("cert " + ip));
        int status = pedir(ip, "/voiceCommand?action=start", "", token, c).status;
        if (status == 401 || status == 403) { cofre.gravar("token " + ip, null); return FALTA_PAREAR; }
        if (status >= 300) throw new IOException("HTTP " + status);
        SSLSocket s = (SSLSocket) contexto(c).getSocketFactory().createSocket();
        try {
            s.connect(new InetSocketAddress(ip, 9090), 4000);
            s.setSoTimeout(6000);
            s.setTcpNoDelay(true);
            byte[] k = new byte[16];
            acaso.nextBytes(k);
            s.getOutputStream().write(("GET / HTTP/1.1\r\nHost: " + ip + ":9090\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
                + Base64.getEncoder().encodeToString(k) + "\r\nSec-WebSocket-Version: 13\r\nX-Api-Key: " + CHAVE_PUBLICA + "\r\nX-Client-Token: " + token + "\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            StringBuilder b = new StringBuilder();
            InputStream in = s.getInputStream();
            while (b.indexOf("\r\n\r\n") < 0) {
                int x = in.read();
                if (x < 0 || b.length() > 8192) throw new IOException("voz recusada");
                b.append((char) x);
            }
            if (!b.toString().startsWith("HTTP/1.1 101 ")) throw new IOException("voz recusada");
        } catch (IOException e) { s.close(); throw e; }
        ipVoz = ip;
        voz = s;
        return OK;
    }

    /** Envia PCM de 16 kHz, mono, 16 bits; quem chama mantém o ritmo real da fala. */
    void audio(byte[] pcm, int n) throws IOException {
        SSLSocket s = voz;
        if (s == null) throw new IOException("voz fechada");
        enviar(s, 2, java.util.Arrays.copyOf(pcm, n));
    }

    void terminar() throws IOException {
        SSLSocket s = voz;
        if (s == null) return;
        voz = null;
        try { enviar(s, 8, new byte[] {0x03, (byte) 0xe8}); } // 1000: fim normal, encerra a frase
        finally { s.close(); }
        pedir(ipVoz, "/voiceCommand?action=stop", "", cofre.ler("token " + ipVoz), new Confianca(cofre.ler("cert " + ipVoz)));
    }

    private void enviar(SSLSocket s, int tipo, byte[] d) throws IOException {
        byte[] m = new byte[4];
        acaso.nextBytes(m);
        OutputStream out = s.getOutputStream();
        out.write(quadro(tipo, d, m));
        out.flush();
    }

    /** Quadro WebSocket do cliente: sempre com máscara. */
    static byte[] quadro(int tipo, byte[] d, byte[] mascara) {
        if (d.length > 65535) throw new IllegalArgumentException("quadro grande demais");
        ByteArrayOutputStream o = new ByteArrayOutputStream(d.length + 8);
        o.write(0x80 | tipo);
        if (d.length < 126) o.write(0x80 | d.length);
        else { o.write(0x80 | 126); o.write(d.length >> 8); o.write(d.length); }
        o.write(mascara, 0, 4);
        for (int i = 0; i < d.length; i++) o.write(d[i] ^ mascara[i % 4]);
        return o.toByteArray();
    }

    private void acordar(String ip) throws IOException {
        if (aberta(ip)) return;
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + ip + ":8009/apps/FireTVRemote").openConnection();
        c.setConnectTimeout(4000);
        c.setReadTimeout(4000);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(0);
        c.getOutputStream().close();
        c.getResponseCode();
        c.disconnect();
        for (int i = 0; i < 25; i++) {
            try { Thread.sleep(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            if (aberta(ip)) return;
        }
        throw new IOException("o Fire TV não abriu o canal");
    }

    private static boolean aberta(String ip) throws IOException {
        try (java.net.Socket s = new java.net.Socket()) { s.connect(new InetSocketAddress(ip, 8080), 4000); return true; }
        catch (ConnectException fechada) { return false; }
    }

    private static final class Resultado { int status; String corpo = ""; }

    private static Resultado pedir(String ip, String caminho, String corpo, String token, Confianca conf) throws IOException {
        HttpsURLConnection c = (HttpsURLConnection) new URL("https://" + ip + ":8080/v1/FireTV" + caminho).openConnection();
        c.setSSLSocketFactory(contexto(conf).getSocketFactory());
        c.setHostnameVerifier((nome, sessao) -> true); // o certificado não traz nome; a identidade é a impressão digital guardada
        c.setConnectTimeout(4000);
        c.setReadTimeout(6000);
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        c.setRequestProperty("X-Api-Key", CHAVE_PUBLICA);
        if (token != null) c.setRequestProperty("X-Client-Token", token);
        c.setDoOutput(true);
        byte[] d = corpo.getBytes(StandardCharsets.UTF_8);
        c.setFixedLengthStreamingMode(d.length);
        try (OutputStream o = c.getOutputStream()) { o.write(d); }
        Resultado r = new Resultado();
        r.status = c.getResponseCode();
        if (r.status < 300) try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[2048];
            for (int n; (n = in.read(b)) > 0 && o.size() < 65536; ) o.write(b, 0, n);
            r.corpo = new String(o.toByteArray(), StandardCharsets.UTF_8);
        }
        c.disconnect();
        return r;
    }

    private static SSLContext contexto(Confianca c) throws IOException {
        try {
            SSLContext x = SSLContext.getInstance("TLS");
            x.init(null, new TrustManager[] {c}, null);
            return x;
        } catch (GeneralSecurityException e) { throw new IOException(e); }
    }

    /** O Fire TV usa certificado próprio: aceita qualquer um no pareamento e, depois, somente aquele. */
    private static final class Confianca implements X509TrustManager {
        private final String esperado;
        String visto;
        Confianca(String esperado) { this.esperado = esperado; }
        @Override public void checkServerTrusted(X509Certificate[] c, String tipo) throws CertificateException {
            try { visto = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded())); }
            catch (GeneralSecurityException e) { throw new CertificateException(e); }
            if (esperado != null && !esperado.equals(visto)) throw new CertificateException("certificado diferente do pareado");
        }
        @Override public void checkClientTrusted(X509Certificate[] c, String tipo) throws CertificateException { throw new CertificateException("não usado"); }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
