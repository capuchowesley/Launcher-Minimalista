package com.wpcapucho.terminalhome;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Temas do launcher. Cada tema define as 11 cores configuráveis, nesta ordem:
 * background, surface, text, muted, accent, prompt, success, warning, error,
 * border, shortcut.
 */
final class Themes {

    static final String[] COLOR_KEYS = {
            "background", "surface", "text", "muted", "accent", "prompt",
            "success", "warning", "error", "border", "shortcut"
    };

    static final Map<String, String[]> THEMES = new LinkedHashMap<>();

    static {
        // Paleta da amostra original: fundo preto esverdeado, cartões
        // verde-escuros, borda esverdeada e acentos verdes vivos.
        THEMES.put("verde", new String[]{
                "#0A120D", "#121C15", "#E6F0E8", "#8FA398", "#3DDC84", "#3DDC84",
                "#3DDC84", "#F5C542", "#F87171", "#243528", "#E6F0E8"});
        THEMES.put("ambar", new String[]{
                "#120D06", "#1D1509", "#F3E5C8", "#A68F63", "#F59E0B", "#FBBF24",
                "#A3E635", "#FACC15", "#F87171", "#3A2C14", "#FDE68A"});
        THEMES.put("gelo", new String[]{
                "#0A1016", "#111B24", "#DCEBF5", "#7C97A8", "#38BDF8", "#7DD3FC",
                "#34D399", "#FACC15", "#F87171", "#1E3444", "#BAE6FD"});
        THEMES.put("claro", new String[]{
                "#F4F4F0", "#FFFFFF", "#1F2937", "#6B7280", "#15803D", "#166534",
                "#15803D", "#B45309", "#B91C1C", "#D1D5DB", "#14532D"});
        THEMES.put("dracula", new String[]{
                "#282A36", "#343746", "#F8F8F2", "#6272A4", "#BD93F9", "#50FA7B",
                "#50FA7B", "#F1FA8C", "#FF5555", "#44475A", "#8BE9FD"});
        THEMES.put("nord", new String[]{
                "#2E3440", "#3B4252", "#ECEFF4", "#8892A6", "#88C0D0", "#A3BE8C",
                "#A3BE8C", "#EBCB8B", "#BF616A", "#4C566A", "#8FBCBB"});
        THEMES.put("solarized-dark", new String[]{
                "#002B36", "#073642", "#93A1A1", "#586E75", "#268BD2", "#859900",
                "#859900", "#B58900", "#DC322F", "#0E4A5A", "#2AA198"});
        THEMES.put("solarized-light", new String[]{
                "#FDF6E3", "#EEE8D5", "#586E75", "#93A1A1", "#268BD2", "#859900",
                "#859900", "#B58900", "#DC322F", "#D8CFB4", "#2AA198"});
        THEMES.put("monokai", new String[]{
                "#272822", "#32332B", "#F8F8F2", "#8A8B7A", "#A6E22E", "#66D9EF",
                "#A6E22E", "#E6DB74", "#F92672", "#45463A", "#FD971F"});
        THEMES.put("gruvbox", new String[]{
                "#282828", "#3C3836", "#EBDBB2", "#A89984", "#FABD2F", "#B8BB26",
                "#B8BB26", "#FE8019", "#FB4934", "#504945", "#83A598"});
        THEMES.put("tokyo-night", new String[]{
                "#1A1B26", "#24283B", "#C0CAF5", "#565F89", "#7AA2F7", "#9ECE6A",
                "#9ECE6A", "#E0AF68", "#F7768E", "#333A56", "#BB9AF7"});
        THEMES.put("catppuccin", new String[]{
                "#1E1E2E", "#313244", "#CDD6F4", "#7F849C", "#CBA6F7", "#A6E3A1",
                "#A6E3A1", "#F9E2AF", "#F38BA8", "#45475A", "#89DCEB"});
        THEMES.put("matrix", new String[]{
                "#000000", "#031503", "#B6FFB6", "#2F7D32", "#00FF41", "#00FF41",
                "#00FF41", "#CCFF00", "#FF3131", "#0A3D0A", "#39FF14"});
        THEMES.put("rosa", new String[]{
                "#160A12", "#22101C", "#FBE4F0", "#B07C96", "#F472B6", "#F9A8D4",
                "#6EE7B7", "#FCD34D", "#FB7185", "#3D1C31", "#FBCFE8"});
        THEMES.put("roxo", new String[]{
                "#100A1E", "#1B1230", "#E9E2FB", "#8B7DB8", "#A78BFA", "#C4B5FD",
                "#6EE7B7", "#FCD34D", "#F87171", "#2E2150", "#DDD6FE"});
        THEMES.put("laranja", new String[]{
                "#140B05", "#21130A", "#FBE9D9", "#B08A6B", "#FB923C", "#FDBA74",
                "#A3E635", "#FACC15", "#F87171", "#3D2512", "#FED7AA"});
        THEMES.put("monocromatico", new String[]{
                "#101010", "#1C1C1C", "#E5E5E5", "#8A8A8A", "#FFFFFF", "#FFFFFF",
                "#D4D4D4", "#E5E5E5", "#A3A3A3", "#333333", "#F5F5F5"});
        THEMES.put("alto-contraste", new String[]{
                "#000000", "#000000", "#FFFFFF", "#E8E8E8", "#FFFF00", "#00FFFF",
                "#00FF00", "#FFFF00", "#FF4040", "#FFFFFF", "#FFFF00"});
    }

    private Themes() {
    }

    /** Aceita variações com acento/maiúsculas e devolve o id canônico, ou null. */
    static String canonical(String name) {
        if (name == null) return null;
        String n = name.trim().toLowerCase(java.util.Locale.ROOT)
                .replace("á", "a").replace("â", "a").replace("ã", "a")
                .replace("é", "e").replace("í", "i").replace("ó", "o")
                .replace("ú", "u").replace("ç", "c").replace('_', '-')
                .replace(" ", "-");
        if (n.equals("amber")) n = "ambar";
        if (n.equals("ice")) n = "gelo";
        if (n.equals("light")) n = "claro";
        if (n.equals("green")) n = "verde";
        if (n.equals("monochrome") || n.equals("mono")) n = "monocromatico";
        if (n.equals("high-contrast")) n = "alto-contraste";
        return THEMES.containsKey(n) ? n : null;
    }
}
