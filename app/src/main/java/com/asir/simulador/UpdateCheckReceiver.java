package com.asir.simulador;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * Comprobación diaria de actualizaciones (a las 12:00), aunque la app esté cerrada.
 * Si hay una Release más nueva en GitHub, muestra una notificación; al tocarla se abre la app
 * con el aviso de actualización. Cada versión se notifica una sola vez.
 */
public class UpdateCheckReceiver extends BroadcastReceiver {

    static final String ACTION_CHECK = "com.asir.simulador.UPDATE_CHECK";
    static final String CHANNEL_ID = "actualizaciones";
    private static final String KEY_NOTIFIED_VERSION = "update_notified_version";
    private static final int CHECK_HOUR = 12;
    private static final int REQUEST_CODE = 4301;
    private static final int NOTIFICATION_ID = 4302;

    @Override
    public void onReceive(Context context, Intent intent) {
        final Context app = context.getApplicationContext();
        // Siempre se deja programada la del día siguiente
        schedule(app);
        if (intent == null || !ACTION_CHECK.equals(intent.getAction())) return;
        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                check(app);
            } catch (Exception ignored) {
                // Sin conexión o GitHub no responde: se vuelve a intentar mañana (o al abrir la app)
            } finally {
                pending.finish();
            }
        }).start();
    }

    private static void check(Context c) throws Exception {
        JSONObject rel = UpdateManager.fetchLatest(c);
        if (rel == null) return;
        String version = rel.optString("version");
        String current = UpdateManager.currentVersionName(c);
        if (rel.optString("url", "").isEmpty() || UpdateManager.compareVersions(version, current) <= 0) return;
        SharedPreferences p = ReminderScheduler.prefs(c);
        if (version.equals(p.getString(KEY_NOTIFIED_VERSION, ""))) return; // ya avisada
        if (notifyUpdate(c, version, current, rel.optString("notes", ""))) p.edit().putString(KEY_NOTIFIED_VERSION, version).apply();
    }

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Actualizaciones de la app", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("Aviso cuando hay una versión nueva de Nodo for ASIR");
                nm.createNotificationChannel(ch);
            }
        }
    }

    // Título de la notificación: primera línea de las notas de la Release (sin # ni **), si la hay
    private static String headline(String notes) {
        if (notes == null) return "";
        for (String line : notes.split("\\r?\\n")) {
            String s = line.replaceAll("^[#>\\-*\\s]+", "").replace("**", "").trim();
            if (!s.isEmpty()) return s.length() > 80 ? s.substring(0, 77) + "…" : s;
        }
        return "";
    }

    private static boolean notifyUpdate(Context c, String version, String current, String notes) {
        ensureChannel(c);
        String head = headline(notes);
        Intent open = new Intent(c, MainActivity.class)
                .setAction(MainActivity.ACTION_UPDATE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 4303, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String text = "Versión " + version + " disponible (tienes la " + current + "). Toca para actualizar.";
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(c, CHANNEL_ID)
                : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(head.isEmpty() ? "⬆️ Nueva actualización de Nodo for ASIR" : head)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;
        try {
            nm.notify(NOTIFICATION_ID, b.build());
            return true;
        } catch (SecurityException e) {
            return false; // sin permiso de notificaciones (Android 13+)
        }
    }

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, UpdateCheckReceiver.class).setAction(ACTION_CHECK);
        return PendingIntent.getBroadcast(c, REQUEST_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Programa la próxima comprobación a las 12:00 (hoy si aún no han dado, si no mañana). */
    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Calendar next = Calendar.getInstance();
        next.set(Calendar.HOUR_OF_DAY, CHECK_HOUR);
        next.set(Calendar.MINUTE, 0);
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);
        if (next.getTimeInMillis() <= System.currentTimeMillis() + 30_000) next.add(Calendar.DAY_OF_YEAR, 1);
        // Alarma no exacta (no requiere permisos especiales) pero permitida en modo reposo
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.getTimeInMillis(), alarmIntent(c));
    }
}
