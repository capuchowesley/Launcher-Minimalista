package com.wpcapucho.terminalhome;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

/**
 * Notificações do próprio launcher (teste e fim do timer).
 *
 * A permissão POST_NOTIFICATIONS (Android 13+) é pedida em tempo de
 * execução só pelos comandos notifications/notify/timer — nunca na
 * abertura do app. Sem a declaração no manifesto, o interruptor
 * "Permitir notificações" nas configurações do app fica cinza.
 */
final class Notify {

    static final String CHANNEL_ID = "launcher";
    private static final int ID_TEST = 1001;
    private static final int ID_TIMER = 1002;

    private Notify() {
    }

    /** Cria o canal (idempotente; obrigatório no Android 8+). */
    static void ensureChannel(Context ctx) {
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Launcher Minimalista",
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("Avisos do launcher: fim do timer e testes "
                + "pedidos pelo comando notifications.");
        nm.createNotificationChannel(channel);
    }

    /** true se o app pode postar notificações agora. */
    static boolean canPost(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33
                && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    /** true se falta pedir a permissão em tempo de execução (API 33+). */
    static boolean needsPermission(Context ctx) {
        return Build.VERSION.SDK_INT >= 33
                && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED;
    }

    static boolean postTest(Context ctx) {
        return post(ctx, ID_TEST, "Launcher Minimalista",
                "Notificação de teste — as notificações do launcher estão ativas.");
    }

    static boolean postCustom(Context ctx, String text) {
        return post(ctx, ID_TEST, "Launcher Minimalista", text);
    }

    static boolean postTimerDone(Context ctx, long seconds) {
        return post(ctx, ID_TIMER, "⏰ Timer terminou",
                "O timer de " + seconds + "s chegou ao fim.");
    }

    private static boolean post(Context ctx, int id, String title, String text) {
        if (!canPost(ctx)) return false;
        ensureChannel(ctx);
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;
        Intent open = new Intent(ctx, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                ctx, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .build();
        try {
            nm.notify(id, notification);
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }
}
