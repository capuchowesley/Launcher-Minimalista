package com.wpcapucho.terminalhome;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Acesso de leitura de notificações — OPT-IN e revogável.
 *
 * Só funciona se o usuário ativar manualmente em Configurações do
 * sistema (comando 'notifications access'). Serve apenas para os
 * comandos 'notifications list' e 'reply' no terminal e, se
 * 'notifications.echo' estiver ligado (padrão), cada notificação nova
 * ecoa na tela do launcher como saída do terminal.
 *
 * Privacidade: as notificações ativas ficam SOMENTE em memória, nunca
 * são salvas em disco, nunca saem do aparelho e são apagadas quando o
 * serviço desconecta. O serviço é protegido por
 * BIND_NOTIFICATION_LISTENER_SERVICE (só o sistema pode conectá-lo).
 */
public class LauncherNotificationListener extends NotificationListenerService {

    /** Instância conectada (null quando o acesso está desligado). */
    private static volatile LauncherNotificationListener instance;

    /** Quem imprime o eco no terminal (a tela, quando em primeiro plano). */
    interface EchoSink {
        void onNotificationEcho(Entry entry);
    }

    private static volatile EchoSink echoSink;

    /** Eco aguardando a tela voltar (só em memória, no máximo 20). */
    private static final ArrayDeque<Entry> echoQueue = new ArrayDeque<>();

    /** Deduplicação: chave+conteúdo vistos há pouco não ecoam de novo. */
    private final Map<String, Long> recentEchoes = new HashMap<>();

    /** Notificações ativas, só em memória. */
    private final List<Entry> entries =
            Collections.synchronizedList(new ArrayList<>());

    /** Uma notificação ativa, com a ação de resposta rápida se houver. */
    static final class Entry {
        final String key;
        final String pkg;
        final String appLabel;
        final String title;
        final String text;
        final long postTime;
        /** Ação com RemoteInput (responder), ou null se não oferece. */
        final Notification.Action replyAction;

        Entry(String key, String pkg, String appLabel, String title,
              String text, long postTime, Notification.Action replyAction) {
            this.key = key;
            this.pkg = pkg;
            this.appLabel = appLabel;
            this.title = title;
            this.text = text;
            this.postTime = postTime;
            this.replyAction = replyAction;
        }

        boolean canReply() {
            return replyAction != null && replyAction.actionIntent != null
                    && replyAction.getRemoteInputs() != null
                    && replyAction.getRemoteInputs().length > 0;
        }
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        refresh();
    }

    @Override
    public void onListenerDisconnected() {
        entries.clear();
        synchronized (echoQueue) {
            echoQueue.clear();
        }
        recentEchoes.clear();
        if (instance == this) instance = null;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        refresh();
        maybeEcho(sbn);
    }

    /**
     * Ecoa a notificação nova como saída do terminal: na hora se a tela
     * estiver em primeiro plano, ou numa fila só em memória (máx. 20)
     * para imprimir quando o usuário voltar ao launcher.
     */
    private void maybeEcho(StatusBarNotification sbn) {
        // Não ecoa as notificações do próprio launcher (timer/notify).
        if (getPackageName().equals(sbn.getPackageName())) return;
        if (!echoEnabled()) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        // Contínuas (mídia, download...) e resumos de grupo viram spam.
        if (sbn.isOngoing()
                || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Entry entry = toEntry(sbn);
        if (entry.title.isEmpty() && entry.text.isEmpty()) return;
        // Mesma notificação repostada/atualizada sem mudar: ecoa uma vez.
        String signature = entry.key + "\n" + entry.title + "\n" + entry.text;
        long now = System.currentTimeMillis();
        synchronized (recentEchoes) {
            Long last = recentEchoes.get(signature);
            if (last != null && now - last < 15_000) return;
            recentEchoes.put(signature, now);
            if (recentEchoes.size() > 100) {
                recentEchoes.entrySet().removeIf(e -> now - e.getValue() > 60_000);
            }
        }
        EchoSink sink = echoSink;
        if (sink != null) {
            sink.onNotificationEcho(entry);
        } else {
            synchronized (echoQueue) {
                echoQueue.addLast(entry);
                while (echoQueue.size() > 20) echoQueue.removeFirst();
            }
        }
    }

    /** Config 'notifications.echo' (padrão ligado), lida direto das prefs. */
    private boolean echoEnabled() {
        try {
            String value = getSharedPreferences("terminalhome", MODE_PRIVATE)
                    .getString("cfg.notifications.echo", "true");
            return !"false".equalsIgnoreCase(value);
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * A tela registra-se ao voltar ao primeiro plano (e recebe a fila
     * acumulada) e desregistra-se ao sair.
     */
    static void setEchoSink(EchoSink sink) {
        echoSink = sink;
        if (sink == null) return;
        List<Entry> pending;
        synchronized (echoQueue) {
            pending = new ArrayList<>(echoQueue);
            echoQueue.clear();
        }
        for (Entry entry : pending) sink.onNotificationEcho(entry);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        refresh();
    }

    /** Recarrega a lista em memória a partir das notificações ativas. */
    private void refresh() {
        List<Entry> fresh = new ArrayList<>();
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    // Ignora as notificações do próprio launcher.
                    if (getPackageName().equals(sbn.getPackageName())) continue;
                    fresh.add(toEntry(sbn));
                }
            }
        } catch (Exception ignored) {
            // Sem acesso ou erro do sistema: lista vazia, sem inventar.
        }
        fresh.sort(Comparator.comparingLong((Entry e) -> e.postTime).reversed());
        synchronized (entries) {
            entries.clear();
            entries.addAll(fresh);
        }
    }

