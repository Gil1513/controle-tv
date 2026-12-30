package app.controletv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final Set<String> GET = Set.of("system", "audio/volume", "sources/current", "ambilight/processed");
    private static final Set<String> POST = Set.of("input/key", "audio/volume");
    private final ExecutorService rede = Executors.newFixedThreadPool(4);
    private final ExecutorService filaFire = Executors.newSingleThreadExecutor();
    private volatile Fire fire; // criado na filaFire
    private final ExecutorService filaAlexa = Executors.newSingleThreadExecutor();
    private Alexa alexa;
    private volatile boolean gravando;
    private Thread microfone; // usado só na filaAlexa
    private static final int FALA = 1, FOTO = 2;
    private ValueCallback<Uri[]> foto; // resposta que a página espera
    private int idFala;
    private WebView web;

    @Override
    @SuppressLint("SetJavaScriptEnabled")
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        SharedPreferences guardado = getSharedPreferences("alexa", MODE_PRIVATE);
        alexa = new Alexa(new Alexa.Cofre() {
            @Override public String ler(String nome) { return guardado.getString(nome, null); }
            @Override public void gravar(String nome, String valor) { guardado.edit().putString(nome, valor).commit(); }
        });
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.fundo));
        web.getSettings().setJavaScriptEnabled(true); // só a página embutida no app é carregada
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> resposta, FileChooserParams p) {
                if (foto != null) foto.onReceiveValue(null);
                foto = resposta;
                try { startActivityForResult(p.createIntent(), FOTO); return true; }
                catch (ActivityNotFoundException semGaleria) { foto = null; return false; }
            }
        });
        web.addJavascriptInterface(new Ponte(), "Android");
        FrameLayout raiz = new FrameLayout(this);
        raiz.addView(web);
        raiz.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(), i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        setContentView(raiz);
        if (android.os.Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::voltar);
        web.loadUrl("file:///android_asset/index.html");
    }

    private void voltar() { web.evaluateJavascript("window.__voltar()", r -> { if (!"true".equals(r)) finish(); }); }
    @Override public void onBackPressed() { voltar(); } // Android 12 e anteriores

    @Override protected void onPause() { super.onPause(); web.onPause(); if (gravando) filaAlexa.execute(this::pararVoz); }
    @Override protected void onResume() { super.onResume(); web.onResume(); web.evaluateJavascript("window.__aoVoltar && window.__aoVoltar()", null); }
    @Override protected void onDestroy() { rede.shutdownNow(); filaFire.shutdownNow(); filaAlexa.shutdown(); if (fire != null) new Thread(fire::interromper).start(); web.destroy(); super.onDestroy(); }

    @Override protected void onActivityResult(int pedido, int resultado, Intent dados) {
        super.onActivityResult(pedido, resultado, dados);
        if (pedido == FOTO && foto != null) {
            foto.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultado, dados));
            foto = null;
        }
        if (pedido != FALA) return;
        List<String> r = resultado == RESULT_OK && dados != null ? dados.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) : null;
        if (r == null || r.isEmpty()) responder(idFala, 204, ""); else responder(idFala, 200, r.get(0));
    }

    private final class Ponte {
        /** Voz da Alexa: estado, pin, parear, inicio e fim. */
        @JavascriptInterface
        public void alexa(int id, String ip, String acao, String valor) {
            if (!redeLocal(ip)) { responder(id, 0, ""); return; }
            filaAlexa.execute(() -> responder(id, 200, "{\"status\":" + acaoAlexa(ip, acao, valor) + "}"));
        }

        /** Abre a tela de transmissão do celular; o Android não deixa um app iniciar o espelhamento sozinho. */
        @JavascriptInterface
        public void espelhar(int id) {
            runOnUiThread(() -> {
                for (String tela : new String[] {"com.samsung.wfd.LAUNCH_WFD_PICKER_DLG", "android.settings.CAST_SETTINGS", "android.settings.WIFI_DISPLAY_SETTINGS"}) {
                    try { startActivity(new Intent(tela)); responder(id, 200, ""); return; }
                    catch (ActivityNotFoundException | SecurityException outra) { /* tenta a próxima */ }
                }
                responder(id, 0, "");
            });
        }

        /** Abre o reconhecimento de voz do celular e devolve o texto (204 se a pessoa cancelar). */
        @JavascriptInterface
        public void falar(int id) {
            runOnUiThread(() -> {
                idFala = id;
                try {
                    startActivityForResult(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                        .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.fale)), FALA);
                } catch (ActivityNotFoundException semVoz) { responder(id, 0, ""); }
            });
        }

        @JavascriptInterface
        public void haptic() { runOnUiThread(() -> web.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)); }

        @JavascriptInterface
        public void request(int id, String ip, String metodo, String caminho, String corpo) {
            boolean permitido = "GET".equals(metodo) ? GET.contains(caminho) : "POST".equals(metodo) && POST.contains(caminho);
            if (!permitido || !redeLocal(ip)) { responder(id, 0, ""); return; }
            rede.execute(() -> {
                try {
                    HttpURLConnection c = abrir(ip, caminho, 2500);
                    try {
                        if ("POST".equals(metodo)) {
                            byte[] d = corpo.getBytes(StandardCharsets.UTF_8);
                            c.setDoOutput(true);
                            c.setRequestProperty("Content-Type", "application/json");
                            c.setFixedLengthStreamingMode(d.length);
                            c.getOutputStream().write(d);
                        }
                        int status = c.getResponseCode();
                        responder(id, status, status == 200 ? ler(c) : "");
                    } finally { c.disconnect(); }
                } catch (IOException e) { responder(id, 0, ""); }
            });
        }

        @JavascriptInterface
        public String versao() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (android.content.pm.PackageManager.NameNotFoundException impossivel) { throw new IllegalStateException(impossivel); }
        }

        /** Falso enquanto o repositório do GitHub não estiver definido em valores.xml. */
        @JavascriptInterface
        public boolean atualizavel() { return !getString(R.string.repo).startsWith("DONO/"); }

        /** Devolve a última release publicada no GitHub (404 quando ainda não há nenhuma). */
        @JavascriptInterface
        public void release(int id) {
            rede.execute(() -> {
                try {
                    HttpURLConnection c = Instalador.abrir("https://api.github.com/repos/" + getString(R.string.repo) + "/releases/latest");
                    try {
                        int s = c.getResponseCode();
                        responder(id, s, s == 200 ? ler(c) : "");
                    } finally { c.disconnect(); }
                } catch (IOException e) { responder(id, 0, ""); }
            });
        }

        @JavascriptInterface
        public void atualizar(int id, String url) {
            if (!url.startsWith("https://github.com/" + getString(R.string.repo) + "/releases/download/")) { responder(id, 0, ""); return; }
            rede.execute(() -> {
                try { Instalador.instalar(MainActivity.this, url); responder(id, 200, ""); }
                catch (IOException | RuntimeException e) { android.util.Log.w("ControleTV", "atualização falhou", e); responder(id, 0, ""); }
            });
        }

        @JavascriptInterface
        public void discover(int id, String tipo) { new Thread(() -> responder(id, 200, buscar("fire".equals(tipo)).toString())).start(); }

        @JavascriptInterface
        public void fire(int id, String ip, String acao, String valor) {
            String cmd = redeLocal(ip) ? Fire.comando(acao, valor) : null;
            if (cmd == null) { responder(id, 0, ""); return; }
            filaFire.execute(() -> {
                try {
                    if (fire == null) fire = new Fire(chave());
                    Fire.Resposta r = fire.executar(ip, cmd);
                    responder(id, 200, "{\"status\":" + r.status + ",\"body\":" + JSONObject.quote(r.corpo) + "}");
                } catch (IOException | GeneralSecurityException e) {
                    android.util.Log.e("ControleTV", "chave do Fire TV", e);
                    responder(id, 0, "");
                }
            });
        }
    }

    private int acaoAlexa(String ip, String acao, String valor) {
        try {
            switch (acao) {
                case "estado": return alexa.estado(ip);
                case "pin": return alexa.mostrarCodigo(ip);
                case "parear": return alexa.parear(ip, valor);
                case "inicio": {
                    if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        runOnUiThread(() -> requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, FALA));
                        return 403;
                    }
                    pararVoz();
                    int s = alexa.iniciar(ip);
                    if (s == Alexa.OK) gravar();
                    return s;
                }
                case "fim": pararVoz(); return Alexa.OK;
                default: return 0;
            }
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("ControleTV", "voz da Alexa", e);
            return 0;
        }
    }

    /** Lê o microfone e envia no ritmo da fala, até pararVoz(). */
    private void gravar() {
        int minimo = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord m = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimo, 12800));
        if (m.getState() != AudioRecord.STATE_INITIALIZED) { m.release(); throw new IllegalStateException("microfone indisponível"); }
        gravando = true;
        microfone = new Thread(() -> {
            byte[] b = new byte[3200]; // 0,1 s
            try {
                m.startRecording();
                while (gravando) {
                    int n = m.read(b, 0, b.length);
                    if (n <= 0) break;
                    alexa.audio(b, n);
                }
            } catch (IOException | RuntimeException e) { android.util.Log.w("ControleTV", "microfone", e); }
            finally { m.release(); }
        });
        microfone.start();
    }

    private void pararVoz() {
        gravando = false;
        try {
            if (microfone != null) microfone.join(1000);
            microfone = null;
            alexa.terminar();
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (IOException e) { android.util.Log.w("ControleTV", "fim da voz", e); }
    }

    /** Chave deste celular, criada no primeiro uso e guardada na área privada do app. */
    private RSAPrivateKey chave() throws IOException, GeneralSecurityException {
        Path arq = new File(getFilesDir(), "adbkey").toPath();
        if (!Files.exists(arq)) {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            Files.write(arq, g.generateKeyPair().getPrivate().getEncoded());
        }
        return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(arq)));
    }

    private void responder(int id, int status, String corpo) {
        runOnUiThread(() -> {
            if (!isDestroyed()) web.evaluateJavascript("__resposta(" + id + "," + status + "," + JSONObject.quote(corpo) + ")", null);
        });
    }

    private static HttpURLConnection abrir(String ip, String caminho, int ms) throws IOException { return abrir(ip, 1925, "/1/" + caminho, ms); }

    private static HttpURLConnection abrir(String ip, int porta, String caminho, int ms) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + ip + ":" + porta + caminho).openConnection();
        c.setConnectTimeout(ms);
        c.setReadTimeout(ms);
        c.setInstanceFollowRedirects(false);
        return c;
    }

    private static String ler(HttpURLConnection c) throws IOException {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > 65536) throw new IOException("resposta grande demais");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static boolean redeLocal(String ip) {
        if (ip == null || !ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        String[] p = ip.split("\\.");
        for (String s : p) if (Integer.parseInt(s) > 255) return false;
        int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
        return a == 10 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31);
    }

    private static JSONArray buscar(boolean fireTv) {
        JSONArray achadas = new JSONArray();
        ExecutorService pool = Executors.newFixedThreadPool(64);
        try {
            Set<String> prefixos = new TreeSet<>();
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress e : Collections.list(n.getInetAddresses()))
                    if (e instanceof Inet4Address && redeLocal(e.getHostAddress()))
                        prefixos.add(e.getHostAddress().replaceAll("\\d+$", ""));
            List<Future<JSONObject>> testes = new ArrayList<>();
            for (String p : prefixos) for (int i = 1; i < 255; i++) {
                String ip = p + i;
                testes.add(pool.submit(() -> {
                    HttpURLConnection c = fireTv ? abrir(ip, 60000, "/dd.xml", 1500) : abrir(ip, "system", 1500);
                    try {
                        if (c.getResponseCode() != 200) return null;
                        if (fireTv) {
                            String xml = ler(c);
                            Matcher m = Pattern.compile("<friendlyName>([^<]{1,80})<").matcher(xml);
                            return xml.contains("<manufacturer>Amazon<") && m.find() ? new JSONObject().put("ip", ip).put("name", m.group(1)) : null;
                        }
                        return new JSONObject().put("ip", ip).put("name", new JSONObject(ler(c)).optString("name", "TV"));
                    } finally { c.disconnect(); }
                }));
            }
            for (Future<JSONObject> t : testes) {
                try { JSONObject o = t.get(); if (o != null) achadas.put(o); }
                catch (Exception semTv) { /* endereço sem TV: esperado na busca */ }
            }
        } catch (IOException e) {
            android.util.Log.w("ControleTV", "busca falhou", e);
        } finally { pool.shutdownNow(); }
        return achadas;
    }
}
