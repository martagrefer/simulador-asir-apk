package com.asir.simulador;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Calendar;

/** Programa (o cancela) el recordatorio diario de estudio. */
public final class ReminderScheduler {

    static final String PREFS = "simulador_asir_prefs";
    static final String KEY_ENABLED = "reminder_enabled";
    static final String KEY_HOUR = "reminder_hour";
    static final String KEY_MINUTE = "reminder_minute";
    static final String KEY_PLAN = "plan_summary";
    static final String CHANNEL_ID = "recordatorio_diario";
    private static final int REQUEST_CODE = 4201;

    private ReminderScheduler() { }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Recordatorio diario de estudio", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("Aviso diario con tu plan de repaso del Simulador ASIR");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ReminderReceiver.ACTION_FIRE);
        return PendingIntent.getBroadcast(c, REQUEST_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Programa la siguiente alarma según las preferencias guardadas (o la cancela si está desactivado). */
    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = alarmIntent(c);
        am.cancel(pi);
        SharedPreferences p = prefs(c);
        if (!p.getBoolean(KEY_ENABLED, false)) return;

        Calendar next = Calendar.getInstance();
        next.set(Calendar.HOUR_OF_DAY, p.getInt(KEY_HOUR, 17));
        next.set(Calendar.MINUTE, p.getInt(KEY_MINUTE, 0));
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);
        if (next.getTimeInMillis() <= System.currentTimeMillis() + 30_000) {
            next.add(Calendar.DAY_OF_YEAR, 1);
        }
        // Alarma no exacta (no requiere permisos especiales) pero permitida en modo reposo
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.getTimeInMillis(), pi);
    }
}
