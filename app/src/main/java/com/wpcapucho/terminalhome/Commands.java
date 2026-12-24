package com.wpcapucho.terminalhome;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.telephony.SmsManager;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileReader;
import java.net.InetAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Todos os comandos do terminal. Regras de segurança:
 * - nenhum comando executa shell arbitrário nem concatena entrada em shell;
 * - rede só HTTPS (exceto whois na porta 43, avisado, e ping ICMP);
 * - permissões perigosas só são pedidas quando o comando é usado;
 * - trabalho longo roda fora da thread principal e pode ser cancelado (ctrlc).
 */
final class Commands {

    private final MainActivity host;
    private final Config config;
    private final Map<String, Cmd> cmds = new LinkedHashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** Confirmação pendente (SMS/reply): só executa se o usuário digitar
     *  'confirmo' em seguida, sem alias poder pular esta etapa. */
    private Runnable pendingConfirm;
    private long pendingConfirmExpiresAt;

    private Runnable timerRunnable;
    private long timerEndsAt;

    private boolean torchOn;
    private String torchCameraId;

    /** Cache em memória dos apps lançáveis (sugestões ao digitar).
     *  Atualizado em segundo plano ao abrir/voltar ao launcher. */
    private volatile List<Launchables.AppEntry> appCache;
    private volatile long appCacheAt;
    private volatile boolean appCacheLoading;

    private interface HandlerFn {
        void run(String[] args, String rest);
    }

    private static final class Cmd {
        final String usage;
        final String desc;
        final HandlerFn fn;

        Cmd(String usage, String desc, HandlerFn fn) {
            this.usage = usage;
            this.desc = desc;
            this.fn = fn;
        }
    }

    Commands(MainActivity host) {
        this.host = host;
        this.config = host.config;
        registerAll();
    }

    Set<String> names() {
        return cmds.keySet();
    }

    private void cmd(String name, String usage, String desc, HandlerFn fn) {
        cmds.put(name, new Cmd(usage, desc, fn));
    }

    // -------------------------------------------------------------- execução

    void execute(String line) {
        String trimmed = line.trim();
        List<String> rawTokens = tokenize(trimmed);
        if (rawTokens.isEmpty()) return;
        // Confirmação explícita (SMS/reply) é tratada ANTES dos aliases:
        // nenhum alias consegue pular ou forjar o 'confirmo'.
        if (pendingConfirm != null) {
            Runnable action = pendingConfirm;
            pendingConfirm = null;
            if (System.currentTimeMillis() > pendingConfirmExpiresAt) {
                host.warn("a confirmação expirou; nada foi enviado. "
                        + "repita o comando se ainda quiser.");
            } else if (trimmed.equalsIgnoreCase("confirmo")) {
                action.run();
                return;
            } else if (trimmed.equalsIgnoreCase("cancelar")) {
                host.warn("cancelado; nada foi enviado.");
                return;
            } else {
                host.warn("confirmação cancelada; nada foi enviado.");
                // segue e executa o que foi digitado
            }
        } else if (trimmed.equalsIgnoreCase("confirmo")) {
            host.err("nenhuma confirmação pendente.");
            return;
        }
        String expanded = expandAliases(trimmed);
        List<String> tokens = tokenize(expanded);
        if (tokens.isEmpty()) return;
        String name = tokens.get(0).toLowerCase(Locale.ROOT);
        Cmd c = cmds.get(name);
        if (c == null) {
            // Não é comando: pode ser atalho, aplicativo ou tela de
            // configuração com esse nome (a linha inteira, pois nome
            // de app pode ter espaços, ex.: "google maps").
            // Comando conhecido sempre tem prioridade (acima).
            if (openByName(expanded.trim(), true)) return;
            host.err("comando não encontrado: " + name);
            String suggestion = closest(name);
            if (suggestion != null) host.print("você quis dizer '" + suggestion + "'?");
            host.print("digite 'help' para listar os comandos, ou o nome "
                    + "de um aplicativo para abrir.");
            return;
        }
        String[] args = tokens.subList(1, tokens.size()).toArray(new String[0]);
        String rest = String.join(" ", args);
        try {
            c.fn.run(args, rest);
        } catch (Exception e) {
            host.err("erro em '" + name + "': " + MainActivity.friendly(e));
        }
    }

    private String expandAliases(String line) {
        for (int depth = 0; depth < 3; depth++) {
            int space = line.indexOf(' ');
            String first = (space < 0 ? line : line.substring(0, space))
                    .toLowerCase(Locale.ROOT);
            String target = config.aliases().get(first);
            if (target == null) return line;
            line = target + (space < 0 ? "" : line.substring(space));
        }
        return line;
    }

    /** Pede confirmação digitada ('confirmo') com validade de 60s. */
    private void askConfirm(Runnable action) {
        pendingConfirm = action;
        pendingConfirmExpiresAt = System.currentTimeMillis() + 60_000;
        host.warn("digite 'confirmo' em até 60s para enviar, "
                + "ou 'cancelar' para desistir.");
    }

