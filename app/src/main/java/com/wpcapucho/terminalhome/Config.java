package com.wpcapucho.terminalhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Configuração persistente em SharedPreferences privadas do app.
 * Tudo é editável por linha de comando (config / shellrc / theme).
 * Nenhum dado sai do aparelho.
 */
final class Config {

    private static final String PREFS = "terminalhome";
    private static final Pattern HEX = Pattern.compile("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$");
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9._-]{1,32}$");

    /** Chaves conhecidas e valores padrão (ordem de exibição). */
    static final Map<String, String> DEFAULTS = new LinkedHashMap<>();

    static {
        DEFAULTS.put("username", "musica");
        DEFAULTS.put("hostname", "m55");
        DEFAULTS.put("prompt.format", "{user}@{host}:~$");
        // Vazio = saudação automática da amostra ("$ date — boa tarde, musica").
        DEFAULTS.put("greeting", "");
        DEFAULTS.put("theme", "verde");
        DEFAULTS.put("clock.24h", "true");
        // Segundos visíveis ao lado do relógio, como na amostra.
        DEFAULTS.put("clock.seconds", "true");
        DEFAULTS.put("font.size", "14");
        DEFAULTS.put("shortcuts.show", "true");
        // Atalhos em linhas numeradas, como na amostra original.
        DEFAULTS.put("shortcuts.size", "grande");
        // Notificação recebida ecoa como saída do terminal (leitura opcional).
        DEFAULTS.put("notifications.echo", "true");
        // Teclado da tela inicial: builtin = painel próprio nas cores do
        // tema (padrão); system = teclado do Android. Outros apps não
        // são afetados em nenhum dos modos.
        DEFAULTS.put("keyboard.mode", "builtin");
        // Tamanho do painel: grande = padrão do teclado Samsung do
        // usuário (teclas altas, painel quase de borda a borda);
        // normal = tamanho compacto da 2.3.0.
        DEFAULTS.put("keyboard.size", "grande");
        // Altura do painel grande: baixa = padrão (2.3.4), normal =
        // altura da 2.3.3, alta = altura da 2.3.2.
        DEFAULTS.put("keyboard.height", "baixa");
        String[] verde = Themes.THEMES.get("verde");
        for (int i = 0; i < Themes.COLOR_KEYS.length; i++) {
            DEFAULTS.put("color." + Themes.COLOR_KEYS[i], verde[i]);
        }
    }

    private final SharedPreferences prefs;

    Config(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        migrateFromStage1();
    }

    /**
     * Migração da etapa 1 (v2.0.x): as chaves simples theme/username/
     * hostname viram cfg.*; atalhos e notas já usam as mesmas chaves
     * e o mesmo formato, então são preservados como estão.
     */
    private void migrateFromStage1() {
        SharedPreferences.Editor e = null;
        for (String key : new String[]{"username", "hostname"}) {
            String old = prefs.getString(key, null);
            if (old != null && !prefs.contains("cfg." + key)) {
                if (e == null) e = prefs.edit();
                e.putString("cfg." + key, old);
            }
        }
        if (e != null) e.apply();
        if (!prefs.contains("cfg.theme")) {
            String oldTheme = prefs.getString("theme", null);
            String canon = Themes.canonical(oldTheme);
            if (canon != null) applyTheme(canon);
        }
    }

    String get(String key) {
        String def = DEFAULTS.get(key);
        return prefs.getString("cfg." + key, def);
    }

    boolean getBool(String key) {
        return "true".equalsIgnoreCase(get(key));
    }

    int getInt(String key, int fallback) {
        try {
            return Integer.parseInt(get(key));
        } catch (Exception e) {
            return fallback;
        }
    }

    private int rawColor(String name) {
        try {
            // Força opaco: cor salva com alfa baixo (#00RRGGBB) deixaria
            // textos/cartões invisíveis sobre o fundo.
            return Color.parseColor(get("color." + name)) | 0xFF000000;
        } catch (Exception e) {
            return Color.WHITE;
        }
    }

    private static double luminance(int color) {
        return (0.299 * Color.red(color)
                + 0.587 * Color.green(color)
                + 0.114 * Color.blue(color)) / 255.0;
    }

    /** Cor do tema atual (ou verde) para a chave, como reserva legível. */
    private int themeColor(String name) {
        String canon = Themes.canonical(get("theme"));
        String[] palette = Themes.THEMES.get(canon != null ? canon : "verde");
        for (int i = 0; i < Themes.COLOR_KEYS.length; i++) {
            if (Themes.COLOR_KEYS[i].equals(name)) {
                try {
                    return Color.parseColor(palette[i]) | 0xFF000000;
                } catch (Exception e) {
                    return Color.WHITE;
                }
            }
        }
        return Color.WHITE;
    }

    int color(String name) {
        int value = rawColor(name);
        if (name.equals("background")) {
            return value;
        }
        int bg = rawColor("background");
        // Rede de segurança visual (1.3.1): se uma cor salva/migrada
        // ficar praticamente igual ao fundo, o elemento some da tela.
        // Nesse caso usa a cor correspondente do tema atual. Cartões
        // (surface/border) só caem para o tema se os dois sumirem —
        // surface igual ao fundo com borda visível é escolha válida
        // (ex.: tema alto-contraste).
        boolean invisible;
        if (name.equals("surface")) {
            invisible = Math.abs(luminance(value) - luminance(bg)) < 0.02
                    && Math.abs(luminance(rawColor("border")) - luminance(bg)) < 0.02;
        } else if (name.equals("border")) {
            invisible = Math.abs(luminance(value) - luminance(bg)) < 0.02
                    && Math.abs(luminance(rawColor("surface")) - luminance(bg)) < 0.02;
        } else {
            invisible = Math.abs(luminance(value) - luminance(bg)) < 0.04;
        }
        return invisible ? themeColor(name) : value;
    }

    String prompt() {
        String fmt = get("prompt.format");
        if (fmt == null || fmt.isEmpty()) fmt = "{user}@{host}:~$";
        return fmt.replace("{user}", get("username"))
                .replace("{host}", get("hostname")) + " ";
    }

    /**
     * Define uma chave com validação. Retorna null em caso de sucesso
     * ou uma mensagem de erro em pt-BR.
     */
    String set(String key, String value) {
        if (key == null || !DEFAULTS.containsKey(key)) {
            return "chave desconhecida: " + key + " (veja 'config list')";
        }
        if (value == null) value = "";
        value = value.trim();

        if (key.startsWith("color.")) {
            if (!HEX.matcher(value).matches()) {
                return "cor inválida: use #RRGGBB (ex.: #4ADE80)";
            }
            prefs.edit()
                    .putString("cfg." + key, value.toUpperCase(java.util.Locale.ROOT))
                    .putString("cfg.theme", "custom")
                    .apply();
            return null;
        }
        switch (key) {
            case "username":
            case "hostname":
                if (!NAME.matcher(value).matches()) {
                    return "use 1-32 caracteres: letras, números, '.', '_' ou '-'";
                }
                break;
            case "clock.24h":
            case "clock.seconds":
            case "shortcuts.show":
            case "notifications.echo": {
                String v = value.toLowerCase(java.util.Locale.ROOT);
                if (v.equals("sim") || v.equals("on") || v.equals("1")) v = "true";
                if (v.equals("nao") || v.equals("não") || v.equals("off") || v.equals("0")) v = "false";
                if (!v.equals("true") && !v.equals("false")) {
                    return "valor deve ser true ou false";
                }
                value = v;
                break;
            }
            case "font.size": {
                int n;
                try {
                    n = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    return "font.size deve ser um número entre 10 e 24";
                }
                if (n < 10 || n > 24) return "font.size deve ficar entre 10 e 24";
                break;
            }
            case "theme": {
                String canon = Themes.canonical(value);
                if (canon == null) return "tema desconhecido (veja 'theme list')";
                applyTheme(canon);
                return null;
            }
            case "prompt.format":
                if (value.isEmpty() || value.length() > 60) {
                    return "prompt.format: 1-60 caracteres; use {user} e {host}";
                }
                break;
            case "greeting":
                if (value.length() > 160) return "greeting: no máximo 160 caracteres";
                break;
            case "keyboard.mode": {
                String v = value.toLowerCase(java.util.Locale.ROOT);
                if (v.equals("proprio") || v.equals("próprio") || v.equals("interno")
                        || v.equals("built-in") || v.equals("launcher")) v = "builtin";
                if (v.equals("sistema") || v.equals("android")) v = "system";
                if (!v.equals("builtin") && !v.equals("system")) {
                    return "keyboard.mode deve ser builtin ou system";
                }
                value = v;
                break;
            }
            case "keyboard.size": {
                String v = value.toLowerCase(java.util.Locale.ROOT);
                if (v.equals("large") || v.equals("big")) v = "grande";
                if (v.equals("small") || v.equals("pequeno")) v = "normal";
                if (!v.equals("grande") && !v.equals("normal")) {
                    return "keyboard.size deve ser grande ou normal";
                }
                value = v;
                break;
            }
            case "keyboard.height": {
                String v = value.toLowerCase(java.util.Locale.ROOT);
                if (v.equals("baixo") || v.equals("low")) v = "baixa";
                if (v.equals("alto") || v.equals("high")) v = "alta";
                if (v.equals("media") || v.equals("média")
                        || v.equals("medio") || v.equals("médio")) v = "normal";
                if (!v.equals("baixa") && !v.equals("normal")
                        && !v.equals("alta")) {
                    return "keyboard.height deve ser baixa, normal ou alta";
                }
                value = v;
                break;
            }
            case "shortcuts.size": {
                String v = value.toLowerCase(java.util.Locale.ROOT);
                if (v.equals("large") || v.equals("big")) v = "grande";
                if (v.equals("small") || v.equals("pequeno")) v = "normal";
                if (!v.equals("grande") && !v.equals("normal")) {
                    return "shortcuts.size deve ser grande ou normal";
                }
                value = v;
                break;
            }
            default:
                break;
        }
        prefs.edit().putString("cfg." + key, value).apply();
        return null;
    }

    void applyTheme(String canonicalName) {
        String[] colors = Themes.THEMES.get(canonicalName);
        if (colors == null) return;
        SharedPreferences.Editor e = prefs.edit();
        e.putString("cfg.theme", canonicalName);
        for (int i = 0; i < Themes.COLOR_KEYS.length; i++) {
            e.putString("cfg.color." + Themes.COLOR_KEYS[i], colors[i]);
        }
        e.apply();
    }

    void reset(String key) {
        SharedPreferences.Editor e = prefs.edit();
        if (key == null || key.equals("all")) {
            for (String k : DEFAULTS.keySet()) e.remove("cfg." + k);
        } else {
            e.remove("cfg." + key);
            if (key.startsWith("color.")) {
                e.putString("cfg.theme", "custom");
            }
        }
        e.apply();
    }

    /** Todas as chaves conhecidas com o valor atual. */
    Map<String, String> all() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : DEFAULTS.keySet()) out.put(k, get(k));
        return out;
    }

    // ---------- aliases ----------
    Map<String, String> aliases() {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (e.getKey().startsWith("alias.") && e.getValue() instanceof String) {
                out.put(e.getKey().substring(6), (String) e.getValue());
            }
        }
        return out;
    }

    void setAlias(String name, String command) {
        prefs.edit().putString("alias." + name, command).apply();
    }

    boolean removeAlias(String name) {
        if (!prefs.contains("alias." + name)) return false;
        prefs.edit().remove("alias." + name).apply();
        return true;
    }

    // ---------- notas ----------
    List<String> notes() {
        List<String> out = new ArrayList<>();
        String raw = prefs.getString("notes", "");
        if (raw != null && !raw.isEmpty()) {
            for (String line : raw.split("\n")) out.add(line);
        }
        return out;
    }

    void saveNotes(List<String> notes) {
        prefs.edit().putString("notes", String.join("\n", notes)).apply();
    }

    // ---------- atalhos ----------
    static final class Shortcut {
        String name;
        String target; // pkg:... | url:... | tel: | sms: | intent:camera|settings|files|music
        boolean pinned;

        Shortcut(String name, String target, boolean pinned) {
            this.name = name;
            this.target = target;
            this.pinned = pinned;
        }
    }

    /** Atalhos padrão da amostra original, na ordem e com os fixados dela. */
    private static List<Shortcut> defaultShortcuts() {
        List<Shortcut> out = new ArrayList<>();
        out.add(new Shortcut("telefone", "tel:", true));
        out.add(new Shortcut("mensagens", "intent:messages", true));
        out.add(new Shortcut("whatsapp", "pkg:com.whatsapp", true));
        out.add(new Shortcut("youtube", "pkg:com.google.android.youtube", true));
        out.add(new Shortcut("gmail", "pkg:com.google.android.gm", false));
        out.add(new Shortcut("maps", "pkg:com.google.android.apps.maps", false));
        out.add(new Shortcut("spotify", "pkg:com.spotify.music", false));
        out.add(new Shortcut("github", "pkg:com.github.android", false));
        return out;
    }

    /** Padrões antigos (v1.0/v1.1), para migrar quem não personalizou. */
    private static List<Shortcut> legacyDefaultShortcuts() {
        List<Shortcut> out = new ArrayList<>();
        out.add(new Shortcut("telefone", "tel:", true));
        out.add(new Shortcut("whatsapp", "pkg:com.whatsapp", true));
        out.add(new Shortcut("chrome", "pkg:com.android.chrome", true));
        out.add(new Shortcut("play-store", "pkg:com.android.vending", false));
        out.add(new Shortcut("camera", "intent:camera", false));
        out.add(new Shortcut("gmail", "pkg:com.google.android.gm", false));
        out.add(new Shortcut("youtube", "pkg:com.google.android.youtube", false));
        out.add(new Shortcut("configuracoes", "intent:settings", false));
        return out;
    }

    private static boolean sameShortcuts(List<Shortcut> a, List<Shortcut> b) {
        if (a.size() != b.size()) return false;
        for (Shortcut s : a) {
            boolean found = false;
            for (Shortcut t : b) {
                if (s.name.equals(t.name) && s.target.equals(t.target)
                        && s.pinned == t.pinned) {
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    /** Restaura os atalhos padrão da amostra (shortcut reset). */
    List<Shortcut> resetShortcuts() {
        List<Shortcut> out = defaultShortcuts();
        saveShortcuts(out);
        return out;
    }

    List<Shortcut> shortcuts() {
        List<Shortcut> out = new ArrayList<>();
        String raw = prefs.getString("shortcuts", null);
        if (raw != null) {
            for (String line : raw.split("\n")) {
                if (line.trim().isEmpty()) continue;
                String[] parts = line.split("\t", -1);
                if (parts.length >= 2) {
                    out.add(new Shortcut(parts[0], parts[1],
                            parts.length >= 3 && parts[2].equals("1")));
                }
            }
        }
        // Sem lista salva ou lista vazia (ex.: todos removidos): usa os
        // atalhos padrão da amostra para a tela nunca ficar sem atalhos.
        if (out.isEmpty()) {
            out = defaultShortcuts();
            saveShortcuts(out);
            return out;
        }
        // Quem atualiza ainda com os padrões antigos, sem personalizar,
        // migra para os padrões da amostra. Lista personalizada fica.
        if (sameShortcuts(out, legacyDefaultShortcuts())) {
            out = defaultShortcuts();
            saveShortcuts(out);
            return out;
        }
        // A ordem salva é a ordem da tela (editável no modo "editar").
        return out;
    }

    void saveShortcuts(List<Shortcut> list) {
        StringBuilder sb = new StringBuilder();
        for (Shortcut s : list) {
            sb.append(s.name).append('\t').append(s.target).append('\t')
                    .append(s.pinned ? "1" : "0").append('\n');
        }
        prefs.edit().putString("shortcuts", sb.toString()).apply();
    }
}
