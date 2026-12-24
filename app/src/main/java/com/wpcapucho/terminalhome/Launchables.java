package com.wpcapucho.terminalhome;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Coisas que dá para abrir digitando o nome: aplicativos lançáveis
 * (descobertos via <queries> MAIN/LAUNCHER, sem QUERY_ALL_PACKAGES)
 * e telas oficiais das Configurações do Android.
 *
 * Casamento de nome sem diferenciar maiúsculas nem acentos, com
 * relevância: nome exato, depois prefixo do nome, depois início de
 * palavra, depois "contém".
 */
final class Launchables {

    private Launchables() { }

    /** "Configurações" -> "configuracoes"; espaços viram um só. */
    static String normalize(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{Mn}+", "");
        return n.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    /**
     * Relevância do casamento nome x busca (ambos normalizados):
     * 0 exato, 1 prefixo do nome, 2 início de palavra, 3 contém,
     * -1 não casa. Busca vazia casa tudo com relevância 1.
     */
    static int matchScore(String nameNorm, String queryNorm) {
        if (queryNorm.isEmpty()) return 1;
        if (nameNorm.equals(queryNorm)) return 0;
        if (nameNorm.startsWith(queryNorm)) return 1;
        for (String word : nameNorm.split("[^a-z0-9]+")) {
            if (!word.isEmpty() && word.startsWith(queryNorm)) return 2;
        }
        if (nameNorm.contains(queryNorm)) return 3;
        return -1;
    }

    // ------------------------------------------------------------ apps

    static final class AppEntry {
        final String label;
        final String pkg;
        final String labelNorm;

        AppEntry(String label, String pkg) {
            this.label = label;
            this.pkg = pkg;
            this.labelNorm = normalize(label);
        }
    }

    /** Apps que casam com a busca, ordenados por relevância e nome. */
    static List<AppEntry> matchApps(List<AppEntry> apps, String query) {
        String q = normalize(query);
        List<AppEntry> out = new ArrayList<>();
        for (AppEntry app : apps) {
            if (matchScore(app.labelNorm, q) >= 0
                    || (!q.isEmpty() && app.pkg.toLowerCase(Locale.ROOT)
                            .contains(q))) {
                out.add(app);
            }
        }
        out.sort(Comparator
                .comparingInt((AppEntry a) -> {
                    int s = matchScore(a.labelNorm, q);
                    return s >= 0 ? s : 4;
                })
                .thenComparing(a -> a.labelNorm));
        return out;
    }

    // ---------------------------------------------------- configurações

    static final class SettingEntry {
        /** Nome curto mostrado no chip, ex.: "wifi". */
        final String name;
        /** Frase que resolve para esta tela ao enviar, ex.:
         *  "configurações wifi" (evita colidir com o comando wifi). */
        final String phrase;
        final String action;
        /** Palavras extras de busca, já normalizadas. */
        final String[] keywords;
        final String nameNorm;
        final String phraseNorm;

        SettingEntry(String name, String action, String... keywords) {
            this.name = name;
            this.phrase = name.equals("configurações")
                    ? name : "configurações " + name;
            this.action = action;
            this.keywords = keywords;
            this.nameNorm = normalize(name);
            this.phraseNorm = normalize(phrase);
        }

        int score(String queryNorm) {
            int best = matchScore(nameNorm, queryNorm);
            if (best == 0) return 0;
            for (String kw : keywords) {
                int s = matchScore(kw, queryNorm);
                if (s >= 0 && (best < 0 || s < best)) best = s;
            }
            return best;
        }

        /** Ordenação: casamento pelo nome vem antes do por palavra-chave. */
        int rank(String queryNorm) {
            int byName = matchScore(nameNorm, queryNorm);
            if (byName >= 0) return byName;
            int best = -1;
            for (String kw : keywords) {
                int s = matchScore(kw, queryNorm);
                if (s >= 0 && (best < 0 || s < best)) best = s;
            }
            return best < 0 ? 99 : 10 + best;
        }

        boolean exact(String queryNorm) {
            if (nameNorm.equals(queryNorm) || phraseNorm.equals(queryNorm)) {
                return true;
            }
            for (String kw : keywords) {
                if (kw.equals(queryNorm)) return true;
            }
            return false;
        }
    }

    private static SettingEntry setting(String name, String action,
                                        String... keywords) {
        return new SettingEntry(name, action, keywords);
    }

    /** Telas das Configurações do Android (intents oficiais). */
    static final List<SettingEntry> SETTINGS = buildSettings();

    private static List<SettingEntry> buildSettings() {
        List<SettingEntry> list = new ArrayList<>();
        list.add(setting("configurações", Settings.ACTION_SETTINGS,
                "ajustes", "config", "settings"));
        list.add(setting("wifi", Settings.ACTION_WIFI_SETTINGS,
                "wi-fi", "internet", "rede sem fio"));
        list.add(setting("rede", Settings.ACTION_WIRELESS_SETTINGS,
                "internet", "conexoes", "dados moveis", "movel"));
        list.add(setting("bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS,
                "bt"));
        list.add(setting("tela", Settings.ACTION_DISPLAY_SETTINGS,
                "display", "brilho", "fonte", "tamanho da fonte"));
        list.add(setting("som", Settings.ACTION_SOUND_SETTINGS,
                "audio", "volume", "toque"));
        list.add(setting("bateria", Intent.ACTION_POWER_USAGE_SUMMARY,
                "energia", "consumo"));
        list.add(setting("aplicativos", Settings.ACTION_APPLICATION_SETTINGS,
                "apps", "aplicacoes"));
        list.add(setting("notificações",
                "android.settings.NOTIFICATION_SETTINGS", "avisos"));
        list.add(setting("acessibilidade",
                Settings.ACTION_ACCESSIBILITY_SETTINGS, "acesso"));
        list.add(setting("armazenamento",
                Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
                "espaco", "memoria"));
        list.add(setting("localização",
                Settings.ACTION_LOCATION_SOURCE_SETTINGS, "gps", "local"));
        list.add(setting("segurança", Settings.ACTION_SECURITY_SETTINGS,
                "senha", "bloqueio", "pin", "padrao"));
        list.add(setting("privacidade", Settings.ACTION_PRIVACY_SETTINGS,
                "permissoes"));
        list.add(setting("contas", Settings.ACTION_SYNC_SETTINGS,
                "sincronizacao", "google"));
        list.add(setting("data e hora", Settings.ACTION_DATE_SETTINGS,
                "relogio", "fuso"));
        list.add(setting("idioma", Settings.ACTION_LOCALE_SETTINGS,
                "lingua", "language"));
        list.add(setting("teclado", Settings.ACTION_INPUT_METHOD_SETTINGS,
                "entrada", "metodo de entrada"));
        list.add(setting("papel de parede", Intent.ACTION_SET_WALLPAPER,
                "wallpaper", "fundo"));
        list.add(setting("tela inicial", Settings.ACTION_HOME_SETTINGS,
                "launcher", "app de tela inicial", "padrao"));
        list.add(setting("aplicativos padrão",
                Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
                "padrao", "defaults"));
        list.add(setting("vpn", Settings.ACTION_VPN_SETTINGS));
        list.add(setting("nfc", Settings.ACTION_NFC_SETTINGS,
                "aproximacao"));
        list.add(setting("impressão", Settings.ACTION_PRINT_SETTINGS,
                "impressora", "print"));
        list.add(setting("sobre o telefone",
                Settings.ACTION_DEVICE_INFO_SETTINGS,
                "sobre", "versao", "android"));
        list.add(setting("desenvolvedor",
                Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                "opcoes do desenvolvedor", "usb"));
        if (Build.VERSION.SDK_INT >= 31) {
            list.add(setting("biometria",
                    Settings.ACTION_BIOMETRIC_ENROLL,
                    "impressao digital", "digital", "rosto"));
        }
        return list;
    }

    /** Configurações que casam com a busca, por relevância e nome. */
    static List<SettingEntry> matchSettings(String query) {
        String q = normalize(query);
        List<SettingEntry> out = new ArrayList<>();
        for (SettingEntry s : SETTINGS) {
            if (s.score(q) >= 0) out.add(s);
        }
        out.sort(Comparator
                .comparingInt((SettingEntry s) -> s.rank(q))
                .thenComparing(s -> s.nameNorm));
        return out;
    }

    /** Tela de configuração com nome/frase/palavra-chave exatos, ou null. */
    static SettingEntry exactSetting(String query) {
        String q = normalize(query);
        if (q.isEmpty()) return null;
        for (SettingEntry s : SETTINGS) {
            if (s.exact(q)) return s;
        }
        return null;
    }

    /**
     * Abre a tela de configuração pela intent oficial. Se o aparelho
     * não tiver essa tela, avisa honestamente e abre as Configurações
     * gerais como alternativa.
     */
    static void openSetting(MainActivity host, SettingEntry entry) {
        host.print("abrindo configurações: " + entry.name + " ...");
        try {
            Intent i = new Intent(entry.action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            host.startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            host.warn("este aparelho não tem a tela '" + entry.name
                    + "'; abrindo as Configurações gerais.");
            try {
                Intent i = new Intent(Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                host.startActivity(i);
            } catch (Exception e2) {
                host.err("não consegui abrir as Configurações.");
            }
        }
    }
}