    private Entry toEntry(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        Bundle extras = n != null ? n.extras : null;
        String title = extras != null
                ? charSeq(extras.getCharSequence(Notification.EXTRA_TITLE)) : "";
        String text = extras != null
                ? charSeq(extras.getCharSequence(Notification.EXTRA_TEXT)) : "";
        if (text.isEmpty() && extras != null) {
            text = charSeq(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        }
        Notification.Action reply = null;
        if (n != null && n.actions != null) {
            for (Notification.Action action : n.actions) {
                if (action.getRemoteInputs() != null
                        && action.getRemoteInputs().length > 0
                        && action.actionIntent != null) {
                    reply = action;
                    break;
                }
            }
        }
        return new Entry(sbn.getKey(), sbn.getPackageName(),
                appLabel(sbn.getPackageName()), title, text,
                sbn.getPostTime(), reply);
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            return String.valueOf(pm.getApplicationLabel(info));
        } catch (Exception e) {
            return pkg;
        }
    }

    private static String charSeq(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    // ------------------------------------------------------------ uso externo

    /** true se o usuário ativou o acesso nas configurações do sistema. */
    static boolean isAccessEnabled(Context ctx) {
        if (instance != null) return true;
        String enabled = Settings.Secure.getString(
                ctx.getContentResolver(), "enabled_notification_listeners");
        if (enabled == null) return false;
        ComponentName me = new ComponentName(ctx,
                LauncherNotificationListener.class);
        for (String flat : enabled.split(":")) {
            ComponentName cn = ComponentName.unflattenFromString(flat);
            if (me.equals(cn)) return true;
        }
        return false;
    }

    /** true se o serviço está conectado e pode listar agora. */
    static boolean isConnected() {
        return instance != null;
    }

    /** Cópia da lista atual (mais recentes primeiro). */
    static List<Entry> snapshot() {
        LauncherNotificationListener self = instance;
        if (self == null) return new ArrayList<>();
        self.refresh();
        synchronized (self.entries) {
            return new ArrayList<>(self.entries);
        }
    }

    /**
     * Envia a resposta rápida da notificação. Retorna null em sucesso
     * ou a mensagem de erro. Quem chama já confirmou com o usuário.
     */
    static String sendReply(Entry entry, String text) {
        if (entry == null || !entry.canReply()) {
            return "essa notificação não oferece resposta rápida.";
        }
        try {
            RemoteInput[] inputs = entry.replyAction.getRemoteInputs();
            Intent fillIn = new Intent();
            Bundle results = new Bundle();
            for (RemoteInput input : inputs) {
                results.putCharSequence(input.getResultKey(), text);
            }
            RemoteInput.addResultsToIntent(inputs, fillIn, results);
            entry.replyAction.actionIntent.send(null, 0, fillIn);
            return null;
        } catch (PendingIntent.CanceledException e) {
            return "a notificação expirou ou foi cancelada pelo app de origem.";
        } catch (Exception e) {
            return "erro ao responder: " + MainActivity.friendly(e);
        }
    }
}
