package com.asir.simulador;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Muestra la notificación diaria y vuelve a programar la del día siguiente. También reprograma tras reiniciar. */
public class ReminderReceiver extends BroadcastReceiver {

    static final String ACTION_FIRE = "com.asir.simulador.REMINDER_FIRE";
    private static final int NOTIFICATION_ID = 4202;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_FIRE.equals(action)) {
            showNotification(context);
        }
        // Siempre se reprograma: tras dispararse, tras reiniciar el móvil o tras actualizar la app
        ReminderScheduler.schedule(context);
    }

    private void showNotification(Context c) {
        if (!ReminderScheduler.prefs(c).getBoolean(ReminderScheduler.KEY_ENABLED, false)) return;
        ReminderScheduler.ensureChannel(c);
        String plan = ReminderScheduler.prefs(c).getString(ReminderScheduler.KEY_PLAN,
                "Repasa unos minutos tu plan de hoy en el Simulador ASIR");

        Intent open = new Intent(c, MainActivity.class)
                .setAction(MainActivity.ACTION_PLAN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 4203, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(c, ReminderScheduler.CHANNEL_ID)
                : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("📅 Tu plan de repaso de hoy")
                .setContentText(plan)
                .setStyle(new Notification.BigTextStyle().bigText(plan + "\n\nToca para empezar."))
                .setContentIntent(pi)
                .setAutoCancel(true);

        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIFICATION_ID, b.build());
            } catch (SecurityException ignored) {
                // Sin permiso de notificaciones (Android 13+): no se muestra
            }
        }
    }
}
