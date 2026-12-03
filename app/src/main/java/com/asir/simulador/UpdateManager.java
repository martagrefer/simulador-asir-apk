package com.asir.simulador;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Comprueba si hay una versión nueva publicada como Release en GitHub, la descarga y lanza la instalación.
 * La Release debe tener una etiqueta tipo "v2.1" (o "2.1") y la APK adjunta.
 */
final class UpdateManager {

    private static final String KEY_LAST_CHECK = "update_last_check";
    private static final long AUTO_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000; // como mucho cada 6 horas

    private final Activity activity;
    private final WebView webView;
    private long downloadId = -1;
    private BroadcastReceiver downloadReceiver;

    UpdateManager(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
    }

    static String currentVersionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    static long currentVersionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Comprobación automática al abrir la app (respeta el intervalo). */
    void autoCheck() {
        SharedPreferences p = ReminderScheduler.prefs(activity);
        if (System.currentTimeMillis() - p.getLong(KEY_LAST_CHECK, 0) < AUTO_CHECK_INTERVAL_MS) return;
        check(false);
    }

    /** Comprueba en segundo plano y entrega el resultado a la página (apkUpdateResult). */
    void check(final boolean manual) {
        final String repo = activity.getString(R.string.update_repo).trim();
        final String current = currentVersionName(activity);
        if (repo.isEmpty()) {
            deliver(result("unconfigured", null, null, null, current, manual));
            return;
        }
        new Thread(() -> {
            JSONObject res;
            try {
                JSONObject rel = fetchLatest(activity);
                if (rel == null) {
                    res = result("none", null, null, null, current, manual); // aún no hay ninguna Release
                } else {
                    String version = rel.optString("version");
                    String apkUrl = rel.optString("url", null);
                    boolean newer = apkUrl != null && compareVersions(version, current) > 0;
                    res = result(newer ? "available" : "none", version, rel.optString("notes", ""), apkUrl, current, manual);
                }
                ReminderScheduler.prefs(activity).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
            } catch (Exception e) {
                res = result("error", null, null, null, current, manual);
            }
            deliver(res);
        }).start();
    }

    /**
     * Lee la última Release de GitHub. Devuelve {version, notes, url} (url = APK adjunta, puede faltar),
     * null si todavía no hay ninguna Release, o lanza una excepción si falla la conexión.
     * Se llama desde un hilo en segundo plano (la app abierta o la comprobación diaria).
     */
    static JSONObject fetchLatest(Context ctx) throws Exception {
        String repo = ctx.getString(R.string.update_repo).trim();
        if (repo.isEmpty()) return null;
        HttpURLConnection c = (HttpURLConnection) new URL(
                "https://api.github.com/repos/" + repo + "/releases/latest").openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "NodoASIR-Android");
        int code = c.getResponseCode();
        if (code == 404) return null;
        if (code != 200) throw new IllegalStateException("HTTP " + code);
        JSONObject rel = new JSONObject(readAll(c.getInputStream()));
        String version = rel.optString("tag_name", "").replaceFirst("^[vV]", "");
        JSONObject out = new JSONObject().put("version", version).put("notes", rel.optString("body", ""));
        JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name", "").toLowerCase().endsWith(".apk")) {
                    out.put("url", a.optString("browser_download_url", null));
                    break;
                }
            }
        }
        return out;
    }

    /** Descarga la APK con el gestor de descargas y, al terminar, abre el instalador de Android. */
    void download(String url, String version) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            toast("Permite \"Instalar apps desconocidas\" para Nodo for ASIR y vuelve a pulsar Descargar.");
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (Exception ignored) { }
            return;
        }
        try {
            DownloadManager dm = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
            String fileName = "NodoASIR-v" + version.replaceAll("[^0-9A-Za-z._-]", "") + ".apk";
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url))
                    .setTitle("Nodo for ASIR " + version)
                    .setDescription("Descargando la actualización…")
                    .setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "SimuladorASIR/" + fileName);
            downloadId = dm.enqueue(req);
            registerReceiver();
        } catch (Exception e) {
            toast("No se pudo descargar la actualización: " + e.getMessage());
        }
    }

    private void registerReceiver() {
        if (downloadReceiver != null) return;
        downloadReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id != downloadId) return;
                DownloadManager dm = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
                Uri apk = dm.getUriForDownloadedFile(id);
                if (apk == null) {
                    toast("La descarga de la actualización falló. Inténtalo de nuevo.");
                    return;
                }
                try {
                    Intent install = new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(apk, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(install);
                } catch (Exception e) {
                    toast("Descargada en Descargas/SimuladorASIR. Ábrela para actualizar.");
                }
            }
        };
        IntentFilter f = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(downloadReceiver, f, Context.RECEIVER_EXPORTED);
        else activity.registerReceiver(downloadReceiver, f);
    }

    void release() {
        if (downloadReceiver != null) {
            try { activity.unregisterReceiver(downloadReceiver); } catch (Exception ignored) { }
            downloadReceiver = null;
        }
    }

    // ------------------------------------------------------------------------
    private void deliver(JSONObject res) {
        activity.runOnUiThread(() ->
                webView.evaluateJavascript("try{ if(window.apkUpdateResult) apkUpdateResult(" + res + "); }catch(e){}", null));
    }

    private static JSONObject result(String status, String version, String notes, String url, String current, boolean manual) {
        JSONObject o = new JSONObject();
        try {
            o.put("status", status).put("current", current).put("manual", manual);
            if (version != null) o.put("version", version);
            if (notes != null) o.put("notes", notes);
            if (url != null) o.put("url", url);
        } catch (Exception ignored) { }
        return o;
    }

    /** Compara versiones numéricas tipo "2.10.1" > "2.9". */
    static int compareVersions(String a, String b) {
        String[] pa = a == null ? new String[0] : a.split("[^0-9]+");
        String[] pb = b == null ? new String[0] : b.split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length && !pa[i].isEmpty() ? Integer.parseInt(pa[i]) : 0;
            int y = i < pb.length && !pb[i].isEmpty() ? Integer.parseInt(pb[i]) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream is = in) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = is.read(b)) > 0) buf.write(b, 0, n);
            return buf.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void toast(String msg) {
        activity.runOnUiThread(() -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show());
    }
}