    private String closest(String name) {
        String best = null;
        int bestDist = 3;
        for (String candidate : cmds.keySet()) {
            int d = levenshtein(name, candidate);
            if (d < bestDist) {
                bestDist = d;
                best = candidate;
            }
        }
        return best;
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            prev = cur;
        }
        return prev[b.length()];
    }

    /** Divide a linha respeitando aspas simples e duplas. */
    static List<String> tokenize(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean has = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                } else if (ch == '\\' && quote == '"' && i + 1 < line.length()) {
                    cur.append(line.charAt(++i));
                } else {
                    cur.append(ch);
                }
                has = true;
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
                has = true;
            } else if (Character.isWhitespace(ch)) {
                if (has || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
            } else {
                cur.append(ch);
                has = true;
            }
        }
        if (has || cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private Net.Sink sink() {
        return new Net.Sink() {
            @Override public void line(String s) { host.print(s); }
            @Override public boolean cancelled() { return host.isCancelled(); }
        };
    }

    // ---------------------------------------------------------------- registro

    private void registerAll() {
        cmd("help", "help [comando]", "lista comandos ou detalha um deles", this::help);
        cmd("about", "about", "sobre este launcher", (a, r) -> host.print(
                "Launcher Minimalista 2.4.2\n"
                        + "terminal CLI como tela inicial, sem anúncios, sem rastreamento\n"
                        + "e sem dependências de terceiros. configurações e notas ficam\n"
                        + "só neste aparelho. digite 'tutorial' para começar."));
        cmd("alias", "alias [nome=comando | rm nome]", "apelidos de comandos", this::alias);
        cmd("apps", "apps [busca]", "lista aplicativos instalados (busca sem acento/caixa;\n"
                        + "  ao digitar, as sugestões mostram os apps que casam)", this::apps);
        cmd("arp", "arp", "tabela ARP (limitada pelo Android)", this::arp);
        cmd("battery", "battery", "detalhes da bateria", (a, r) -> host.print(Sys.batteryText(host)));
        cmd("bbman", "bbman", "informações do sistema (equivalente)", (a, r) -> {
            host.print("bbman não existe neste launcher; equivalente:");
            host.print(Sys.sysinfoText(host));
        });
        cmd("beep", "beep", "emite um bip", (a, r) -> beep());
        cmd("bluetooth", "bluetooth [on|off|info]", "estado do Bluetooth", this::bluetooth);
        cmd("brightness", "brightness [0-100|auto]", "brilho da tela", this::brightness);
        cmd("calc", "calc <expressão>", "calculadora (parser seguro)", (a, r) -> {
            if (r.isEmpty()) { host.err("uso: calc 12*8+4"); return; }
            try {
                host.ok(r + " = " + Calc.format(Calc.eval(r)));
            } catch (IllegalArgumentException e) {
                host.err("calc: " + e.getMessage());
            }
        });
        cmd("call", "call [número]", "abre o discador (não liga sozinho)", this::call);
        cmd("changelog", "changelog", "novidades da versão", (a, r) -> host.print(
                "2.4.2 — botão visível para trocar de teclado: no\n"
                + "painel próprio, '⌨ android' na fileira utilitária;\n"
                + "com o teclado do Android, chip '⌨ launcher' acima\n"
                + "da entrada volta ao painel. Sem digitar comando,\n"
                + "mantendo foco, texto e cursor; a escolha persiste.\n"
                + "2.4.1 — sugestões de aplicativos e configurações ao\n"
                + "digitar: a primeira letra já indica comandos, apps\n"
                + "instalados e telas de configuração que casam, e a\n"
                + "lista filtra conforme você digita (sem acento/caixa).\n"
                + "Toque num chip de app/configuração para abrir; digitar\n"
                + "o nome exato e enviar também abre (ambíguo lista as\n"
                + "opções). Vale também depois de open/apps, com tab.\n"
                + "2.4.0 — sugestões contextuais: ao digitar um comando\n"
                + "(ex.: config), a fileira acima da entrada mostra todos\n"
                + "os subcomandos dele (list, get, set...) e o próximo\n"
                + "nível (chaves, temas, valores); tab completa no\n"
                + "contexto. Vale para todos os comandos com opções.\n"
                + "2.3.4 — teclado grande mais um pouco mais baixo (letras\n"
                + "46dp); altura ajustável: keyboard height baixa|normal|alta\n"
                + "(baixa = padrão, normal = 2.3.3, alta = 2.3.2).\n"
                + "2.3.3 — teclado grande um pouco mais baixo (letras 50dp),\n"
                + "mantendo a largura corrigida e a fonte de 20sp.\n"
                + "2.3.2 — correção da largura do teclado grande: painel com\n"
                + "largura explícita (tela − 12dp), sem teclas cortadas nas\n"
                + "bordas; placeholder da entrada encurtado.\n"
                + "2.3.1 — teclado próprio no padrão de tamanho do teclado\n"
                + "Samsung: painel quase de borda a borda, teclas altas\n"
                + "(letras 56dp, fonte 20sp). keyboard size normal volta\n"
                + "ao tamanho compacto.\n"
                + "2.3.0 — teclado próprio do launcher nas cores do tema, só\n"
                + "nesta tela (keyboard builtin|system), com foco automático\n"
                + "do cursor ao tocar na entrada.\n"
                + "2.2.1 — notificação recebida ecoa como saída do terminal\n"
                + "(config notifications.echo) e SMS direto aceita número\n"
                + "formatado, sem abrir o app de mensagens.\n"
                + "2.2.0 — etapa 3: notificações autorizáveis (notifications/\n"
                + "notify, timer notificando, leitura opcional com list/reply)\n"
                + "e SMS direto com prévia e confirmação. Interface igual.\n"
                + "2.1.0 — etapa 2: comandos do modelo (help completo A-Z,\n"
                + "sem o prefixo TUI: weather, xt), 18 temas e configuração\n"
                + "total por linha de comando.\n"
                + "2.0.1 — rolagem da área de atalhos/saída e chip de tema\n"
                + "clicável (alterna o tema ao tocar).\n"
                + "2.0.0 — aplicativo novo do zero: interface da amostra do\n"
                + "Space + comandos básicos, validada no aparelho."));
        cmd("clear", "clear", "limpa a saída", (a, r) -> host.clearOutput());
        cmd("cntcts", "cntcts [busca]", "contatos (pede permissão ao usar)", this::contacts);
        cmd("config", "config list|get|set|reset|export|import",
                "configurações por linha de comando", this::configCmd);
        cmd("ctrlc", "ctrlc", "cancela comando longo/timer", (a, r) -> {
            host.cancelCurrent();
            host.warn("cancelado.");
        });
        cmd("curl", "curl <url https>", "baixa uma URL HTTPS (limites de tamanho/tempo)", this::curl);
        cmd("date", "date", "data e hora", (a, r) -> host.print(new SimpleDateFormat(
                "EEEE, dd 'de' MMMM 'de' yyyy, HH:mm:ss", new Locale("pt", "BR")).format(new Date())));
        cmd("devutils", "devutils", "utilidades de desenvolvimento", (a, r) -> host.print(
                "utilidades disponíveis: calc, regex, curl, htmlextract,\n"
                        + "nslookup, whois, tcping, ping, ifconfig, sysinfo."));
        cmd("donate", "donate", "apoiar o projeto", (a, r) -> host.print(
                "nenhum canal de doação configurado nesta versão. obrigado!"));
        cmd("echo", "echo <texto>", "repete o texto", (a, r) -> host.print(r));
        cmd("exit", "exit", "sai para segundo plano", (a, r) -> {
            host.print("até logo. (o launcher continua como tela inicial)");
            host.moveTaskToBack(true);
        });
        cmd("flash", "flash [on|off|toggle]", "lanterna", this::flash);
        cmd("history", "history [clear]", "histórico da sessão (não é salvo)", this::history);
        cmd("hostname", "hostname [nome]", "mostra ou define o host do prompt", (a, r) -> {
            if (a.length == 0) host.print(config.get("hostname"));
            else setConfigAndRefresh("hostname", a[0]);
        });
        cmd("htmlextract", "htmlextract <url https>", "extrai o texto de uma página", this::htmlExtract);
        cmd("ifconfig", "ifconfig", "interfaces e endereços de rede", (a, r) ->
                host.async(() -> host.print(Sys.ifconfigText(host))));
        cmd("keyboard",
                "keyboard [builtin|system|size grande|size normal|"
                        + "height baixa|height normal|height alta]",
                "teclado da tela inicial: builtin = painel próprio nas cores\n"
                        + "  do tema, só neste launcher; system = teclado do Android;\n"
                        + "  size grande = padrão Samsung (padrão), normal = compacto;\n"
                        + "  height baixa (padrão) | normal | alta = altura do painel\n"
                        + "  trocar sem digitar: botão '⌨ android' no painel /\n"
                        + "  chip '⌨ launcher' acima da entrada (modo system)\n"
                        + "  (também: config set keyboard.mode / keyboard.size /\n"
                        + "  keyboard.height)",
                this::keyboardCmd);
        cmd("lanscan", "lanscan [início fim]", "procura aparelhos na sua rede local", this::lanScan);
        cmd("location", "location", "sua localização (pede permissão ao usar)", (a, r) ->
                withLocation(loc -> host.print(
                        String.format(Locale.US, "latitude: %.6f%nlongitude: %.6f%nprecisão: %.0f m (%s)",
                                loc.getLatitude(), loc.getLongitude(),
                                loc.getAccuracy(), loc.getProvider()))));
        cmd("ls", "ls", "lista atalhos", (a, r) -> listShortcuts());
        cmd("music", "music [play|pause|next|prev]", "música", this::music);
        cmd("myip", "myip", "seu IP público e local", this::myIp);
        cmd("neofetch", "neofetch", "resumo do sistema com arte ASCII", this::neofetch);
        cmd("netstat", "netstat", "estado da rede ativa", (a, r) -> host.print(Sys.netstatText(host)));
        cmd("note", "note <texto>", "adiciona uma nota", this::noteAdd);
        cmd("notes", "notes [rm n|clear]", "lista notas", this::notes);
        cmd("notifications", "notifications [list|access|test|settings]",
                "notificações e leitura opcional; recebidas ecoam no terminal\n"
                        + "  (config set notifications.echo false desliga o eco)",
                this::notifications);
        cmd("notify", "notify [texto]", "posta uma notificação do launcher",
                (a, r) -> notificationsTest(r));
        cmd("nslookup", "nslookup <host>", "resolve um nome (DNS)", this::nslookup);
        cmd("open", "open <nome|url>", "abre atalho, aplicativo, tela de configuração ou site\n"
                        + "  (ao digitar, as sugestões filtram apps e configurações;\n"
                        + "  nome ambíguo lista as opções)", (a, r) -> {
            if (r.isEmpty()) { host.err("uso: open whatsapp"); return; }
            openByName(r.trim());
        });
        cmd("add", "add <nome> <url|pacote>", "cria atalho", this::shortcutAdd);
        cmd("rm", "rm <nome>", "remove atalho", (a, r) -> shortcutRemove(r.trim()));
        cmd("pin", "pin <nome>", "fixa atalho no topo", (a, r) -> shortcutPin(r.trim(), true));
        cmd("unpin", "unpin <nome>", "desfixa atalho", (a, r) -> shortcutPin(r.trim(), false));
        cmd("ping", "ping <host> [vezes]", "ping ICMP real", this::ping);
        cmd("portscan", "portscan <host> [portas] --confirmo-autorizacao",
                "testa portas (só rede própria/autorizada)", this::portScan);
        cmd("pwd", "pwd", "diretório atual (virtual)", (a, r) ->
                host.print("/home/" + config.get("username")));
        cmd("rate", "rate", "avaliar na Play Store", this::rate);
        cmd("refresh", "refresh", "atualiza relógio, status e atalhos", (a, r) -> {
            host.refreshChrome();
            host.ok("atualizado.");
        });
        cmd("restart", "restart", "reinicia a tela do launcher", (a, r) -> {
            host.ok("reiniciando a tela...");
            host.restartLauncher();
        });
        cmd("regex", "regex <padrão> <texto>", "testa expressão regular", this::regex);
        cmd("reply", "reply <n> <texto>",
                "responde a notificação n (exige notifications access)",
                this::reply);
        cmd("rss", "rss <url https>", "lê um feed RSS/Atom (HTTPS)", this::rss);
        cmd("search", "search <termos>", "busca na web", (a, r) -> {
            if (r.isEmpty()) { host.err("uso: search terminal android"); return; }
            try {
                host.openTarget("url:https://duckduckgo.com/?q="
                        + URLEncoder.encode(r, "UTF-8"), "search");
            } catch (Exception e) {
                host.err("search: " + MainActivity.friendly(e));
            }
        });
        cmd("share", "share <texto>", "compartilha texto", (a, r) -> {
            if (r.isEmpty()) { host.err("uso: share texto"); return; }
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, r);
            host.startActivity(Intent.createChooser(i, "Compartilhar"));
        });
        cmd("shell", "shell", "sobre shell arbitrário", (a, r) -> host.print(
                "shell arbitrário é desativado por segurança: nenhum comando\n"
                        + "aqui executa código livre nem passa entrada para um shell.\n"
                        + "use os comandos permitidos (veja 'help'): ping, ifconfig,\n"
                        + "curl, nslookup, whois, tcping, sysinfo e outros."));
        cmd("shellrc", "shellrc", "mostra a configuração em formato de arquivo", (a, r) ->
                host.print(shellrcText(false)));
        cmd("shortcut", "shortcut [list|add|rm|pin|unpin|reset]",
                "gerencia atalhos (reset = padrões da amostra)", this::shortcutCmd);
        cmd("sms", "sms <número> <mensagem> | sms open [número]",
                "envia SMS direto do terminal, sem abrir o app de mensagens\n"
                        + "  ex.: sms 11999998888 oi, tudo bem?\n"
                        + "  aceita número formatado: sms (11) 99999-8888 oi\n"
                        + "  pede prévia e confirmação digitada ('confirmo') antes\n"
                        + "  de enviar; 'sms' sozinho abre o app de mensagens",
                this::sms);
        cmd("speedtest", "speedtest", "velocidade aproximada (usa ~5 MB de dados)", this::speedtest);
        cmd("status", "status", "resumo rápido", (a, r) -> host.print(
                new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date())
                        + " · bateria " + Sys.batteryPercent(host) + "% · "
                        + Sys.networkSummary(host)));
        cmd("sysinfo", "sysinfo", "informações do aparelho", (a, r) -> host.print(Sys.sysinfoText(host)));
        cmd("tcping", "tcping <host> [porta]", "tempo de conexão TCP", this::tcping);
        cmd("theme", "theme list|<nome>|current|random", "temas de cores", this::theme);
        cmd("time", "time", "hora atual", (a, r) -> host.print(new SimpleDateFormat(
                config.getBool("clock.24h") ? "HH:mm:ss" : "hh:mm:ss a",
                Locale.getDefault()).format(new Date())));
        cmd("timer", "timer <90|90s|5m|1h|cancel|status>", "temporizador", this::timer);
        cmd("traceroute", "traceroute <host>", "rota aproximada via TTL", this::traceroute);
        cmd("weather", "weather [cidade]", "clima (Open-Meteo)", this::weather);
        cmd("xt", "xt", "informativo", (a, r) -> host.print(
                "xt não faz parte deste launcher; veja 'help' para o que existe."));
        cmd("tutorial", "tutorial", "guia rápido", (a, r) -> host.print(TUTORIAL));
        cmd("uninstall", "uninstall <app|pacote>", "desinstala app (confirmação do sistema)",
                this::uninstall);
        cmd("username", "username [nome]", "mostra ou define o usuário do prompt", (a, r) -> {
            if (a.length == 0) host.print(config.get("username"));
            else setConfigAndRefresh("username", a[0]);
        });
        cmd("vibrate", "vibrate [ms]", "vibra o aparelho", this::vibrate);
        cmd("volume", "volume [0-100|up|down|mute]", "volume de mídia", this::volume);
        cmd("whoami", "whoami", "usuário atual", (a, r) -> host.print(config.get("username")));
        cmd("whois", "whois <domínio>", "consulta WHOIS (porta 43, texto puro)", this::whois);
        cmd("wifi", "wifi [on|off|settings]", "Wi-Fi", this::wifi);
        cmd("wifiinfo", "wifiinfo", "detalhes do Wi-Fi", (a, r) -> host.print(Sys.wifiText(host)));
    }

    private static final String TUTORIAL =
            "guia rápido\n"
            + "  help                 lista todos os comandos\n"
            + "  help <comando>       explica um comando\n"
            + "  apps                 aplicativos instalados; open <nome> abre\n"
            + "  ls                   atalhos; add/rm/pin gerenciam\n"
            + "  theme list           temas; theme dracula aplica\n"
            + "  config list          todas as configurações\n"
            + "  config set username seu-nome\n"
            + "  config set color.accent #FF00AA\n"
            + "  atalhos em linhas: botão 'editar' fixa/move/remove;\n"
            + "  shortcut reset volta aos atalhos da amostra\n"
            + "  linhas compactas: config set shortcuts.size normal\n"
            + "  alias ll=ls          cria apelido de comando\n"
            + "  note comprar café    salva nota; notes lista\n"
            + "  ping google.com      rede; ifconfig, myip, nslookup...\n"
            + "  weather são paulo    clima; wifiinfo, bluetooth, flash...\n"
            + "  timer 5m             avisa com notificação/bip ao terminar\n"
            + "  notifications        status; notifications access ativa a\n"
            + "                       leitura opcional (list/reply); recebidas\n"
            + "                       ecoam aqui como saída do terminal\n"
            + "  sms 11999998888 oi   envia SMS direto do terminal, sem\n"
            + "                       abrir o app (pede confirmação)\n"
            + "  keyboard             teclado próprio do tema (builtin)\n"
            + "  keyboard system      usa o teclado do Android nesta tela\n"
            + "  (ou toque '⌨ android' no painel; '⌨ launcher' volta)\n"
            + "  keyboard size normal teclado compacto (grande = padrão)\n"
            + "  keyboard height alta altura do painel: baixa|normal|alta\n"
            + "  ctrlc                cancela comando longo\n"
            + "dica: digite um comando (ex.: config) e a fileira acima\n"
            + "da entrada mostra os subcomandos dele; toque num chip\n"
            + "ou use tab para completar (config → set → chave → valor).\n"
            + "dica: digite o começo do nome de um aplicativo ou de uma\n"
            + "configuração (ex.: w, con) e a fileira indica tudo que\n"
            + "pode abrir, filtrando a cada letra; toque no chip para\n"
            + "abrir, ou envie o nome exato. open/apps também sugerem.\n"
            + "toque longo num atalho fixa/desfixa. o chip de tema alterna ao tocar.";

    // ------------------------------------------------------------------- help

    private void help(String[] args, String rest) {
        if (args.length > 0) {
            Cmd c = cmds.get(args[0].toLowerCase(Locale.ROOT));
            if (c == null) {
                host.err("comando desconhecido: " + args[0]);
                return;
            }
            host.print(c.usage, config.color("accent"));
            host.print("  " + c.desc);
            return;
        }
        Map<Character, List<String>> groups = new TreeMap<>();
        for (String name : cmds.keySet()) {
            groups.computeIfAbsent(Character.toUpperCase(name.charAt(0)),
                    k -> new ArrayList<>()).add(name);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(cmds.size()).append(" comandos (help <comando> detalha):\n");
        for (Map.Entry<Character, List<String>> e : groups.entrySet()) {
            List<String> names = e.getValue();
            Collections.sort(names);
            sb.append(e.getKey()).append('\n');
            StringBuilder line = new StringBuilder("  ");
            for (String n : names) {
                if (line.length() + n.length() + 2 > 44) {
                    sb.append(line).append('\n');
                    line = new StringBuilder("  ");
                }
                line.append(n).append("  ");
            }
            sb.append(line).append('\n');
        }
        host.print(sb.toString().trim());
    }

    // ------------------------------------------------------------- atalhos/apps

    private Config.Shortcut findShortcut(String name) {
        for (Config.Shortcut s : config.shortcuts()) {
            if (s.name.equalsIgnoreCase(name)) return s;
        }
        return null;
    }

    /**
     * Apps lançáveis, do cache em memória. A descoberta usa a
     * declaração <queries> MAIN/LAUNCHER do manifesto (sem
     * QUERY_ALL_PACKAGES) e exclui o próprio launcher.
     */
    List<Launchables.AppEntry> launchableApps() {
        List<Launchables.AppEntry> cache = appCache;
        if (cache != null) return cache;
        return refreshAppCache();
    }

    /** Recarrega o cache agora (thread atual) e devolve a lista. */
    private synchronized List<Launchables.AppEntry> refreshAppCache() {
        Intent main = new Intent(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = host.getPackageManager()
                .queryIntentActivities(main, 0);
        Map<String, Launchables.AppEntry> byPkg = new LinkedHashMap<>();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(host.getPackageName())) continue;
            CharSequence label = ri.loadLabel(host.getPackageManager());
            byPkg.putIfAbsent(pkg, new Launchables.AppEntry(
                    label != null ? label.toString() : pkg, pkg));
        }
        List<Launchables.AppEntry> list = new ArrayList<>(byPkg.values());
        list.sort((x, y) -> x.labelNorm.compareTo(y.labelNorm));
        appCache = list;
        appCacheAt = System.currentTimeMillis();
        return list;
    }

    /**
     * Atualiza o cache em segundo plano se estiver velho (mais de
     * 60s) ou vazio, sem travar a digitação; ao terminar, a fileira
     * de sugestões é redesenhada.
     */
    void refreshAppCacheAsync() {
        if (appCacheLoading) return;
        if (appCache != null
                && System.currentTimeMillis() - appCacheAt < 60_000) return;
        appCacheLoading = true;
        host.runBackground(() -> {
            try {
                refreshAppCache();
            } finally {
                appCacheLoading = false;
            }
            host.runOnUiThread(host::updateSuggestionsPublic);
        });
    }

    /** App com nome ou pacote exatos (sem acento/caixa), ou o único
     *  que casa parcialmente; null se nenhum ou ambíguo. */
    private Launchables.AppEntry findApp(String query) {
        String q = Launchables.normalize(query);
        List<Launchables.AppEntry> exact = new ArrayList<>();
        for (Launchables.AppEntry app : launchableApps()) {
            if (app.labelNorm.equals(q) || app.pkg.equalsIgnoreCase(query)) {
                exact.add(app);
            }
        }
        if (exact.size() == 1) return exact.get(0);
        if (exact.size() > 1) return null;
        List<Launchables.AppEntry> matches =
                Launchables.matchApps(launchableApps(), query);
        return matches.size() == 1 ? matches.get(0) : null;
    }

    /**
     * Abre pelo nome: atalho, tela de configuração ou aplicativo.
     * Nome exato (ou casamento único) abre; nome ambíguo lista as
     * opções na saída em vez de abrir o errado.
     *
     * @param quietIfUnknown true quando chamado de uma linha que não
     *        é comando: se nada casar, devolve false sem imprimir
     *        erro (quem chamou mostra "comando não encontrado").
     * @return true se abriu ou listou opções.
     */
    private boolean openByName(String name, boolean quietIfUnknown) {
        Config.Shortcut s = findShortcut(name);
        if (s != null) {
            host.openShortcut(s);
            return true;
        }
        // Tela de configuração com nome exato ("configurações wifi",
        // "acessibilidade", "contas"...).
        Launchables.SettingEntry setting = Launchables.exactSetting(name);
        if (setting != null) {
            Launchables.openSetting(host, setting);
            return true;
        }
        // Aplicativo com nome/pacote exatos.
        String q = Launchables.normalize(name);
        List<Launchables.AppEntry> exactApps = new ArrayList<>();
        for (Launchables.AppEntry app : launchableApps()) {
            if (app.labelNorm.equals(q) || app.pkg.equalsIgnoreCase(name)) {
                exactApps.add(app);
            }
        }
        if (exactApps.size() == 1) {
            Launchables.AppEntry app = exactApps.get(0);
            host.print("abrindo " + app.label + " ...");
            host.launchPackage(app.pkg, app.label);
            return true;
        }
        if (name.startsWith("https://")) {
            host.openTarget("url:" + name, name);
            return true;
        }
        // Casamento parcial: só abre se for inequívoco somando
        // aplicativos e configurações.
        List<Launchables.AppEntry> apps =
                Launchables.matchApps(launchableApps(), name);
        List<Launchables.SettingEntry> settings =
                Launchables.matchSettings(name);
        int total = exactApps.size() + apps.size() + settings.size();
        if (exactApps.isEmpty() && total == 1) {
            if (!apps.isEmpty()) {
                Launchables.AppEntry app = apps.get(0);
                host.print("abrindo " + app.label + " ...");
                host.launchPackage(app.pkg, app.label);
            } else {
                Launchables.openSetting(host, settings.get(0));
            }
            return true;
        }
        if (total > 1) {
            StringBuilder sb = new StringBuilder();
            sb.append("'").append(name).append("' pode ser mais de um; ")
                    .append("digite o nome completo ou toque numa sugestão:\n");
            for (Launchables.AppEntry app : exactApps) {
                sb.append("  ").append(app.label)
                        .append("  (").append(app.pkg).append(")\n");
            }
            for (Launchables.AppEntry app : apps) {
                if (!exactApps.contains(app)) {
                    sb.append("  ").append(app.label).append("\n");
                }
            }
            for (Launchables.SettingEntry e : settings) {
                sb.append("  ⚙ ").append(e.name).append("\n");
            }
            host.print(sb.toString().trim());
            return true;
        }
        if (!name.contains(" ") && name.contains(".") && Net.validHost(name)) {
            host.openTarget("url:https://" + name, name);
            return true;
        }
        if (!quietIfUnknown) {
            host.err("não encontrei atalho, app nem configuração chamada '"
                    + name + "'.");
            host.print("veja 'apps' ou crie com 'add " + name + " <url|pacote>'.");
        }
        return false;
    }

    private void openByName(String name) {
        openByName(name, false);
    }

    private void apps(String[] args, String rest) {
        host.async(() -> {
            // Lista fresca ao pedir explicitamente.
            List<Launchables.AppEntry> list = refreshAppCache();
            String filter = Launchables.normalize(rest);
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (Launchables.AppEntry app : list) {
                if (!filter.isEmpty()
                        && Launchables.matchScore(app.labelNorm, filter) < 0
                        && !app.pkg.toLowerCase(Locale.ROOT)
                                .contains(filter)) continue;
                sb.append(app.label).append("  (").append(app.pkg).append(")\n");
                count++;
            }
            if (count == 0) {
                host.print("nenhum app encontrado" + (filter.isEmpty() ? "." : " para '" + rest + "'."));
            } else {
                host.print(count + " aplicativos (open <nome> abre):\n" + sb.toString().trim());
            }
        });
    }

    private void listShortcuts() {
        List<Config.Shortcut> list = config.shortcuts();
        if (list.isEmpty()) {
            host.print("nenhum atalho. crie com: add nome https://exemplo.com");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (Config.Shortcut s : list) {
            sb.append(s.pinned ? "* " : "  ").append("./").append(s.name)
                    .append("  -> ").append(s.target).append('\n');
        }
        host.print(sb.toString().trim());
    }

    private void shortcutAdd(String[] args, String rest) {
        if (args.length < 2) {
            host.err("uso: add <nome> <https://url | pacote.do.app | tel:numero>");
            return;
        }
        String name = args[0].toLowerCase(Locale.ROOT);
        if (!name.matches("^[a-z0-9._-]{1,32}$")) {
            host.err("nome do atalho: letras minúsculas, números, '.', '_' ou '-'");
            return;
        }
        String dest = args[1];
        String target;
        if (dest.startsWith("https://")) {
            target = "url:" + dest;
        } else if (dest.startsWith("tel:") || dest.startsWith("sms:")) {
            target = dest;
        } else if (dest.matches("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")) {
            target = "pkg:" + dest;
        } else {
            host.err("destino inválido: use URL https://, pacote (ex.: com.whatsapp) ou tel:numero");
            return;
        }
        List<Config.Shortcut> list = config.shortcuts();
        list.removeIf(s -> s.name.equals(name));
        list.add(new Config.Shortcut(name, target, false));
        config.saveShortcuts(list);
        host.refreshChrome();
        host.ok("atalho criado: ./" + name + " -> " + target);
    }

    private void shortcutRemove(String name) {
        if (name.isEmpty()) { host.err("uso: rm <nome>"); return; }
        List<Config.Shortcut> list = config.shortcuts();
        boolean removed = list.removeIf(s -> s.name.equalsIgnoreCase(name));
        if (!removed) {
            host.err("atalho não encontrado: " + name);
            return;
        }
        config.saveShortcuts(list);
        host.refreshChrome();
        host.ok("atalho removido: " + name);
    }

    private void shortcutPin(String name, boolean pin) {
        if (name.isEmpty()) { host.err("uso: " + (pin ? "pin" : "unpin") + " <nome>"); return; }
        List<Config.Shortcut> list = config.shortcuts();
        Config.Shortcut found = null;
        for (Config.Shortcut s : list) {
            if (s.name.equalsIgnoreCase(name)) found = s;
        }
        if (found == null) {
            host.err("atalho não encontrado: " + name);
            return;
        }
        found.pinned = pin;
        if (pin) {
            // pin pelo comando leva o atalho para o topo da lista.
            list.remove(found);
            list.add(0, found);
        }
        config.saveShortcuts(list);
        host.refreshChrome();
        host.ok((pin ? "fixado: " : "desfixado: ") + name);
    }

    private void shortcutCmd(String[] args, String rest) {
        if (args.length == 0 || args[0].equals("list")) {
            listShortcuts();
            return;
        }
        String[] sub = java.util.Arrays.copyOfRange(args, 1, args.length);
        String subRest = String.join(" ", sub);
        switch (args[0]) {
            case "add": shortcutAdd(sub, subRest); break;
            case "rm": shortcutRemove(subRest.trim()); break;
            case "pin": shortcutPin(subRest.trim(), true); break;
            case "unpin": shortcutPin(subRest.trim(), false); break;
            case "reset":
                config.resetShortcuts();
                host.refreshChrome();
                host.ok("atalhos restaurados para os padrões da amostra.");
                listShortcuts();
                break;
            default: host.err("uso: shortcut list|add|rm|pin|unpin|reset");
        }
    }

    // ------------------------------------------------------- config/tema/alias

    private void setConfigAndRefresh(String key, String value) {
        String error = config.set(key, value);
        if (error != null) {
            host.err(error);
            return;
        }
        host.refreshChrome();
        host.ok(key + " = " + config.get(key));
    }

    private void keyboardCmd(String[] args, String rest) {
        if (args.length == 0) {
            String mode = config.get("keyboard.mode");
            host.print("keyboard.mode = " + mode
                    + ("system".equals(mode)
                            ? " (teclado do Android nesta tela)"
                            : " (painel próprio, nas cores do tema, só neste launcher)"));
            host.print("keyboard.size = " + config.get("keyboard.size")
                    + ("normal".equals(config.get("keyboard.size"))
                            ? " (compacto)" : " (padrão do teclado Samsung)"));
            host.print("keyboard.height = " + config.get("keyboard.height")
                    + " (altura do painel grande: baixa|normal|alta)");
            host.print("alternar: keyboard builtin | keyboard system");
            host.print("ou toque: '⌨ android' no painel / '⌨ launcher' acima da entrada");
            host.print("tamanho:  keyboard size grande | keyboard size normal");
            host.print("altura:   keyboard height baixa | normal | alta");
            return;
        }
        if (args[0].equalsIgnoreCase("size")) {
            if (args.length < 2) {
                host.print("keyboard.size = " + config.get("keyboard.size"));
                host.print("uso: keyboard size grande|normal");
                return;
            }
            String sizeError = config.set("keyboard.size", args[1]);
            if (sizeError != null) {
                host.err(sizeError + " (use: keyboard size grande|normal)");
                return;
            }
            host.onKeyboardModeChanged();
            host.ok("keyboard.size = " + config.get("keyboard.size"));
            return;
        }
        if (args[0].equalsIgnoreCase("height")
                || args[0].equalsIgnoreCase("altura")) {
            if (args.length < 2) {
                host.print("keyboard.height = " + config.get("keyboard.height"));
                host.print("uso: keyboard height baixa|normal|alta");
                return;
            }
            String heightError = config.set("keyboard.height", args[1]);
            if (heightError != null) {
                host.err(heightError + " (use: keyboard height baixa|normal|alta)");
                return;
            }
            host.onKeyboardModeChanged();
            host.ok("keyboard.height = " + config.get("keyboard.height"));
            return;
        }
        String error = config.set("keyboard.mode", args[0]);
        if (error != null) {
            host.err(error + " (use: keyboard builtin|system)");
            return;
        }
        host.onKeyboardModeChanged();
        host.ok("keyboard.mode = " + config.get("keyboard.mode"));
    }

    private void configCmd(String[] args, String rest) {
        if (args.length == 0 || args[0].equals("list")) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : config.all().entrySet()) {
                sb.append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
            }
            host.print(sb.toString().trim());
            host.print("editar: config set <chave> <valor>");
            host.print("atalhos: shortcuts.show true|false · shortcuts.size grande|normal");
            return;
        }
        switch (args[0]) {
            case "get":
                if (args.length < 2 || !Config.DEFAULTS.containsKey(args[1])) {
                    host.err("uso: config get <chave> (veja 'config list')");
                } else {
                    host.print(args[1] + " = " + config.get(args[1]));
                }
                break;
            case "set": {
                if (args.length < 3) {
                    host.err("uso: config set <chave> <valor>");
                    break;
                }
                String value = String.join(" ",
                        java.util.Arrays.copyOfRange(args, 2, args.length));
                setConfigAndRefresh(args[1], value);
                break;
            }
            case "reset":
                if (args.length >= 2 && !args[1].equals("all")
                        && !Config.DEFAULTS.containsKey(args[1])) {
                    host.err("chave desconhecida: " + args[1]);
                    break;
                }
                config.reset(args.length >= 2 ? args[1] : "all");
                host.refreshChrome();
                host.ok("configuração restaurada" + (args.length >= 2 ? ": " + args[1] : " (tudo)"));
                break;
            case "export":
                exportConfig();
                break;
            case "import":
                importConfig(args);
                break;
            default:
                host.err("uso: config list|get|set|reset|export|import");
        }
    }

    private String shellrcText(boolean includePrivate) {
        StringBuilder sb = new StringBuilder();
        sb.append("# launcher-minimalista — configuração\n");
        for (Map.Entry<String, String> e : config.all().entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        for (Map.Entry<String, String> e : config.aliases().entrySet()) {
            sb.append("alias.").append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        for (Config.Shortcut s : config.shortcuts()) {
            sb.append("shortcut.").append(s.name).append('=').append(s.target)
                    .append(s.pinned ? " pinned" : "").append('\n');
        }
        if (includePrivate) {
            for (String note : config.notes()) {
                sb.append("note=").append(note).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private void exportConfig() {
        String text = shellrcText(true);
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("launcher-config", text));
        }
        host.warn("atenção: a exportação inclui suas notas e configurações.");
        host.print("copiado para a área de transferência. guarde em local seguro:");
        host.print(text);
    }

    private void importConfig(String[] args) {
        if (args.length < 2 || !args[1].equals("confirmo")) {
            host.warn("importar substitui configurações, aliases, atalhos e notas");
            host.print("pelo texto que estiver na área de transferência.");
            host.print("se é isso mesmo, rode: config import confirmo");
            return;
        }
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()
                || cm.getPrimaryClip().getItemCount() == 0) {
            host.err("área de transferência vazia.");
            return;
        }
        CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(host);
        if (clip == null) {
            host.err("não consegui ler a área de transferência.");
            return;
        }
        int applied = 0;
        int errors = 0;
        List<String> importedNotes = new ArrayList<>();
        List<Config.Shortcut> importedShortcuts = new ArrayList<>();
        boolean sawNotes = false;
        boolean sawShortcuts = false;
        for (String rawLine : clip.toString().split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq < 0) { errors++; continue; }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            if (Config.DEFAULTS.containsKey(key)) {
                if (config.set(key, value) == null) applied++;
                else errors++;
            } else if (key.startsWith("alias.") && key.length() > 6) {
                config.setAlias(key.substring(6), value);
                applied++;
            } else if (key.startsWith("shortcut.") && key.length() > 9) {
                sawShortcuts = true;
                boolean pinned = value.endsWith(" pinned");
                String target = pinned ? value.substring(0, value.length() - 7) : value;
                importedShortcuts.add(new Config.Shortcut(
                        key.substring(9), target, pinned));
                applied++;
            } else if (key.equals("note")) {
                sawNotes = true;
                importedNotes.add(value);
                applied++;
            } else {
                errors++;
            }
        }
        if (sawNotes) config.saveNotes(importedNotes);
        if (sawShortcuts) config.saveShortcuts(importedShortcuts);
        host.refreshChrome();
        host.ok("importação concluída: " + applied + " itens aplicados"
                + (errors > 0 ? ", " + errors + " linhas ignoradas" : "") + ".");
    }

    private void theme(String[] args, String rest) {
        if (args.length == 0 || args[0].equals("list")) {
            StringBuilder sb = new StringBuilder("temas disponíveis:\n");
            for (String name : Themes.THEMES.keySet()) {
                sb.append(name.equals(config.get("theme")) ? "* " : "  ")
                        .append(name).append('\n');
            }
            host.print(sb.toString().trim());
            host.print("aplicar: theme <nome> · cores individuais: config set color.*");
            return;
        }
        if (args[0].equals("current")) {
            host.print("tema atual: " + config.get("theme"));
            return;
        }
        if (args[0].equals("random")) {
            List<String> names = new ArrayList<>(Themes.THEMES.keySet());
            String pick = names.get(new Random().nextInt(names.size()));
            config.applyTheme(pick);
            host.refreshChrome();
            host.ok("tema aplicado: " + pick);
            return;
        }
        String canon = Themes.canonical(args[0]);
        if (canon == null) {
            host.err("tema desconhecido: " + args[0] + " (veja 'theme list')");
            return;
        }
        config.applyTheme(canon);
        host.refreshChrome();
        host.ok("tema aplicado: " + canon);
    }

    private void alias(String[] args, String rest) {
        if (args.length == 0 || args[0].equals("list")) {
            Map<String, String> aliases = config.aliases();
            if (aliases.isEmpty()) {
                host.print("nenhum alias. crie com: alias ll=ls");
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : aliases.entrySet()) {
                sb.append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
            }
            host.print(sb.toString().trim());
            return;
        }
        if (args[0].equals("rm")) {
            if (args.length < 2 || !config.removeAlias(args[1])) {
                host.err("alias não encontrado.");
            } else {
                host.ok("alias removido: " + args[1]);
            }
            return;
        }
        int eq = rest.indexOf('=');
        if (eq < 0) {
            host.err("uso: alias nome=comando");
            return;
        }
        String name = rest.substring(0, eq).trim().toLowerCase(Locale.ROOT);
        String command = rest.substring(eq + 1).trim();
        if (!name.matches("^[a-z0-9._-]{1,32}$") || command.isEmpty()) {
            host.err("uso: alias nome=comando (ex.: alias ll=ls)");
            return;
        }
        if (cmds.containsKey(name)) {
            host.err("'" + name + "' já é um comando; escolha outro nome de alias.");
            return;
        }
        config.setAlias(name, command);
        host.ok("alias criado: " + name + " = " + command);
    }

    // ------------------------------------------------------------ notas/histórico

    private void noteAdd(String[] args, String rest) {
        if (rest.trim().isEmpty()) {
            host.err("uso: note <texto>");
            return;
        }
        List<String> notes = config.notes();
        notes.add(rest.trim());
        config.saveNotes(notes);
        host.ok("nota salva (" + notes.size() + ").");
    }

    private void notes(String[] args, String rest) {
        List<String> notes = config.notes();
        if (args.length > 0 && args[0].equals("clear")) {
            config.saveNotes(new ArrayList<>());
            host.ok("notas apagadas.");
            return;
        }
        if (args.length > 1 && args[0].equals("rm")) {
            try {
                int idx = Integer.parseInt(args[1]) - 1;
                if (idx < 0 || idx >= notes.size()) throw new NumberFormatException();
                String removed = notes.remove(idx);
                config.saveNotes(notes);
                host.ok("nota removida: " + removed);
            } catch (NumberFormatException e) {
                host.err("uso: notes rm <número da nota>");
            }
            return;
        }
        if (notes.isEmpty()) {
            host.print("nenhuma nota. adicione com: note <texto>");
            return;
        }
        StringBuilder sb = new StringBuilder("--- notas: " + notes.size() + " ---\n");
        for (int i = 0; i < notes.size(); i++) {
            sb.append(i + 1).append(". ").append(notes.get(i)).append('\n');
        }
        host.print(sb.toString().trim());
    }

    private void history(String[] args, String rest) {
        if (args.length > 0 && args[0].equals("clear")) {
            host.history.clear();
            host.ok("histórico da sessão limpo.");
            return;
        }
        if (host.history.isEmpty()) {
            host.print("histórico vazio nesta sessão.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < host.history.size(); i++) {
            sb.append(i + 1).append("  ").append(host.history.get(i)).append('\n');
        }
        host.print(sb.toString().trim());
    }

    // ------------------------------------------------------------------- timer

    private void timer(String[] args, String rest) {
        if (args.length == 0) {
            host.err("uso: timer <90|90s|5m|1h|cancel|status>");
            return;
        }
        if (args[0].equals("cancel")) {
            cancelTimer();
            host.ok("timer cancelado.");
            return;
        }
        if (args[0].equals("status")) {
            long left = (timerEndsAt - System.currentTimeMillis()) / 1000;
            host.print(timerRunnable != null && left > 0
                    ? "timer: faltam " + left + "s" : "nenhum timer ativo.");
            return;
        }
        long seconds;
        try {
            String v = args[0].toLowerCase(Locale.ROOT);
            if (v.endsWith("h")) seconds = Long.parseLong(v.substring(0, v.length() - 1)) * 3600;
            else if (v.endsWith("m")) seconds = Long.parseLong(v.substring(0, v.length() - 1)) * 60;
            else if (v.endsWith("s")) seconds = Long.parseLong(v.substring(0, v.length() - 1));
            else seconds = Long.parseLong(v);
        } catch (NumberFormatException e) {
            host.err("uso: timer <90|90s|5m|1h>");
            return;
        }
        if (seconds <= 0 || seconds > 24 * 3600) {
            host.err("timer deve ficar entre 1s e 24h.");
            return;
        }
        cancelTimer();
        final long totalSeconds = seconds;
        Runnable start = () -> {
            timerEndsAt = System.currentTimeMillis() + totalSeconds * 1000;
            timerRunnable = () -> {
                timerRunnable = null;
                beep();
                vibrateMs(400);
                Notify.postTimerDone(host, totalSeconds);
                host.ok("⏰ timer terminou!");
                host.toast("Timer terminou");
            };
            mainHandler.postDelayed(timerRunnable, totalSeconds * 1000);
            host.ok("timer de " + totalSeconds
                    + "s iniciado (timer cancel para cancelar).");
        };
        // Pede a permissão de notificação ao criar (se faltar); o timer
        // roda mesmo se negarem, só sem a notificação final.
        if (Notify.needsPermission(host)) {
            host.requestPermsOptional(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, start);
        } else {
            start.run();
        }
    }

    void cancelTimer() {
        if (timerRunnable != null) {
            mainHandler.removeCallbacks(timerRunnable);
            timerRunnable = null;
        }
    }

    // --------------------------------------------------------- aparelho/controles

    private void beep() {
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 200);
            mainHandler.postDelayed(tg::release, 400);
        } catch (Exception e) {
            host.err("não consegui emitir o bip.");
        }
    }

    private void vibrateMs(long ms) {
        try {
            Vibrator vibrator;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager) host
                        .getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vibrator = (Vibrator) host.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createOneShot(ms,
                        VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Exception ignored) {
        }
    }

    private void vibrate(String[] args, String rest) {
        long ms = 200;
        if (args.length > 0) {
            try {
                ms = Long.parseLong(args[0]);
            } catch (NumberFormatException e) {
                host.err("uso: vibrate [ms entre 10 e 2000]");
                return;
            }
        }
        if (ms < 10 || ms > 2000) {
            host.err("vibrate: entre 10 e 2000 ms.");
            return;
        }
        vibrateMs(ms);
        host.ok("vibrando " + ms + " ms.");
    }

    private void flash(String[] args, String rest) {
        CameraManager cm = (CameraManager) host.getSystemService(Context.CAMERA_SERVICE);
        if (cm == null) {
            host.err("câmera indisponível.");
            return;
        }
        try {
            if (torchCameraId == null) {
                for (String id : cm.getCameraIdList()) {
                    Boolean hasFlash = cm.getCameraCharacteristics(id)
                            .get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    if (Boolean.TRUE.equals(hasFlash)) {
                        torchCameraId = id;
                        break;
                    }
                }
            }
            if (torchCameraId == null) {
                host.err("este aparelho não tem flash/lanterna.");
                return;
            }
            String action = args.length > 0 ? args[0] : "toggle";
            boolean target;
            switch (action) {
                case "on": target = true; break;
                case "off": target = false; break;
                case "toggle": target = !torchOn; break;
                case "status":
                    host.print("lanterna: " + (torchOn ? "ligada" : "desligada"));
                    return;
                default:
                    host.err("uso: flash on|off|toggle|status");
                    return;
            }
            cm.setTorchMode(torchCameraId, target);
            torchOn = target;
            host.ok("lanterna " + (target ? "ligada" : "desligada") + ".");
        } catch (CameraAccessException e) {
            host.err("erro ao acessar a lanterna: " + e.getMessage());
        }
    }

    private void volume(String[] args, String rest) {
        AudioManager am = (AudioManager) host.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            host.err("áudio indisponível.");
            return;
        }
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int current = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (args.length == 0) {
            host.print("volume de mídia: " + Math.round(current * 100f / max) + "%");
            return;
        }
        int target;
        switch (args[0]) {
            case "up": target = Math.min(max, current + Math.max(1, max / 10)); break;
            case "down": target = Math.max(0, current - Math.max(1, max / 10)); break;
            case "mute": target = 0; break;
            default:
                try {
                    int pct = Integer.parseInt(args[0]);
                    if (pct < 0 || pct > 100) throw new NumberFormatException();
                    target = Math.round(pct * max / 100f);
                } catch (NumberFormatException e) {
                    host.err("uso: volume [0-100|up|down|mute]");
                    return;
                }
        }
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI);
        host.ok("volume de mídia: " + Math.round(target * 100f / max) + "%");
    }

    private void brightness(String[] args, String rest) {
        if (args.length == 0) {
            try {
                int mode = Settings.System.getInt(host.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE);
                int value = Settings.System.getInt(host.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS);
                host.print("brilho: " + Math.round(value * 100f / 255) + "% ("
                        + (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                        ? "automático" : "manual") + ")");
            } catch (Settings.SettingNotFoundException e) {
                host.err("não consegui ler o brilho.");
            }
            return;
        }
        if (!Settings.System.canWrite(host)) {
            host.warn("para mudar o brilho, o Android exige um acesso especial.");
            host.print("abrindo a tela do sistema para você autorizar (só este app)...");
            Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + host.getPackageName()));
            host.startActivity(i);
            return;
        }
        try {
            if (args[0].equals("auto")) {
                Settings.System.putInt(host.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
                host.ok("brilho automático ligado.");
                return;
            }
            int pct = Integer.parseInt(args[0]);
            if (pct < 0 || pct > 100) throw new NumberFormatException();
            Settings.System.putInt(host.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(host.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, Math.round(pct * 255f / 100));
            host.ok("brilho: " + pct + "%");
        } catch (NumberFormatException e) {
            host.err("uso: brightness [0-100|auto]");
        }
    }

    private void bluetooth(String[] args, String rest) {
        BluetoothManager bm = (BluetoothManager) host
                .getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null) {
            host.err("Bluetooth indisponível neste aparelho.");
            return;
        }
        String action = args.length > 0 ? args[0] : "status";
        if (action.equals("on") || action.equals("off")) {
            host.print("o Android não permite ligar/desligar o Bluetooth por app;");
            host.print("abrindo as configurações para você fazer isso...");
            host.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            return;
        }
        host.print("Bluetooth: " + (adapter.isEnabled() ? "ligado" : "desligado"));
        if (action.equals("info")) {
            Runnable showInfo = () -> {
                try {
                    host.print("nome: " + adapter.getName());
                    host.print("aparelhos pareados: "
                            + adapter.getBondedDevices().size());
                } catch (SecurityException e) {
                    host.err("sem permissão para detalhes do Bluetooth.");
                }
            };
            if (Build.VERSION.SDK_INT >= 31) {
                host.requestPerms(new String[]{Manifest.permission.BLUETOOTH_CONNECT},
                        showInfo);
            } else {
                showInfo.run();
            }
        }
    }

    private void wifi(String[] args, String rest) {
        if (args.length == 0) {
            host.print(Sys.wifiText(host));
            return;
        }
        switch (args[0]) {
            case "on":
            case "off":
                host.print("o Android não permite ligar/desligar o Wi-Fi por app;");
                host.print("abrindo o painel do sistema...");
                if (Build.VERSION.SDK_INT >= 29) {
                    host.startActivity(new Intent(Settings.Panel.ACTION_WIFI));
                } else {
                    host.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                }
                break;
            case "settings":
                host.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                break;
            default:
                host.err("uso: wifi [on|off|settings]");
        }
    }

    private void music(String[] args, String rest) {
        if (args.length == 0 || args[0].equals("open")) {
            host.openTarget("intent:music", "música");
            return;
        }
        AudioManager am = (AudioManager) host.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int key;
        switch (args[0]) {
            case "play":
            case "pause": key = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; break;
            case "next": key = KeyEvent.KEYCODE_MEDIA_NEXT; break;
            case "prev": key = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
            case "stop": key = KeyEvent.KEYCODE_MEDIA_STOP; break;
            default:
                host.err("uso: music [open|play|pause|next|prev|stop]");
                return;
        }
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
        host.ok("comando de mídia enviado: " + args[0]);
    }

    private void call(String[] args, String rest) {
        if (args.length == 0) {
            host.openTarget("tel:", "telefone");
            return;
        }
        String number = rest.replaceAll("[^0-9+*#]", "");
        if (number.isEmpty()) {
            host.err("número inválido.");
            return;
        }
        host.openTarget("tel:" + Uri.encode(number), "telefone");
    }

    // ------------------------------------------------------------------- sms

    /**
     * sms <número> <mensagem>: envio direto, com prévia e confirmação
     * explícita digitada ('confirmo'). A permissão SEND_SMS só é pedida
     * depois da confirmação. sms / sms open [número] abre o app de SMS.
     * Alias não pula a confirmação: ela é exigida aqui, sempre.
     */
    private void sms(String[] args, String rest) {
        if (args.length == 0) {
            host.openTarget("sms:", "sms");
            return;
        }
        if (args[0].equalsIgnoreCase("open")) {
            String number = args.length > 1 ? normalizeNumber(args[1]) : "";
            Intent i = new Intent(Intent.ACTION_SENDTO,
                    Uri.parse("smsto:" + Uri.encode(number)));
            if (args.length > 2) {
                i.putExtra("sms_body", String.join(" ",
                        java.util.Arrays.copyOfRange(args, 2, args.length)));
            }
            host.startActivity(i);
            return;
        }
        int first = args[0].equalsIgnoreCase("send") ? 1 : 0;
        // Número formatado vem em vários pedaços: (11) 99999-8888,
        // +55 11 99999 8888... consome os pedaços só de telefone até
        // completar um número plausível; o resto é a mensagem.
        int consumed = first;
        int digits = 0;
        while (consumed < args.length && digits < 10
                && args[consumed].matches("\\+?[\\d().-]+")) {
            digits += args[consumed].replaceAll("\\D", "").length();
            consumed++;
        }
        if (consumed == first) {
            host.err("uso: sms <número> <mensagem>  "
                    + "(ex.: sms 11999998888 oi, tudo bem?)");
            return;
        }
        String number = normalizeNumber(String.join("",
                java.util.Arrays.copyOfRange(args, first, consumed)));
        if (consumed >= args.length) {
            // Só o número: abre o app de SMS já endereçado (como antes).
            host.startActivity(new Intent(Intent.ACTION_SENDTO,
                    Uri.parse("smsto:" + Uri.encode(number))));
            return;
        }
        String message = String.join(" ",
                java.util.Arrays.copyOfRange(args, consumed, args.length));
        if (!number.matches("\\+?\\d{4,15}")) {
            host.err("número inválido: use dígitos com DDD, ex.: "
                    + "sms 11999998888 oi (ou +5511999998888).");
            return;
        }
        if (message.trim().isEmpty()) {
            host.err("uso: sms <número> <mensagem>");
            return;
        }
        if (message.length() > 1000) {
            host.err("mensagem longa demais (" + message.length()
                    + " caracteres; máximo 1000).");
            return;
        }
        host.print("prévia do SMS (envio direto do terminal, "
                + "sem abrir o app de mensagens):");
        host.print("  para: " + number);
        host.print("  texto: " + message);
        host.warn("o envio usa sua operadora e pode custar conforme seu plano.");
        final String dest = number;
        final String body = message;
        askConfirm(() -> {
            host.print("confirmado — enviando por trás, direto do terminal...");
            host.requestPerms(new String[]{Manifest.permission.SEND_SMS},
                    () -> sendSms(dest, body));
        });
    }

    /** "(11) 99999-8888" / "+55 11 99999 8888" -> "+5511999998888"/"11999998888". */
    private static String normalizeNumber(String raw) {
        String n = raw.replaceAll("[\\s\\-().]", "");
        // Mantém só um '+' inicial, se houver.
        boolean plus = n.startsWith("+");
        n = n.replace("+", "");
        return plus ? "+" + n : n;
    }

    /** Envia de fato (permissão já concedida) e reporta o resultado. */
    private void sendSms(String number, String message) {
        SmsManager manager = Build.VERSION.SDK_INT >= 31
                ? host.getSystemService(SmsManager.class)
                : SmsManager.getDefault();
        if (manager == null) {
            host.err("este aparelho não tem serviço de SMS disponível.");
            return;
        }
        ArrayList<String> parts;
        try {
            parts = manager.divideMessage(message);
        } catch (Exception e) {
            host.err("não consegui preparar o SMS: " + MainActivity.friendly(e));
            return;
        }
        if (parts == null || parts.isEmpty()) parts = new ArrayList<>(
                java.util.Collections.singletonList(message));

        final int total = parts.size();
        final int[] remaining = {total};
        final int[] sentOk = {0};
        final StringBuilder failures = new StringBuilder();
        final String action = host.getPackageName() + ".SMS_SENT."
                + System.currentTimeMillis();
        final BroadcastReceiver[] receiverRef = new BroadcastReceiver[1];
        final Runnable[] timeoutRef = new Runnable[1];

        Runnable finish = () -> {
            if (receiverRef[0] != null) {
                try {
                    host.unregisterReceiver(receiverRef[0]);
                } catch (Exception ignored) {
                }
                receiverRef[0] = null;
            }
            if (timeoutRef[0] != null) {
                mainHandler.removeCallbacks(timeoutRef[0]);
                timeoutRef[0] = null;
            }
            if (sentOk[0] == total) {
                host.ok("SMS enviado para " + number
                        + (total > 1 ? " (" + total + " partes)" : "") + ".");
            } else if (sentOk[0] > 0) {
                host.warn("SMS parcialmente enviado (" + sentOk[0] + "/"
                        + total + " partes)." + failures);
            } else {
                host.err("o SMS não foi enviado." + failures);
            }
        };

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int code = getResultCode();
                if (code == Activity.RESULT_OK) {
                    sentOk[0]++;
                } else {
                    failures.append("\n  falha: ").append(smsErrorText(code));
                }
                if (--remaining[0] <= 0) finish.run();
            }
        };
        receiverRef[0] = receiver;
        IntentFilter filter = new IntentFilter(action);
        if (Build.VERSION.SDK_INT >= 33) {
            host.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            host.registerReceiver(receiver, filter);
        }
        timeoutRef[0] = () -> {
            if (receiverRef[0] != null) {
                host.warn("sem confirmação da operadora para "
                        + remaining[0] + " parte(s) do SMS — pode ter "
                        + "sido enviado mesmo assim. confira no app de SMS.");
                receiverRef[0] = null;
                try {
                    host.unregisterReceiver(receiver);
                } catch (Exception ignored) {
                }
            }
        };
        mainHandler.postDelayed(timeoutRef[0], 90_000);

        ArrayList<PendingIntent> sentIntents = new ArrayList<>();
        int base = (int) (System.currentTimeMillis() & 0xFFFF);
        for (int i = 0; i < total; i++) {
            Intent sent = new Intent(action).setPackage(host.getPackageName());
            sentIntents.add(PendingIntent.getBroadcast(host, base + i, sent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE));
        }
        host.print("enviando SMS para " + number
                + (total > 1 ? " (" + total + " partes)" : "") + "...");
        try {
            if (total == 1) {
                manager.sendTextMessage(number, null, parts.get(0),
                        sentIntents.get(0), null);
            } else {
                manager.sendMultipartTextMessage(number, null, parts,
                        sentIntents, null);
            }
        } catch (SecurityException e) {
            finish.run();
            host.err("permissão de SMS negada pelo sistema.");
        } catch (Exception e) {
            finish.run();
            host.err("erro ao enviar SMS: " + MainActivity.friendly(e));
        }
    }

    private static String smsErrorText(int code) {
        switch (code) {
            case SmsManager.RESULT_ERROR_GENERIC_FAILURE:
                return "falha genérica (sem sinal, sem crédito ou número inválido)";
            case SmsManager.RESULT_ERROR_NO_SERVICE:
                return "sem serviço de rede";
            case SmsManager.RESULT_ERROR_NULL_PDU:
                return "mensagem inválida (PDU nulo)";
            case SmsManager.RESULT_ERROR_RADIO_OFF:
                return "rádio desligado (modo avião?)";
            case SmsManager.RESULT_ERROR_LIMIT_EXCEEDED:
                return "limite de SMS do sistema atingido, tente mais tarde";
            default:
                return "código " + code;
        }
    }

    // ----------------------------------------------------------- notificações

    private void notifications(String[] args, String rest) {
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "":
                notificationsStatus();
                break;
            case "test":
            case "teste":
                notificationsTest("");
                break;
            case "list":
            case "lista":
                notificationsList();
                break;
            case "access":
            case "acesso":
            case "config":
                notificationsAccess();
                break;
            case "settings":
            case "configuracoes":
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, host.getPackageName());
                host.startActivity(i);
                break;
            default:
                host.err("uso: notifications [list|access|test|settings]");
        }
    }

    private void notificationsStatus() {
        Notify.ensureChannel(host);
        if (Notify.canPost(host)) {
            host.ok("notificações do launcher: permitidas "
                    + "(timer e testes avisam por notificação).");
        } else if (Notify.needsPermission(host)) {
            host.warn("notificações do launcher: sem permissão ainda.");
            host.print("pedindo a permissão agora...");
            notificationsTest("");
            return;
        } else {
            host.warn("notificações do launcher: bloqueadas nas "
                    + "configurações do app.");
            host.print("ative com 'notifications settings' ou em "
                    + "Configurações > Apps > Launcher Minimalista > "
                    + "Notificações.");
        }
        if (LauncherNotificationListener.isAccessEnabled(host)) {
            int count = LauncherNotificationListener.snapshot().size();
            host.ok("leitura de notificações: ativa ("
                    + count + " ativa(s) agora).");
            host.print("  eco no terminal: "
                    + (config.getBool("notifications.echo") ? "ligado" : "desligado")
                    + " (config set notifications.echo "
                    + (config.getBool("notifications.echo") ? "false" : "true")
                    + " alterna)");
            host.print("  notifications list   lista com índice");
            host.print("  reply <n> <texto>    responde (com confirmação)");
        } else {
            host.print("leitura de notificações: desligada (opcional).");
            host.print("  notifications access explica e abre a tela do "
                    + "sistema para ativar");
            host.print("  notifications test   posta uma notificação de teste");
        }
    }

    /** Pede a permissão se faltar e posta a notificação (teste ou texto). */
    private void notificationsTest(String customText) {
        final String text = customText == null ? "" : customText.trim();
        Notify.ensureChannel(host);
        if (Notify.needsPermission(host)) {
            host.requestPerms(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    () -> {
                        if (text.isEmpty() ? Notify.postTest(host) : Notify.postCustom(host, text)) {
                            host.ok("permissão concedida e notificação postada. "
                                    + "confira na barra de notificações.");
                        } else {
                            host.warn("permissão concedida, mas as "
                                    + "notificações seguem bloqueadas nas "
                                    + "configurações. veja 'notifications "
                                    + "settings'.");
                        }
                    });
            return;
        }
        if (text.isEmpty() ? Notify.postTest(host) : Notify.postCustom(host, text)) {
            host.ok("notificação postada.");
        } else {
            host.warn("não consegui postar: as notificações do app estão "
                    + "bloqueadas. ative em 'notifications settings'.");
        }
    }

    private void notificationsAccess() {
        host.warn("acesso de leitura de notificações (opcional):");
        host.print("  - permite 'notifications list' e 'reply' aqui no terminal");
        host.print("  - cada notificação recebida ecoa aqui como saída do");
        host.print("    terminal (desligável: config set notifications.echo false)");
        host.print("  - o Android passa a entregar TODAS as suas notificações "
                + "a este app");
        host.print("  - elas ficam só na memória, nunca são salvas nem "
                + "enviadas para rede");
        host.print("  - você pode revogar quando quiser na mesma tela do sistema");
        host.print("abrindo a tela do sistema: ative 'Launcher Minimalista' "
                + "na lista...");
        host.startActivity(new Intent(
                Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    private void notificationsList() {
        if (!LauncherNotificationListener.isAccessEnabled(host)) {
            host.warn("a leitura de notificações está desligada.");
            host.print("ative com 'notifications access' (opcional e "
                    + "revogável) para usar list/reply.");
            return;
        }
        if (!LauncherNotificationListener.isConnected()) {
            host.warn("acesso ativado, mas o serviço ainda não conectou. "
                    + "aguarde alguns segundos e tente de novo; se "
                    + "persistir, desative e reative em 'notifications access'.");
            return;
        }
        List<LauncherNotificationListener.Entry> entries =
                LauncherNotificationListener.snapshot();
        if (entries.isEmpty()) {
            host.print("nenhuma notificação ativa agora.");
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        for (int i = 0; i < entries.size(); i++) {
            LauncherNotificationListener.Entry e = entries.get(i);
            StringBuilder line = new StringBuilder();
            line.append(i + 1).append(". ").append(e.appLabel);
            line.append(" · ").append(fmt.format(new Date(e.postTime)));
            if (!e.title.isEmpty()) line.append("\n   ").append(e.title);
            if (!e.text.isEmpty()) {
                String text = e.text.replaceAll("\\s+", " ");
                if (text.length() > 140) text = text.substring(0, 140) + "…";
                line.append("\n   ").append(text);
            }
            if (e.canReply()) line.append("\n   [responder: reply ")
                    .append(i + 1).append(" <texto>]");
            host.print(line.toString());
        }
    }

    /** reply <n> <texto>: responde com prévia e confirmação digitada. */
    private void reply(String[] args, String rest) {
        if (args.length < 2) {
            host.err("uso: reply <n> <texto>  (n = índice de "
                    + "'notifications list')");
            return;
        }
        if (!LauncherNotificationListener.isAccessEnabled(host)) {
            host.warn("a leitura de notificações está desligada.");
            host.print("ative com 'notifications access' (opcional e "
                    + "revogável) para usar reply.");
            return;
        }
        int index;
        try {
            index = Integer.parseInt(args[0]);
        } catch (NumberFormatException e) {
            host.err("uso: reply <n> <texto>");
            return;
        }
        List<LauncherNotificationListener.Entry> entries =
                LauncherNotificationListener.snapshot();
        if (index < 1 || index > entries.size()) {
            host.err("índice inválido: rode 'notifications list' para ver "
                    + "os índices atuais.");
            return;
        }
        LauncherNotificationListener.Entry entry = entries.get(index - 1);
        if (!entry.canReply()) {
            host.err("a notificação " + index + " (" + entry.appLabel
                    + ") não oferece resposta rápida.");
            return;
        }
        String text = String.join(" ",
                java.util.Arrays.copyOfRange(args, 1, args.length));
        host.print("prévia da resposta:");
        host.print("  para: " + entry.appLabel
                + (entry.title.isEmpty() ? "" : " — " + entry.title));
        host.print("  texto: " + text);
        askConfirm(() -> {
            String error = LauncherNotificationListener.sendReply(entry, text);
            if (error == null) {
                host.ok("resposta enviada para " + entry.appLabel + ".");
            } else {
                host.err(error);
            }
        });
    }

    private void uninstall(String[] args, String rest) {
        if (rest.trim().isEmpty()) {
            host.err("uso: uninstall <app|pacote>");
            return;
        }
        String pkg;
        String label;
        if (rest.trim().matches("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")) {
            pkg = rest.trim();
            label = pkg;
        } else {
            Launchables.AppEntry app = findApp(rest.trim());
            if (app == null) {
                host.err("app não encontrado: " + rest.trim());
                return;
            }
            pkg = app.pkg;
            label = app.label;
        }
        host.print("abrindo a confirmação do sistema para desinstalar " + label + "...");
        Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
        host.startActivity(i);
    }

    private void rate(String[] args, String rest) {
        host.print("abrindo a página do app na Play Store (se já estiver publicado)...");
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=" + host.getPackageName())));
        } catch (Exception e) {
            host.openTarget("url:https://play.google.com/store/apps/details?id="
                    + host.getPackageName(), "Play Store");
        }
    }

    private void regex(String[] args, String rest) {
        if (args.length < 2) {
            host.err("uso: regex <padrão> <texto>");
            return;
        }
        try {
            Pattern pattern = Pattern.compile(args[0]);
            String text = String.join(" ",
                    java.util.Arrays.copyOfRange(args, 1, args.length));
            Matcher m = pattern.matcher(text);
            int count = 0;
            StringBuilder sb = new StringBuilder();
            while (m.find() && count < 20) {
                count++;
                sb.append(count).append(". \"").append(m.group()).append('"');
                for (int g = 1; g <= m.groupCount(); g++) {
                    sb.append("  grupo").append(g).append("=\"")
                            .append(m.group(g)).append('"');
                }
                sb.append('\n');
            }
            host.print(count == 0 ? "nenhuma correspondência."
                    : sb.toString().trim() + "\n" + count + " correspondência(s).");
        } catch (Exception e) {
            host.err("regex inválida: " + e.getMessage());
        }
    }

    private void neofetch(String[] args, String rest) {
        String art = "   ___  \n  / _ \\ \n | |_| |\n  \\___/ ";
        host.print(art, config.color("accent"));
        host.print(config.get("username") + "@" + config.get("hostname"));
        host.print("---------------");
        host.print(Sys.sysinfoText(host));
        host.print("tema: " + config.get("theme") + " · comandos: " + cmds.size());
    }

    // ------------------------------------------------------ contatos/localização

    private void contacts(String[] args, String rest) {
        host.requestPerms(new String[]{MainActivity.PERM_CONTACTS}, () ->
                host.async(() -> {
                    String filter = rest.trim();
                    String selection = null;
                    String[] selectionArgs = null;
                    if (!filter.isEmpty()) {
                        selection = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                                + " LIKE ?";
                        selectionArgs = new String[]{"%" + filter + "%"};
                    }
                    StringBuilder sb = new StringBuilder();
                    int count = 0;
                    try (Cursor cursor = host.getContentResolver().query(
                            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                            new String[]{
                                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                    ContactsContract.CommonDataKinds.Phone.NUMBER},
                            selection, selectionArgs,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                                    + " ASC")) {
                        if (cursor != null) {
                            while (cursor.moveToNext() && count < 50) {
                                sb.append(cursor.getString(0)).append("  ")
                                        .append(cursor.getString(1)).append('\n');
                                count++;
                            }
                        }
                    } catch (Exception e) {
                        host.err("erro ao ler contatos: " + MainActivity.friendly(e));
                        return;
                    }
                    host.print(count == 0 ? "nenhum contato encontrado."
                            : sb.toString().trim()
                            + (count >= 50 ? "\n(mostrando os 50 primeiros)" : ""));
                }));
    }

    /** Obtém localização pedindo permissão só agora; chama o consumidor na UI. */
    private void withLocation(Consumer<Location> consumer) {
        Runnable fetch = () -> {
            LocationManager lm = (LocationManager) host
                    .getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) {
                host.err("localização indisponível.");
                return;
            }
            Location best = null;
            try {
                for (String provider : lm.getProviders(true)) {
                    Location loc = lm.getLastKnownLocation(provider);
                    if (loc != null && (best == null
                            || loc.getTime() > best.getTime())) {
                        best = loc;
                    }
                }
            } catch (SecurityException e) {
                host.err("sem permissão de localização.");
                return;
            }
            long ageMs = best != null
                    ? System.currentTimeMillis() - best.getTime() : Long.MAX_VALUE;
            if (best != null && ageMs < 5 * 60 * 1000) {
                consumer.accept(best);
                return;
            }
            host.print("buscando localização atual (pode levar alguns segundos)...");
            final boolean[] done = {false};
            LocationListener listener = new LocationListener() {
                @Override public void onLocationChanged(Location location) {
                    if (done[0]) return;
                    done[0] = true;
                    lm.removeUpdates(this);
                    consumer.accept(location);
                }
                @Override public void onStatusChanged(String p, int s, Bundle e) { }
                @Override public void onProviderEnabled(String p) { }
                @Override public void onProviderDisabled(String p) { }
            };
            try {
                String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                        ? LocationManager.GPS_PROVIDER
                        : LocationManager.NETWORK_PROVIDER;
                lm.requestLocationUpdates(provider, 0, 0, listener,
                        Looper.getMainLooper());
                mainHandler.postDelayed(() -> {
                    if (!done[0]) {
                        done[0] = true;
                        lm.removeUpdates(listener);
                        host.err("não consegui obter a localização a tempo. "
                                + "verifique se a localização do aparelho está ligada.");
                    }
                }, 15000);
            } catch (SecurityException e) {
                host.err("sem permissão de localização.");
            }
        };
        if (host.hasPermission(MainActivity.PERM_LOCATION)
                || host.hasPermission(MainActivity.PERM_COARSE)) {
            fetch.run();
        } else {
            host.requestPerms(new String[]{MainActivity.PERM_LOCATION,
                    MainActivity.PERM_COARSE}, fetch);
        }
    }

    // --------------------------------------------------------------------- rede

    private boolean requireHost(String hostName, String usage) {
        if (hostName == null || !Net.validHost(hostName)) {
            host.err("host inválido. uso: " + usage);
            return false;
        }
        return true;
    }

    private void ping(String[] args, String rest) {
        if (args.length == 0 || !requireHost(args[0], "ping <host> [vezes]")) return;
        int count = 4;
        if (args.length > 1) {
            try {
                count = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                host.err("uso: ping <host> [vezes entre 1 e 20]");
                return;
            }
        }
        if (count < 1 || count > 20) {
            host.err("ping: entre 1 e 20 pacotes.");
            return;
        }
        String target = args[0];
        int finalCount = count;
        host.async(() -> {
            Process[] holder = new Process[1];
            try {
                Net.ping(target, finalCount, 0, sink(), holder);
                host.setProcess(holder[0]);
            } catch (Exception e) {
                host.err("ping falhou: " + MainActivity.friendly(e));
            }
        });
    }

    private void traceroute(String[] args, String rest) {
        if (args.length == 0 || !requireHost(args[0], "traceroute <host>")) return;
        String target = args[0];
        host.print("rota até " + target + " (aproximada: o Android limita o ICMP;");
        host.print("saltos sem resposta aparecem como * — ctrlc cancela)");
        host.async(() -> {
            for (int ttl = 1; ttl <= 20 && !host.isCancelled(); ttl++) {
                StringBuilder captured = new StringBuilder();
                Net.Sink capture = new Net.Sink() {
                    @Override public void line(String s) { captured.append(s).append('\n'); }
                    @Override public boolean cancelled() { return host.isCancelled(); }
                };
                Process[] holder = new Process[1];
                try {
                    Net.ping(target, 1, ttl, capture, holder);
                    host.setProcess(holder[0]);
                } catch (Exception e) {
                    host.err("traceroute falhou: " + MainActivity.friendly(e));
                    return;
                }
                String out = captured.toString();
                Matcher from = Pattern.compile("From ([0-9.]+)").matcher(out);
                Matcher reply = Pattern.compile("bytes from ([0-9.]+).*time=([0-9.]+)")
                        .matcher(out);
                if (reply.find()) {
                    host.ok(ttl + "  " + reply.group(1) + "  " + reply.group(2) + " ms");
                    host.print("destino alcançado.");
                    return;
                } else if (from.find()) {
                    host.print(ttl + "  " + from.group(1));
                } else {
                    host.print(ttl + "  *");
                }
            }
            if (!host.isCancelled()) host.print("fim (20 saltos sem alcançar o destino).");
        });
    }

    private void tcping(String[] args, String rest) {
        if (args.length == 0 || !requireHost(args[0], "tcping <host> [porta]")) return;
        int port = 443;
        if (args.length > 1) {
            try {
                port = Integer.parseInt(args[1]);
                if (port < 1 || port > 65535) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                host.err("porta deve ficar entre 1 e 65535.");
                return;
            }
        }
        String target = args[0];
        int finalPort = port;
        host.async(() -> {
            long total = 0;
            int okCount = 0;
            for (int i = 1; i <= 4 && !host.isCancelled(); i++) {
                long ms = Net.tcpConnectMs(target, finalPort, 3000);
                if (ms >= 0) {
                    okCount++;
                    total += ms;
                    host.print("conexão com " + target + ":" + finalPort
                            + " em " + ms + " ms");
                } else {
                    host.print("sem resposta de " + target + ":" + finalPort
                            + " (timeout/recusada)");
                }
            }
            if (okCount > 0) {
                host.print("média: " + (total / okCount) + " ms ("
                        + okCount + "/4 conectaram)");
            }
        });
    }

    private void nslookup(String[] args, String rest) {
        if (args.length == 0 || !requireHost(args[0], "nslookup <host>")) return;
        String target = args[0];
        host.async(() -> {
            try {
                InetAddress[] addresses = Net.resolve(target);
                StringBuilder sb = new StringBuilder();
                sb.append("nome: ").append(target).append('\n');
                for (InetAddress addr : addresses) {
                    sb.append("endereço: ").append(addr.getHostAddress()).append('\n');
                }
                host.print(sb.toString().trim());
            } catch (Exception e) {
                host.err("não consegui resolver " + target + ": "
                        + MainActivity.friendly(e));
            }
        });
    }

    private void myIp(String[] args, String rest) {
        host.async(() -> {
            try {
                Net.HttpResult r = Net.httpsGet("https://api.ipify.org", 1024, 8000);
                host.print("IP público: " + r.body.trim());
            } catch (Exception e) {
                host.err("não consegui obter o IP público: " + MainActivity.friendly(e));
            }
            String local = Sys.wifiIp(host);
            host.print("IP local (Wi-Fi): " + (local != null ? local : "indisponível"));
            host.print("rede: " + Sys.networkSummary(host));
        });
    }

    private void curl(String[] args, String rest) {
        if (args.length == 0) {
            host.err("uso: curl <url https>");
            return;
        }
        String url = args[0];
        if (url.startsWith("http://")) {
            host.err("HTTP sem criptografia é bloqueado; use https://");
            return;
        }
        if (!url.startsWith("https://")) url = "https://" + url;
        String finalUrl = url;
        host.async(() -> {
            try {
                Net.HttpResult r = Net.httpsGet(finalUrl, 64 * 1024, 10000);
                host.print("HTTP " + r.status + " · " + r.contentType + " · "
                        + r.millis + " ms" + (r.truncated ? " · (truncado em 64 KB)" : ""));
                String body = r.body;
                if (body.length() > 8000) {
                    body = body.substring(0, 8000) + "\n... (saída truncada)";
                }
                host.print(body);
            } catch (Exception e) {
                host.err("curl falhou: " + MainActivity.friendly(e));
            }
        });
    }

    private void htmlExtract(String[] args, String rest) {
        if (args.length == 0) {
            host.err("uso: htmlextract <url https>");
            return;
        }
        String url = args[0];
        if (url.startsWith("http://")) {
            host.err("HTTP sem criptografia é bloqueado; use https://");
            return;
        }
        if (!url.startsWith("https://")) url = "https://" + url;
        String finalUrl = url;
        host.async(() -> {
            try {
                Net.HttpResult r = Net.httpsGet(finalUrl, 512 * 1024, 10000);
                String text = r.body
                        .replaceAll("(?is)<script.*?</script>", " ")
                        .replaceAll("(?is)<style.*?</style>", " ")
                        .replaceAll("(?i)<br\\s*/?>", "\n")
                        .replaceAll("(?i)</p>", "\n\n")
                        .replaceAll("<[^>]+>", " ");
                text = decodeEntities(text)
                        .replaceAll("[ \\t]+", " ")
                        .replaceAll("\\n\\s*\\n+", "\n\n")
                        .trim();
                if (text.length() > 8000) {
                    text = text.substring(0, 8000) + "\n... (truncado)";
                }
                host.print(text.isEmpty() ? "(nenhum texto extraído)" : text);
            } catch (Exception e) {
                host.err("htmlextract falhou: " + MainActivity.friendly(e));
            }
        });
    }

    private static String decodeEntities(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
                .replace("&nbsp;", " ");
    }

    private void rss(String[] args, String rest) {
        if (args.length == 0) {
            host.err("uso: rss <url https do feed>");
            return;
        }
        String url = args[0];
        if (url.startsWith("http://")) {
            host.err("HTTP sem criptografia é bloqueado; use https://");
            return;
        }
        if (!url.startsWith("https://")) url = "https://" + url;
        String finalUrl = url;
        host.async(() -> {
            try {
                Net.HttpResult r = Net.httpsGet(finalUrl, 512 * 1024, 10000);
                String xml = r.body;
                Matcher items = Pattern.compile("(?is)<(item|entry)>(.*?)</\\1>")
                        .matcher(xml);
                int count = 0;
                StringBuilder sb = new StringBuilder();
                while (items.find() && count < 10) {
                    String block = items.group(2);
                    String title = xmlTag(block, "title");
                    String link = xmlTag(block, "link");
                    if (link.isEmpty()) {
                        Matcher href = Pattern.compile("href=\"([^\"]+)\"").matcher(block);
                        if (href.find()) link = href.group(1);
                    }
                    count++;
                    sb.append(count).append(". ").append(title).append('\n');
                    if (!link.isEmpty()) sb.append("   ").append(link).append('\n');
                }
                host.print(count == 0
                        ? "nenhum item encontrado (é mesmo um feed RSS/Atom?)"
                        : sb.toString().trim());
            } catch (Exception e) {
                host.err("rss falhou: " + MainActivity.friendly(e));
            }
        });
    }

    private static String xmlTag(String block, String tag) {
        Matcher m = Pattern.compile("(?is)<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">")
                .matcher(block);
        if (!m.find()) return "";
        String value = m.group(1).trim();
        value = value.replaceAll("(?s)^<!\\[CDATA\\[(.*)\\]\\]>$", "$1").trim();
        value = value.replaceAll("<[^>]+>", "");
        return decodeEntities(value);
    }

    private void speedtest(String[] args, String rest) {
        host.print("medindo (aproximado; baixa cerca de 5 MB — cuidado no 4G/5G)...");
        host.async(() -> {
            try {
                long latencyTotal = 0;
                int latencyCount = 0;
                for (int i = 0; i < 3 && !host.isCancelled(); i++) {
                    Net.HttpResult r = Net.httpsGet(
                            "https://speed.cloudflare.com/__down?bytes=0", 1024, 8000);
                    latencyTotal += r.millis;
                    latencyCount++;
                }
                if (latencyCount > 0) {
                    host.print("latência HTTPS média: "
                            + (latencyTotal / latencyCount) + " ms");
                }
                long[] elapsed = new long[1];
                long bytes = Net.httpsDownload(
                        "https://speed.cloudflare.com/__down?bytes=5000000",
                        6_000_000, 20000, elapsed);
                if (elapsed[0] > 0) {
                    double mbps = bytes * 8.0 / (elapsed[0] / 1000.0) / 1_000_000.0;
                    host.ok(String.format(Locale.US,
                            "download aproximado: %.1f Mbps (%s em %.1f s)",
                            mbps, Sys.human(bytes), elapsed[0] / 1000.0));
                }
            } catch (Exception e) {
                host.err("speedtest falhou: " + MainActivity.friendly(e));
            }
        });
    }

    private void whois(String[] args, String rest) {
        if (args.length == 0 || !requireHost(args[0], "whois <domínio>")) return;
        String domain = args[0];
        host.warn("whois usa a porta 43 em texto puro (sem criptografia):");
        host.print("só o nome do domínio é enviado.");
        host.async(() -> {
            try {
                String result = Net.whois(domain, sink());
                String trimmed = result.trim();
                if (trimmed.length() > 8000) {
                    trimmed = trimmed.substring(0, 8000) + "\n... (truncado)";
                }
                host.print(trimmed.isEmpty() ? "(sem resposta)" : trimmed);
            } catch (Exception e) {
                host.err("whois falhou: " + MainActivity.friendly(e));
            }
        });
    }

    private void arp(String[] args, String rest) {
        host.async(() -> {
            StringBuilder sb = new StringBuilder();
            int rows = 0;
            try (BufferedReader reader = new BufferedReader(
                    new FileReader("/proc/net/arp"))) {
                String line;
                boolean first = true;
                while ((line = reader.readLine()) != null) {
                    if (first) { first = false; continue; }
                    if (!line.trim().isEmpty()) {
                        sb.append(line.trim()).append('\n');
                        rows++;
                    }
                }
            } catch (Exception e) {
                host.print("tabela ARP inacessível: " + MainActivity.friendly(e));
            }
            if (rows == 0) {
                host.print("nenhuma entrada visível: desde o Android 10 o sistema");
                host.print("esconde a tabela ARP dos apps. use 'lanscan' na sua rede.");
            } else {
                host.print(sb.toString().trim());
            }
        });
    }

    private void portScan(String[] args, String rest) {
        boolean confirmed = rest.contains("--confirmo-autorizacao");
        List<String> positional = new ArrayList<>();
        for (String a : args) {
            if (!a.startsWith("--")) positional.add(a);
        }
        if (positional.isEmpty() || !requireHost(positional.get(0),
                "portscan <host> [portas] --confirmo-autorizacao")) return;
        if (!confirmed) {
            host.warn("portscan só deve ser usado na sua rede ou em sistemas");
            host.print("que você tem autorização para testar.");
            host.print("para confirmar, rode:");
            host.print("  portscan " + positional.get(0)
                    + (positional.size() > 1 ? " " + positional.get(1) : "")
                    + " --confirmo-autorizacao");
            return;
        }
        List<Integer> ports = new ArrayList<>();
        if (positional.size() > 1) {
            for (String p : positional.get(1).split(",")) {
                try {
                    int port = Integer.parseInt(p.trim());
                    if (port < 1 || port > 65535) throw new NumberFormatException();
                    ports.add(port);
                } catch (NumberFormatException e) {
                    host.err("porta inválida: " + p);
                    return;
                }
            }
        } else {
            Collections.addAll(ports, 21, 22, 23, 25, 53, 80, 110, 143, 443,
                    445, 993, 995, 3306, 3389, 5432, 5900, 8080, 8443);
        }
        if (ports.size() > 32) {
            host.err("limite de 32 portas por vez.");
            return;
        }
        String target = positional.get(0);
        host.print("testando " + ports.size() + " portas em " + target
                + " (ctrlc cancela)...");
        host.async(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(8);
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int port : ports) {
                futures.add(pool.submit(() -> Net.tcpOpen(target, port, 600)));
            }
            pool.shutdown();
            int open = 0;
            for (int i = 0; i < ports.size(); i++) {
                if (host.isCancelled()) {
                    pool.shutdownNow();
                    host.warn("portscan cancelado.");
                    return;
                }
                try {
                    boolean isOpen = futures.get(i).get(5, TimeUnit.SECONDS);
                    if (isOpen) {
                        open++;
                        host.ok(ports.get(i) + "/tcp aberta");
                    }
                } catch (Exception ignored) {
                }
            }
            host.print("fim: " + open + " porta(s) aberta(s) de " + ports.size()
                    + " testadas.");
        });
    }

    private void lanScan(String[] args, String rest) {
        String localIp = Sys.wifiIp(host);
        if (localIp == null) {
            host.err("sem IP de Wi-Fi: conecte-se a uma rede Wi-Fi para usar lanscan.");
            return;
        }
        int start = 1;
        int end = 128;
        if (args.length >= 2) {
            try {
                start = Integer.parseInt(args[0]);
                end = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                host.err("uso: lanscan [início fim] (ex.: lanscan 1 64)");
                return;
            }
        }
        if (start < 1 || end > 254 || end < start || end - start + 1 > 128) {
            host.err("intervalo inválido: máximo de 128 endereços por vez (1-254).");
            return;
        }
        String prefix = localIp.substring(0, localIp.lastIndexOf('.') + 1);
        int from = start;
        int to = end;
        host.print("procurando aparelhos em " + prefix + from + "-" + to
                + " (só na sua rede; ctrlc cancela)...");
        host.async(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(24);
            Map<String, Future<Boolean>> futures = new LinkedHashMap<>();
            for (int i = from; i <= to; i++) {
                String ip = prefix + i;
                futures.put(ip, pool.submit(() -> {
                    try {
                        return InetAddress.getByName(ip).isReachable(250);
                    } catch (Exception e) {
                        return false;
                    }
                }));
            }
            pool.shutdown();
            int found = 0;
            for (Map.Entry<String, Future<Boolean>> e : futures.entrySet()) {
                if (host.isCancelled()) {
                    pool.shutdownNow();
                    host.warn("lanscan cancelado.");
                    return;
                }
                try {
                    if (Boolean.TRUE.equals(e.getValue().get(3, TimeUnit.SECONDS))) {
                        found++;
                        host.ok(e.getKey() + (e.getKey().equals(localIp)
                                ? "  (este aparelho)" : ""));
                    }
                } catch (Exception ignored) {
                }
            }
            host.print("fim: " + found + " aparelho(s) responderam. "
                    + "(alguns aparelhos ignoram esse tipo de sonda)");
        });
    }

    // -------------------------------------------------------------------- clima

    private void weather(String[] args, String rest) {
        String city = rest.trim();
        if (!city.isEmpty()) {
            host.async(() -> weatherForCity(city));
        } else {
            withLocation(loc -> host.async(() -> fetchWeather(
                    loc.getLatitude(), loc.getLongitude(), "sua localização")));
        }
    }

    private void weatherForCity(String city) {
        try {
            String q = URLEncoder.encode(city, StandardCharsets.UTF_8.name());
            Net.HttpResult r = Net.httpsGet(
                    "https://geocoding-api.open-meteo.com/v1/search?name=" + q
                            + "&count=1&language=pt&format=json",
                    64 * 1024, 10000);
            JSONObject json = new JSONObject(r.body);
            JSONArray results = json.optJSONArray("results");
            if (results == null || results.length() == 0) {
                host.err("cidade não encontrada: " + city);
                return;
            }
            JSONObject place = results.getJSONObject(0);
            String label = place.optString("name", city)
                    + (place.has("admin1") ? ", " + place.optString("admin1") : "")
                    + (place.has("country") ? " (" + place.optString("country") + ")" : "");
            fetchWeather(place.getDouble("latitude"),
                    place.getDouble("longitude"), label);
        } catch (Exception e) {
            host.err("clima falhou: " + MainActivity.friendly(e));
        }
    }

    private void fetchWeather(double lat, double lon, String label) {
        try {
            String url = String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                            + "&current=temperature_2m,relative_humidity_2m,"
                            + "apparent_temperature,weather_code,wind_speed_10m"
                            + "&timezone=auto", lat, lon);
            Net.HttpResult r = Net.httpsGet(url, 64 * 1024, 10000);
            JSONObject current = new JSONObject(r.body).getJSONObject("current");
            int code = current.optInt("weather_code", -1);
            host.print("clima em " + label + ":");
            host.print("  " + weatherDescription(code));
            host.print(String.format(Locale.US,
                    "  temperatura: %.1f °C (sensação %.1f °C)",
                    current.optDouble("temperature_2m"),
                    current.optDouble("apparent_temperature")));
            host.print("  umidade: " + current.optInt("relative_humidity_2m") + "%");
            host.print(String.format(Locale.US, "  vento: %.1f km/h",
                    current.optDouble("wind_speed_10m")));
            host.print("  (fonte: Open-Meteo)");
        } catch (Exception e) {
            host.err("clima falhou: " + MainActivity.friendly(e));
        }
    }

    private static String weatherDescription(int code) {
        switch (code) {
            case 0: return "céu limpo";
            case 1: return "predominantemente limpo";
            case 2: return "parcialmente nublado";
            case 3: return "nublado";
            case 45: case 48: return "neblina";
            case 51: case 53: case 55: return "garoa";
            case 56: case 57: return "garoa congelante";
            case 61: case 63: case 65: return "chuva";
            case 66: case 67: return "chuva congelante";
            case 71: case 73: case 75: case 77: return "neve";
            case 80: case 81: case 82: return "pancadas de chuva";
            case 85: case 86: return "pancadas de neve";
            case 95: return "tempestade";
            case 96: case 99: return "tempestade com granizo";
            default: return "condição desconhecida (código " + code + ")";
        }
    }
}
