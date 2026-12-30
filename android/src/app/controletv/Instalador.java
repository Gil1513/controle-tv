package app.controletv;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Baixa a versão nova do GitHub e a entrega ao instalador do Android, que pede a confirmação da pessoa. */
public class Instalador extends BroadcastReceiver {
    private static final long LIMITE = 50L << 20;

    static HttpURLConnection abrir(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "controle-tv");
        return c;
    }

    static void instalar(Context ctx, String url) throws IOException {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(ctx.getPackageName()); // recusa um APK de outro app
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            HttpURLConnection c = abrir(url);
            try {
                if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                long esperado = c.getContentLengthLong(), total = 0;
                try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("app", 0, -1)) {
                    byte[] b = new byte[65536];
                    for (int n; (n = in.read(b)) > 0; ) {
                        total += n;
                        if (total > LIMITE) throw new IOException("arquivo grande demais");
                        out.write(b, 0, n);
                    }
                    s.fsync(out);
                }
                if (esperado >= 0 && total != esperado) throw new IOException("download incompleto");
            } finally { c.disconnect(); }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(ctx, id, new Intent(ctx, Instalador.class), flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            try { pi.abandonSession(id); } catch (RuntimeException jaEncerrada) { /* nada a desfazer */ }
            throw e;
        }
    }

    @Override public void onReceive(Context ctx, Intent i) {
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmar = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirmar != null) ctx.startActivity(confirmar.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            android.util.Log.w("ControleTV", "instalação: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            Toast.makeText(ctx, R.string.falha_instalar, Toast.LENGTH_LONG).show();
        }
    }
}
