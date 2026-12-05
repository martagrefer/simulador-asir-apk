package com.asir.simulador;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    static final String ACTION_PLAN = "com.asir.simulador.ACTION_PLAN";
    static final String ACTION_FAILS = "com.asir.simulador.ACTION_FAILS";
    static final String ACTION_EXAM50 = "com.asir.simulador.ACTION_EXAM50";
    static final String ACTION_UPDATE = "com.asir.simulador.ACTION_UPDATE";
    private static final String KEY_NOTIF_ASKED = "notif_permission_asked";

    private static final int FILE_CHOOSER_REQUEST_CODE = 1001;
    private static final int NOTIF_PERMISSION_REQUEST_CODE = 1002;
    private static final String DOWNLOAD_SUBFOLDER = "SimuladorASIR";
    private static final String AUTO_SUBFOLDER = "Copias automaticas";
    private static final int AUTO_BACKUPS_TO_KEEP = 7;

    private WebView webView;
    private UpdateManager updateManager;
    private ValueCallback<Uri[]> filePathCallback;
    private boolean pageReady = false;
    private boolean pendingUpdateCheck = false; // abierta desde la notificación de actualización
    private final List<String> pendingJs = new ArrayList<>();

    /** Intercepta las descargas blob: del simulador (exportaciones .json/.md) y las entrega a Android. */
    private static final String DOWNLOAD_BRIDGE_JS =
            "(function(){" +
            " if (window.__apkDownloadBridge) return; window.__apkDownloadBridge = true;" +
            " var origRevoke = URL.revokeObjectURL.bind(URL);" +
            " URL.revokeObjectURL = function(u){ setTimeout(function(){ origRevoke(u); }, 10000); };" +
            " var origClick = HTMLAnchorElement.prototype.click;" +
            " HTMLAnchorElement.prototype.click = function(){" +
            "  var href = this.href || '';" +
            "  if (this.hasAttribute('download') && /^(blob:|data:)/.test(href) && window.AndroidBridge) {" +
            "   var name = this.getAttribute('download') || 'archivo';" +
            "   fetch(href).then(function(r){ return r.blob(); }).then(function(b){" +
            "     return b.text().then(function(t){ AndroidBridge.saveFile(name, b.type || 'application/octet-stream', t); });" +
            "   }).catch(function(e){ AndroidBridge.saveFailed(String(e)); });" +
            "   return;" +
            "  }" +
            "  return origClick.apply(this, arguments);" +
            " };" +
            "})();";

    /**
     * Botón Atrás: el simulador cierra lo que esté abierto o vuelve a la pantalla de Inicio.
     * Devuelve true si lo ha gestionado; false si ya estás en Inicio (entonces se sale de la app).
     */
    private static final String BACK_JS = "(function(){ try { return window.apkHandleBack ? apkHandleBack() : false; } catch(e) { return false; } })()";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.AppTheme); // sale del tema de arranque (pantalla con el escudo)
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#020617"));
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);

        updateManager = new UpdateManager(this, webView);
        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            // Los enlaces web (p. ej. «Descargar Nodo» del aviso de app deprecada) se abren en el navegador
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri != null ? uri.getScheme() : null;
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "No hay navegador para abrir el enlace", Toast.LENGTH_LONG).show();
                    }
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                view.evaluateJavascript(DOWNLOAD_BRIDGE_JS, null);
                // Pequeña espera para que el simulador termine de iniciarse antes de lanzar acciones
                view.postDelayed(() -> {
                    pageReady = true;
                    for (String js : pendingJs) view.evaluateJavascript(js, null);
                    pendingJs.clear();
                    if (pendingUpdateCheck) { pendingUpdateCheck = false; updateManager.check(true); }
                    else updateManager.autoCheck(); // ¿hay versión nueva publicada?
                }, 600);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback,
                                             FileChooserParams fileChooserParams) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                boolean multiple = fileChooserParams != null
                        && fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
                if (multiple) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                String[] accept = fileChooserParams != null ? fileChooserParams.getAcceptTypes() : null;
                boolean docx = accept != null && java.util.Arrays.toString(accept).contains("docx");
                startActivityForResult(Intent.createChooser(intent,
                                docx ? "Seleccionar apuntes (.docx)" : "Seleccionar archivo de respaldo"),
                        FILE_CHOOSER_REQUEST_CODE);
                return true;
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
        handleIntent(getIntent());
        ReminderScheduler.schedule(this); // por si se actualizó la app o cambió la hora
        UpdateCheckReceiver.schedule(this); // comprobación diaria de actualizaciones (12:00)
        askNotificationPermissionOnce();
    }

    /** Android 13+: pide una vez el permiso de notificaciones (avisos de actualización y recordatorio). */
    private void askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences p = ReminderScheduler.prefs(this);
        if (p.getBoolean(KEY_NOTIF_ASKED, false)) return;
        p.edit().putBoolean(KEY_NOTIF_ASKED, true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIF_PERMISSION_REQUEST_CODE);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** Ejecuta JS ahora si la página está lista, o en cuanto lo esté. */
    private void runJs(String js) {
        if (pageReady && webView != null) webView.evaluateJavascript(js, null);
        else pendingJs.add(js);
    }

    /** Accesos directos, notificación y archivos .json abiertos/compartidos con la app. */
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (ACTION_PLAN.equals(action)) {
            runJs("apkRunAction('plan')");
        } else if (ACTION_FAILS.equals(action)) {
            runJs("apkRunAction('fails')");
        } else if (ACTION_EXAM50.equals(action)) {
            runJs("apkRunAction('exam50')");
        } else if (ACTION_UPDATE.equals(action)) {
            // Desde la notificación: muestra el aviso de la versión nueva con su botón de descarga
            if (pageReady && updateManager != null) updateManager.check(true);
            else pendingUpdateCheck = true;
            setIntent(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN));
        } else if (Intent.ACTION_VIEW.equals(action) || Intent.ACTION_SEND.equals(action)) {
            Uri uri = Intent.ACTION_VIEW.equals(action) ? intent.getData() : intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri == null) return;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IllegalStateException("archivo vacío");
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) {
                    buf.write(b, 0, n);
                    if (buf.size() > 20 * 1024 * 1024) throw new IllegalStateException("archivo demasiado grande");
                }
                String text = buf.toString(StandardCharsets.UTF_8.name());
                runJs("importBackupFromText(" + JSONObject.quote(text) + ")");
            } catch (Exception e) {
                showToast("✕ No se pudo abrir el respaldo: " + e.getMessage());
            }
            // Evita reimportar si se recrea la actividad
            setIntent(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN));
        }
    }

    // ------------------------------------------------------------------------
    // Puente JavaScript → Android
    // ------------------------------------------------------------------------
    private class AndroidBridge {

        /** Exportación manual: guarda en Descargas/SimuladorASIR y ofrece compartir. */
        @JavascriptInterface
        public void saveFile(String fileName, String mimeType, String content) {
            String name = safeName(fileName, "exportacion_simulador.txt");
            String mime = cleanMime(mimeType);
            try {
                Uri uri = writeDownload(DOWNLOAD_SUBFOLDER, name, mime, content, false);
                showToast("✓ Guardado en Descargas/" + DOWNLOAD_SUBFOLDER + "/" + name);
                // Las copias de seguridad automáticas previas (antes de importar/reiniciar/eliminar) no abren el menú de compartir
                if (uri != null && !name.startsWith("respaldo_previo_")) shareUri(uri, mime, name);
            } catch (Exception e) {
                showToast("✕ No se pudo guardar el archivo: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void saveFailed(String reason) {
            showToast("✕ No se pudo preparar el archivo: " + reason);
        }

        /** Copia automática diaria por usuario (sobrescribe la de hoy y conserva los últimos días). */
        @JavascriptInterface
        public void saveAutoBackup(String userKey, String json) {
            String key = safeName(userKey, "usuario").replace(' ', '_');
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            String name = "auto_" + key + "_" + day + ".json";
            try {
                writeDownload(DOWNLOAD_SUBFOLDER + "/" + AUTO_SUBFOLDER, name, "application/json", json, true);
                pruneAutoBackups("auto_" + key + "_");
            } catch (Exception ignored) {
                // Silencioso: es una copia de seguridad en segundo plano
            }
        }

        /**
         * Última copia buena del progreso, en el almacenamiento privado de la app (fuera del WebView).
         * Se escribe en un temporal y se renombra, así que un cierre brusco nunca deja un archivo a medias.
         * Conserva además una generación anterior (como mucho una vez cada 6 horas).
         */
        @JavascriptInterface
        public boolean saveGoodState(String json) {
            if (json == null || json.length() < 2) return false;
            try {
                File dir = getFilesDir();
                File tmp = new File(dir, "good_state.tmp");
                File cur = new File(dir, "good_state.json");
                File prev = new File(dir, "good_state.prev.json");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                    out.getFD().sync();
                }
                if (cur.exists() && System.currentTimeMillis() - cur.lastModified() > 6L * 3600L * 1000L) {
                    prev.delete();
                    cur.renameTo(prev);
                }
                return tmp.renameTo(cur);
            } catch (Exception e) {
                return false;
            }
        }

        /** Momento (ms) en que se guardó la última copia buena, o 0 si no hay. */
        @JavascriptInterface
        public long goodStateTime() {
            File f = new File(getFilesDir(), "good_state.json");
            return f.exists() ? f.lastModified() : 0L;
        }

        /** Devuelve la última copia buena válida (o la anterior), o "" si no hay ninguna. */
        @JavascriptInterface
        public String loadGoodState() {
            File dir = getFilesDir();
            String[] names = {"good_state.json", "good_state.prev.json"};
            for (String n : names) {
                File f = new File(dir, n);
                if (!f.exists()) continue;
                try (InputStream in = new java.io.FileInputStream(f)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
                    String s = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                    new JSONObject(s); // comprueba que es JSON válido
                    return s;
                } catch (Exception ignored) {
                    // prueba con la siguiente
                }
            }
            return "";
        }

        @JavascriptInterface
        public void vibrate(String pattern) {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            try {
                String[] parts = pattern == null ? new String[]{"40"} : pattern.split(",");
                if (parts.length == 1) {
                    v.vibrate(VibrationEffect.createOneShot(Long.parseLong(parts[0].trim()), VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    long[] timings = new long[parts.length + 1];
                    timings[0] = 0;
                    for (int i = 0; i < parts.length; i++) timings[i + 1] = Long.parseLong(parts[i].trim());
                    v.vibrate(VibrationEffect.createWaveform(timings, -1));
                }
            } catch (Exception ignored) { }
        }

        /** Mantiene la pantalla encendida mientras hay un simulacro en curso. */
        @JavascriptInterface
        public void setKeepScreenOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        /** Texto del plan de hoy para la notificación diaria. */
        @JavascriptInterface
        public void updatePlanSummary(String text) {
            if (text == null) return;
            ReminderScheduler.prefs(MainActivity.this).edit()
                    .putString(ReminderScheduler.KEY_PLAN, text.length() > 300 ? text.substring(0, 297) + "…" : text)
                    .apply();
        }

        @JavascriptInterface
        public String getAppVersion() {
            try {
                return new JSONObject()
                        .put("versionName", UpdateManager.currentVersionName(MainActivity.this))
                        .put("versionCode", UpdateManager.currentVersionCode(MainActivity.this))
                        .toString();
            } catch (Exception e) {
                return "{\"versionName\":\"?\",\"versionCode\":0}";
            }
        }

        @JavascriptInterface
        public void checkForUpdate(boolean manual) {
            updateManager.check(manual);
        }

        @JavascriptInterface
        public void downloadUpdate(String url, String version) {
            runOnUiThread(() -> updateManager.download(url, version));
        }

        @JavascriptInterface
        public String getReminder() {
            SharedPreferences p = ReminderScheduler.prefs(MainActivity.this);
            try {
                return new JSONObject()
                        .put("enabled", p.getBoolean(ReminderScheduler.KEY_ENABLED, false))
                        .put("hour", p.getInt(ReminderScheduler.KEY_HOUR, 17))
                        .put("minute", p.getInt(ReminderScheduler.KEY_MINUTE, 0))
                        .toString();
            } catch (Exception e) {
                return "{\"enabled\":false,\"hour\":17,\"minute\":0}";
            }
        }

        @JavascriptInterface
        public void setReminder(boolean enabled, int hour, int minute, String planText) {
            ReminderScheduler.prefs(MainActivity.this).edit()
                    .putBoolean(ReminderScheduler.KEY_ENABLED, enabled)
                    .putInt(ReminderScheduler.KEY_HOUR, Math.max(0, Math.min(23, hour)))
                    .putInt(ReminderScheduler.KEY_MINUTE, Math.max(0, Math.min(59, minute)))
                    .apply();
            updatePlanSummary(planText);
            ReminderScheduler.ensureChannel(MainActivity.this);
            ReminderScheduler.schedule(MainActivity.this);
            if (enabled && Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        NOTIF_PERMISSION_REQUEST_CODE));
            }
        }
    }

    // ------------------------------------------------------------------------
    // Archivos en Descargas
    // ------------------------------------------------------------------------
    private static String safeName(String n, String fallback) {
        if (n == null || n.trim().isEmpty()) return fallback;
        return n.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }

    private static String cleanMime(String m) {
        return (m == null || m.isEmpty()) ? "application/octet-stream" : m.split(";")[0].trim();
    }

    /**
     * Escribe un archivo en Descargas/&lt;subcarpeta&gt; (Android 10+) o en la carpeta propia de la app (Android 8-9).
     * Si overwrite es true y ya existe un archivo con ese nombre creado por la app, lo sobrescribe.
     */
    private Uri writeDownload(String subfolder, String name, String mime, String content, boolean overwrite) throws Exception {
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver r = getContentResolver();
            String relPath = Environment.DIRECTORY_DOWNLOADS + "/" + subfolder + "/";
            Uri target = null;
            if (overwrite) {
                try (Cursor c = r.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.MediaColumns._ID},
                        MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                        new String[]{relPath, name}, null)) {
                    if (c != null && c.moveToFirst()) {
                        target = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
                    }
                }
            }
            if (target == null) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
                target = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (target == null) throw new IllegalStateException("No se pudo crear el archivo");
            }
            try (OutputStream out = r.openOutputStream(target, "wt")) {
                if (out == null) throw new IllegalStateException("No se pudo abrir el archivo");
                out.write(bytes);
            }
            return target;
        } else {
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), subfolder);
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("No se pudo crear la carpeta");
            try (FileOutputStream out = new FileOutputStream(new File(dir, name), false)) {
                out.write(bytes);
            }
            return null; // en Android 8-9 no se comparte (necesitaría FileProvider)
        }
    }

    /** Conserva solo las últimas copias automáticas de un usuario. */
    private void pruneAutoBackups(String prefix) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver r = getContentResolver();
                String relPath = Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBFOLDER + "/" + AUTO_SUBFOLDER + "/";
                List<long[]> found = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try (Cursor c = r.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME},
                        MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                        new String[]{relPath, prefix + "%"},
                        MediaStore.MediaColumns.DISPLAY_NAME + " DESC")) {
                    while (c != null && c.moveToNext()) {
                        found.add(new long[]{c.getLong(0)});
                        names.add(c.getString(1));
                    }
                }
                for (int i = AUTO_BACKUPS_TO_KEEP; i < found.size(); i++) {
                    r.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, found.get(i)[0]), null, null);
                }
            } else {
                File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), DOWNLOAD_SUBFOLDER + "/" + AUTO_SUBFOLDER);
                File[] files = dir.listFiles((d, n) -> n.startsWith(prefix));
                if (files == null) return;
                Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
                for (int i = AUTO_BACKUPS_TO_KEEP; i < files.length; i++) //noinspection ResultOfMethodCallIgnored
                    files[i].delete();
            }
        } catch (Exception ignored) { }
    }

    private void shareUri(Uri uri, String mime, String name) {
        runOnUiThread(() -> {
            try {
                Intent send = new Intent(Intent.ACTION_SEND)
                        .setType(mime)
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, name)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "Compartir " + name));
            } catch (Exception ignored) { }
        });
    }

    private void showToast(final String msg) {
        runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show());
    }

    // ------------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------------
    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.evaluateJavascript("try{document.dispatchEvent(new Event('visibilitychange'));}catch(e){}", null);
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            // Guarda el progreso y hace la copia automática antes de que Android pueda cerrar la app
            webView.evaluateJavascript("try{ if(window.saveState) saveState(); if(window.apkAutoBackup) apkAutoBackup(); }catch(e){}", null);
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (updateManager != null) updateManager.release();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == NOTIF_PERMISSION_REQUEST_CODE && grantResults.length > 0
                && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            showToast("Sin permiso de notificaciones no se puede mostrar el recordatorio diario");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST_CODE) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                    int n = data.getClipData().getItemCount();
                    results = new Uri[n];
                    for (int i = 0; i < n; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        webView.evaluateJavascript(BACK_JS, value -> {
            if (!"true".equals(value)) {
                if (webView.canGoBack()) webView.goBack();
                else MainActivity.super.onBackPressed();
            }
        });
    }
}
