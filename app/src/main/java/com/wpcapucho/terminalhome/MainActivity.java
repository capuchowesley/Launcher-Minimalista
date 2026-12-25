package com.wpcapucho.terminalhome;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.TextWatcher;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Launcher Minimalista — aplicativo novo. Mesma interface validada no
 * aparelho + comandos completos, 18 temas, configuração por linha de
 * comando, notificações, SMS e teclado próprio do launcher (painel na
 * própria tela, nas cores do tema; não é IME do sistema).
 * Layout em XML, simples e previsível; sem insets manuais.
 */
public class MainActivity extends Activity {

    Config config;
    private Commands commands;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private boolean editMode;
    final List<String> history = new ArrayList<>();
    private volatile boolean cancelled;
    private volatile Process currentProcess;
    private Future<?> currentTask;
    private Runnable pendingPermissionAction;
    /** Se true, a ação roda mesmo com a permissão negada (ex.: timer). */
    private boolean pendingPermissionOptional;
    private static final int REQ_PERMISSION = 42;
    private int maxRootHeight;
    /** Teclado do sistema visível (janela encolheu com adjustResize). */
    private boolean keyboardVisible;
    /** Painel do teclado próprio aberto. */
    private boolean builtinPanelOpen;
    private boolean symbolsPage;
    /** 0 = desligado, 1 = uma letra, 2 = caps lock. */
    private int shiftState;
    private long lastShiftTapAt;
    private int historyIndex = -1;
    private String historyDraft = "";
    private boolean navigatingHistory;
    private String lastKeyboardMode;
    private Runnable backspaceRepeat;
    private boolean suppressBackspaceClick;
    /** false só na abertura, para a tela começar nos atalhos (topo). */
    private boolean scrollOnPrint;

    private View root;
    private TextView statusDot, statusText, greeting, clock, seconds, dateText;
    private TextView shortcutsHeader, output, prompt;
    private Button themeChip, editButton, sendButton, keyboardSwitchChip;
    private View keyboardSwitchRow;
    private LinearLayout shortcutsList, chipsRow1, chipsRow2, inputRow;
    private LinearLayout keyboardPanel, suggestionsRow;
    private HorizontalScrollView suggestionsScroll;
    private View clockRow, headerRow, separator;
    private ScrollView middleScroll;
    private EditText input;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            updateClock();
            updateStatus();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        config = new Config(this);
        commands = new Commands(this);
        Notify.ensureChannel(this);
        setContentView(R.layout.activity_main);
        // Android 15 (targetSdk 35): tela cheia forçada; respeita as barras
        // do sistema com respiro, sem mudar a interface aprovada.
        final View root = findViewById(android.R.id.content);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = 0, bottom = 0;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                    bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                v.setPadding(0, top, 0, bottom);
                return insets;
            }
        });
        bindViews();
        wireActions();
        refreshChrome();
        print("launcher minimalista — terminal pronto.", config.color("accent"));
        print("digite `help` para os comandos, ou o nome de um aplicativo "
                + "para abrir — as sugestões aparecem ao digitar.",
                config.color("muted"));
        // Cache de apps para as sugestões, sem travar a abertura.
        commands.refreshAppCacheAsync();
        // A partir daqui, saída nova rola até o fim para ficar visível.
        middleScroll.post(() -> scrollOnPrint = true);
        handler.post(ticker);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Voltar ao launcher (Home) não abre teclado sozinho.
        closeBuiltinKeyboard();
        hideSystemKeyboard();
        input.setText("");
        historyIndex = -1;
        historyDraft = "";
        updateClock();
        updateStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateClock();
        updateStatus();
        // Apps instalados/removidos desde a última vez entram nas
        // sugestões (atualização em segundo plano, se o cache venceu).
        commands.refreshAppCacheAsync();
        // Notificações recebidas ecoam como saída do terminal; as que
        // chegaram com a tela em segundo plano são impressas agora.
        LauncherNotificationListener.setEchoSink(this::printNotificationEcho);
    }

    @Override
    protected void onPause() {
        stopBackspaceRepeat();
        LauncherNotificationListener.setEchoSink(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // Como launcher, "voltar" não fecha a tela inicial.
        if (builtinPanelOpen) {
            closeBuiltinKeyboard();
        } else if (editMode) {
            editMode = false;
            rebuildShortcuts();
        } else if (input.length() > 0) {
            input.setText("");
        }
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        statusDot = findViewById(R.id.statusDot);
        statusText = findViewById(R.id.statusText);
        themeChip = findViewById(R.id.themeChip);
        greeting = findViewById(R.id.greeting);
        clockRow = findViewById(R.id.clockRow);
        clock = findViewById(R.id.clock);
        seconds = findViewById(R.id.seconds);
        dateText = findViewById(R.id.dateText);
        headerRow = findViewById(R.id.shortcutsHeaderRow);
        shortcutsHeader = findViewById(R.id.shortcutsHeader);
        editButton = findViewById(R.id.editButton);
        shortcutsList = findViewById(R.id.shortcutsList);
        separator = findViewById(R.id.separator);
        middleScroll = findViewById(R.id.middleScroll);
        output = findViewById(R.id.output);
        chipsRow1 = findViewById(R.id.chipsRow1);
        chipsRow2 = findViewById(R.id.chipsRow2);
        inputRow = findViewById(R.id.inputRow);
        prompt = findViewById(R.id.prompt);
        input = findViewById(R.id.input);
        sendButton = findViewById(R.id.sendButton);
        suggestionsScroll = findViewById(R.id.suggestionsScroll);
        suggestionsRow = findViewById(R.id.suggestionsRow);
        keyboardPanel = findViewById(R.id.keyboardPanel);
        keyboardSwitchRow = findViewById(R.id.keyboardSwitchRow);
        keyboardSwitchChip = findViewById(R.id.keyboardSwitchChip);
    }

    private void wireActions() {
        // Toque alterna o tema na hora; toque longo lista os temas.
        themeChip.setOnClickListener(v -> cycleTheme());
        themeChip.setOnLongClickListener(v -> {
            runCommand("theme list");
            return true;
        });
        editButton.setOnClickListener(v -> {
            editMode = !editMode;
            rebuildShortcuts();
        });
        // Botões não roubam o foco do campo: o cursor fica na entrada.
        for (View b : new View[]{themeChip, editButton, sendButton,
                keyboardSwitchChip}) {
            b.setFocusable(false);
            b.setFocusableInTouchMode(false);
        }
        sendButton.setOnClickListener(v -> submit());
        keyboardSwitchChip.setOnClickListener(v -> switchKeyboardMode(true));
        input.setOnFocusChangeListener((v, hasFocus) ->
                updateKeyboardSwitchChip());
        // Foco automático: tocar no cartão, no prompt ou no campo já
        // foca a entrada, cursor no fim, teclado aberto pronto p/ digitar.
        inputRow.setOnClickListener(v -> focusInputAndOpenKeyboard());
        prompt.setOnClickListener(v -> focusInputAndOpenKeyboard());
        input.setOnClickListener(v -> focusInputAndOpenKeyboard());
        input.setCursorVisible(true);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence cs, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence cs, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                if (!navigatingHistory) historyIndex = -1;
                updateSuggestions();
            }
        });
        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_TAB) {
                completeCurrentToken(true);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                historyStep(-1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                historyStep(1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_ESCAPE && builtinPanelOpen) {
                closeBuiltinKeyboard();
                return true;
            }
            return false;
        });
        // Nada de teclado aberto sozinho na abertura da tela.
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.post(() -> root.requestFocus());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submit();
                return true;
            }
            return false;
        });
        bindChip(R.id.chipHelp, "help");
        bindChip(R.id.chipIfconfig, "ifconfig");
        bindChip(R.id.chipPing, "ping google.com");
        bindChip(R.id.chipNeofetch, "neofetch");
        bindChip(R.id.chipLs, "ls");
        bindChip(R.id.chipBattery, "battery");

        // Com o teclado do sistema aberto a janela encolhe
        // (adjustResize); com o painel próprio, ele ocupa a base.
        // Nos dois casos escondemos os blocos grandes para a saída e a
        // entrada continuarem visíveis acima do teclado.
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            int h = root.getHeight();
            if (h <= 0) return;
            if (h > maxRootHeight) maxRootHeight = h;
            boolean keyboard = maxRootHeight > 0 && h < maxRootHeight * 0.75f;
            if (keyboard == keyboardVisible) return;
            keyboardVisible = keyboard;
            applyKeyboardLayout();
        });
    }

    private void bindChip(int id, String command) {
        Button b = findViewById(id);
        b.setFocusable(false);
        b.setFocusableInTouchMode(false);
        b.setOnClickListener(v -> runCommand(command));
    }

    // ---------------------------------------------------------------- tema

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable card(int radiusDp, int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private CharSequence colored(Object... parts) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i + 1 < parts.length; i += 2) {
            String text = String.valueOf(parts[i]);
            int start = sb.length();
            sb.append(text);
            sb.setSpan(new ForegroundColorSpan((Integer) parts[i + 1]),
                    start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    /** Toque no chip alterna entre os 18 temas, na hora. */
    private void cycleTheme() {
        List<String> names = new ArrayList<>(Themes.THEMES.keySet());
        int next = (names.indexOf(config.get("theme")) + 1) % names.size();
        config.applyTheme(names.get(next));
        refreshChrome();
    }

    /** Aplica tema/cores/configuração em toda a interface (sem mudá-la). */
    void refreshChrome() {
        int bg = config.color("background");
        int surface = config.color("surface");
        int border = config.color("border");
        int text = config.color("text");
        int muted = config.color("muted");
        int accent = config.color("accent");
        root.setBackgroundColor(bg);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        statusText.setTextColor(muted);
        themeChip.setText("tema: " + config.get("theme"));
        themeChip.setTextColor(muted);
        themeChip.setBackground(card(12, surface, border));
        clock.setTextColor(text);
        seconds.setTextColor(muted);
        seconds.setVisibility(config.getBool("clock.seconds")
                ? View.VISIBLE : View.GONE);
        dateText.setTextColor(muted);
        editButton.setTextColor(muted);
        editButton.setBackground(card(12, surface, border));
        separator.setBackgroundColor(border);
        output.setTextColor(text);
        output.setTextSize(Math.max(10, Math.min(24,
                config.getInt("font.size", 14))) + 1);
        prompt.setTextColor(config.color("prompt"));
        prompt.setText(config.prompt());
        input.setTextColor(text);
        input.setHintTextColor(muted);
        sendButton.setBackground(card(14, accent, accent));
        sendButton.setTextColor(bg);
        inputRow.setBackground(card(16, surface, border));
        keyboardSwitchChip.setTextColor(accent);
        keyboardSwitchChip.setBackground(card(18, surface, border));
        for (int id : new int[]{R.id.chipHelp, R.id.chipIfconfig, R.id.chipPing,
                R.id.chipNeofetch, R.id.chipLs, R.id.chipBattery}) {
            Button chip = findViewById(id);
            chip.setTextColor(muted);
            chip.setBackground(card(22, surface, border));
        }
        // Teclado (próprio ou do sistema) acompanha tema/cores na hora.
        syncKeyboardMode();
        rebuildKeyboard();
        applyKeyboardLayout();
        rebuildShortcuts();
        updateClock();
        updateStatus();
    }

    // ------------------------------------------------------- relógio/status

    private String username() {
        return config.get("username");
    }

    private void updateClock() {
        Calendar now = Calendar.getInstance();
        int hour = now.get(Calendar.HOUR_OF_DAY);
        String salutation = hour < 12 ? "bom dia"
                : hour < 18 ? "boa tarde" : "boa noite";
        String customGreeting = config.get("greeting");
        if (customGreeting != null && !customGreeting.trim().isEmpty()) {
            greeting.setText(colored(customGreeting, config.color("muted")));
        } else {
            greeting.setText(colored("$ ", config.color("accent"),
                    "date — " + salutation + ", " + username(), config.color("muted")));
        }
        clock.setText(new SimpleDateFormat(
                config.getBool("clock.24h") ? "HH:mm" : "hh:mm",
                Locale.getDefault()).format(new Date()));
        seconds.setText(new SimpleDateFormat("ss", Locale.getDefault()).format(new Date()));
        String date = new SimpleDateFormat("EEEE, d 'de' MMMM", new Locale("pt", "BR"))
                .format(new Date());
        dateText.setText(date.substring(0, 1).toUpperCase(new Locale("pt", "BR"))
                + date.substring(1));
    }

    private void updateStatus() {
        String network = networkLabel();
        boolean online = !"offline".equals(network);
        statusDot.setTextColor(online ? config.color("accent") : config.color("error"));
        int battery = batteryPercent();
        String text = (online ? "online · " + network : "offline")
                + "  bat " + (battery >= 0 ? battery + "%" : "?")
                + " · v2.4.2" + (isCharging() ? " ⚡" : "");
        statusText.setText(text);
    }

    private String networkLabel() {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network network = cm.getActiveNetwork();
            if (network == null) return "offline";
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null) return "offline";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                // Sem permissão de telefonia nesta etapa: geração quando o
                // Android expõe, senão apenas "dados".
                return "dados";
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ethernet";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "vpn";
            return "online";
        } catch (Exception e) {
            return "offline";
        }
    }

    private Intent batteryIntent() {
        return registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    private int batteryPercent() {
        Intent intent = batteryIntent();
        if (intent == null) return -1;
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) return -1;
        return Math.round(level * 100f / scale);
    }

    private boolean isCharging() {
        Intent intent = batteryIntent();
        if (intent == null) return false;
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        return status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
    }

    // ------------------------------------------------------------- atalhos

    // ------------------------------------------------- teclado próprio
    //
    // Painel dentro da própria tela do launcher, nas cores do tema.
    // Não é um IME do sistema: não pede permissão de teclado e não
    // aparece em nenhum outro aplicativo.

    boolean builtinKeyboard() {
        return !"system".equals(config.get("keyboard.mode"));
    }

    private boolean anyKeyboardOpen() {
        return builtinPanelOpen || keyboardVisible;
    }

    /** Chamado pelo comando 'keyboard' depois de gravar o modo. */
    void onKeyboardModeChanged() {
        refreshChrome();
        if (input.hasFocus() || builtinPanelOpen || keyboardVisible) {
            focusInputAndOpenKeyboard();
        }
    }

    /**
     * Botão visível de troca de teclado: salva o modo (mesma
     * config keyboard.mode dos comandos) e já abre o teclado novo,
     * mantendo foco, texto e posição do cursor/seleção.
     */
    private void switchKeyboardMode(boolean builtin) {
        int selStart = Math.max(0, input.getSelectionStart());
        int selEnd = Math.max(selStart, input.getSelectionEnd());
        config.set("keyboard.mode", builtin ? "builtin" : "system");
        input.requestFocus();
        refreshChrome();
        if (builtin) {
            hideSystemKeyboard();
            openBuiltinKeyboard();
        } else {
            builtinPanelOpen = false;
            stopBackspaceRepeat();
            applyKeyboardLayout();
            showSystemKeyboard();
        }
        input.post(() -> {
            input.requestFocus();
            int len = input.length();
            input.setSelection(Math.min(selStart, len),
                    Math.min(selEnd, len));
        });
    }

    /** Chip "⌨ launcher": só no modo system, com a entrada em uso. */
    private void updateKeyboardSwitchChip() {
        if (keyboardSwitchRow == null) return;
        boolean show = !builtinKeyboard()
                && (input.hasFocus() || keyboardVisible);
        keyboardSwitchRow.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /**
     * Mantém o modo gravado coerente com a tela: no builtin o teclado
     * do sistema não aparece (cursor continua visível); no system o
     * painel próprio some. Troca de modo com a entrada em uso já abre
     * o teclado novo.
     */
    private void syncKeyboardMode() {
        String mode = builtinKeyboard() ? "builtin" : "system";
        boolean changed = lastKeyboardMode != null
                && !lastKeyboardMode.equals(mode);
        lastKeyboardMode = mode;
        input.setShowSoftInputOnFocus(!builtinKeyboard());
        input.setCursorVisible(true);
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor(config.color("accent"));
            cursor.setSize(dp(2), dp(20));
            input.setTextCursorDrawable(cursor);
        }
        if (builtinKeyboard()) {
            if (keyboardVisible) hideSystemKeyboard();
            if (changed && input.hasFocus()) openBuiltinKeyboard();
        } else {
            if (builtinPanelOpen) {
                builtinPanelOpen = false;
                stopBackspaceRepeat();
            }
            if (changed && input.hasFocus()) showSystemKeyboard();
        }
    }

    /** Tocar na entrada: foco, cursor no fim e teclado pronto. */
    private void focusInputAndOpenKeyboard() {
        input.requestFocus();
        input.setCursorVisible(true);
        input.setSelection(input.length());
        if (builtinKeyboard()) {
            hideSystemKeyboard();
            openBuiltinKeyboard();
        } else {
            builtinPanelOpen = false;
            applyKeyboardLayout();
            showSystemKeyboard();
        }
        // Reafirma foco/cursor depois do toque (o clique pode ter
        // posicionado o cursor no meio do texto).
        input.post(() -> {
            input.requestFocus();
            input.setSelection(input.length());
        });
    }

    private void showSystemKeyboard() {
        input.post(() -> {
            input.requestFocus();
            InputMethodManager imm = (InputMethodManager)
                    getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void hideSystemKeyboard() {
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && input.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
    }

    private void openBuiltinKeyboard() {
        builtinPanelOpen = true;
        rebuildKeyboard();
        applyKeyboardLayout();
        middleScroll.post(() -> middleScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void closeBuiltinKeyboard() {
        if (!builtinPanelOpen) return;
        builtinPanelOpen = false;
        stopBackspaceRepeat();
        applyKeyboardLayout();
    }

    /** Blocos grandes somem com qualquer teclado aberto. */
    private void applyKeyboardLayout() {
        boolean open = anyKeyboardOpen();
        int big = open ? View.GONE : View.VISIBLE;
        greeting.setVisibility(big);
        clockRow.setVisibility(big);
        dateText.setVisibility(big);
        boolean showShortcuts = !open && config.getBool("shortcuts.show");
        headerRow.setVisibility(showShortcuts ? View.VISIBLE : View.GONE);
        // Dentro do meio rolável somem só os atalhos; a saída fica.
        shortcutsList.setVisibility(showShortcuts ? View.VISIBLE : View.GONE);
        separator.setVisibility(showShortcuts ? View.VISIBLE : View.GONE);
        chipsRow1.setVisibility(big);
        chipsRow2.setVisibility(big);
        keyboardPanel.setVisibility(builtinPanelOpen ? View.VISIBLE : View.GONE);
        updateKeyboardSwitchChip();
        updateSuggestions();
        if (open) {
            middleScroll.post(() -> middleScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    /** keyboard.size=grande (padrão): padrão do teclado Samsung do
     *  usuário — painel quase de borda a borda, teclas altas e fonte
     *  grande. normal: tamanho compacto da 2.3.0. */
    private boolean kbGrande() {
        return !"normal".equals(config.get("keyboard.size"));
    }

    /** keyboard.height (só no tamanho grande): baixa = padrão da
     *  2.3.4, normal = altura da 2.3.3, alta = altura da 2.3.2. */
    private String kbHeight() {
        String h = config.get("keyboard.height");
        return "normal".equals(h) || "alta".equals(h) ? h : "baixa";
    }

    private LinearLayout keyRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        keyboardPanel.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button makeKey(LinearLayout row, String label, float weight,
                           int fill, int textColor, float textSizeSp,
                           int heightDp, Runnable action) {
        Button key = new Button(this);
        key.setText(label);
        key.setTypeface(Typeface.MONOSPACE);
        key.setTextSize(textSizeSp);
        key.setAllCaps(false);
        key.setSingleLine(true);
        key.setTextColor(textColor);
        // Feedback visual ao pressionar, nas cores do tema.
        StateListDrawable keyBg = new StateListDrawable();
        int pressedFill = fill == config.color("accent")
                ? config.color("success") : config.color("border");
        int radius = kbGrande() ? 12 : 10;
        keyBg.addState(new int[]{android.R.attr.state_pressed},
                card(radius, pressedFill, config.color("border")));
        keyBg.addState(new int[]{},
                card(radius, fill, config.color("border")));
        key.setBackground(keyBg);
        key.setMinWidth(0);
        key.setMinimumWidth(0);
        key.setMinHeight(0);
        key.setMinimumHeight(0);
        key.setPadding(0, 0, 0, 0);
        key.setStateListAnimator(null);
        // Tecla não rouba o foco: o cursor continua na entrada.
        key.setFocusable(false);
        key.setFocusableInTouchMode(false);
        key.setContentDescription(label);
        if (action != null) {
            key.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                action.run();
            });
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, dp(heightDp), weight);
        // grande: 3dp nas laterais = 6dp entre teclas, como no print;
        // 2dp em cima/embaixo para o painel ficar mais baixo (2.3.3).
        int mh = dp(kbGrande() ? 3 : 2);
        int mv = dp(2);
        params.setMargins(mh, mv, mh, mv);
        row.addView(key, params);
        return key;
    }

    private void insertKey(LinearLayout row, String text, float weight,
                           int heightDp) {
        insertKey(row, text, weight, heightDp, kbGrande() ? 20 : 18);
    }

    private void insertKey(LinearLayout row, String text, float weight,
                           int heightDp, float textSizeSp) {
        String label = shiftState > 0 && text.length() == 1
                && Character.isLetter(text.charAt(0))
                ? text.toUpperCase(new Locale("pt", "BR")) : text;
        makeKey(row, label, weight, config.color("background"),
                config.color("text"), textSizeSp, heightDp,
                () -> insertText(text));
    }

    private void functionKey(LinearLayout row, String label, float weight,
                             int heightDp, Runnable action) {
        makeKey(row, label, weight, config.color("surface"),
                config.color("muted"), kbGrande() ? 16 : 15, heightDp, action);
    }

    /** (Re)monta o painel nas cores atuais do tema. */
    private void rebuildKeyboard() {
        if (keyboardPanel == null) return;
        keyboardPanel.removeAllViews();
        keyboardPanel.setBackground(card(16, config.color("surface"),
                config.color("border")));
        boolean grande = kbGrande();
        // grande: largura EXPLÍCITA, sem depender de margem negativa
        // com match_parent (que estourava e cortava as teclas das
        // bordas). Matemática: painel = largura da raiz − 12dp,
        // começando a 6dp da borda esquerda e terminando a 6dp da
        // direita. Numa tela de 393dp: painel de 381dp, de 6dp a
        // 387dp. A margem esquerda compensa o padding da raiz
        // (18dp): 6 − 18 = −12dp. A raiz tem clipToPadding=false
        // para não recortar o painel na área do padding.
        LinearLayout.LayoutParams panelParams =
                (LinearLayout.LayoutParams) keyboardPanel.getLayoutParams();
        if (grande) {
            int rootWidth = root != null && root.getWidth() > 0
                    ? root.getWidth()
                    : getResources().getDisplayMetrics().widthPixels;
            int rootPaddingLeft = root != null ? root.getPaddingLeft() : dp(18);
            panelParams.width = Math.max(dp(200), rootWidth - dp(12));
            panelParams.leftMargin = dp(6) - rootPaddingLeft;
            panelParams.rightMargin = 0;
        } else {
            panelParams.width = LinearLayout.LayoutParams.MATCH_PARENT;
            panelParams.leftMargin = panelParams.rightMargin = 0;
        }
        panelParams.topMargin = dp(8);
        keyboardPanel.setLayoutParams(panelParams);
        keyboardPanel.setPadding(grande ? 0 : dp(4), grande ? dp(3) : dp(6),
                grande ? 0 : dp(4), grande ? dp(3) : dp(6));
        // grande: altura por keyboard.height — baixa (padrão, 2.3.4:
        // mais ~8% abaixo da 2.3.3), normal (2.3.3) ou alta (2.3.2),
        // sempre com a largura corrigida e margens verticais de 2dp.
        // Totais do painel (letras): baixa ~280dp, normal ~302dp,
        // alta ~334dp.
        int utilityH, numbersH, lettersH, bottomH;
        if (!grande) {
            utilityH = 38; numbersH = 46; lettersH = 50; bottomH = 52;
        } else if ("alta".equals(kbHeight())) {
            utilityH = 36; numbersH = 44; lettersH = 56; bottomH = 56;
        } else if ("normal".equals(kbHeight())) {
            utilityH = 32; numbersH = 40; lettersH = 50; bottomH = 50;
        } else {
            utilityH = 30; numbersH = 36; lettersH = 46; bottomH = 46;
        }

        // Fileira utilitária de terminal, com botão visível para
        // trocar ao teclado do Android (⌨ android).
        LinearLayout utility = keyRow();
        functionKey(utility, "tab", 0.9f, utilityH, () -> completeCurrentToken(true));
        functionKey(utility, "↑", 0.8f, utilityH, () -> historyStep(-1));
        functionKey(utility, "↓", 0.8f, utilityH, () -> historyStep(1));
        functionKey(utility, "limpar", 1.5f, utilityH, this::clearInputLine);
        Button toAndroid = makeKey(utility, "⌨ android", 2.2f,
                config.color("surface"), config.color("accent"),
                14, utilityH, () -> switchKeyboardMode(false));
        toAndroid.setContentDescription(
                "usar o teclado do Android nesta tela");
        functionKey(utility, "⌄", 0.9f, utilityH, this::closeBuiltinKeyboard);

        // Números.
        LinearLayout numbers = keyRow();
        for (char c : "1234567890".toCharArray()) {
            insertKey(numbers, String.valueOf(c), 1f, numbersH);
        }

        if (!symbolsPage) {
            for (String line : new String[]{
                    "qwertyuiop", "asdfghjklç"}) {
                LinearLayout row = keyRow();
                for (char c : line.toCharArray()) {
                    insertKey(row, String.valueOf(c), 1f, lettersH);
                }
            }
            LinearLayout row = keyRow();
            boolean shiftActive = shiftState > 0;
            Button shift = makeKey(row, shiftState == 2 ? "⇪" : "⇧", 1.5f,
                    shiftActive ? config.color("accent") : config.color("surface"),
                    shiftActive ? config.color("background") : config.color("muted"),
                    kbGrande() ? 20 : 18, lettersH, this::tapShift);
            shift.setContentDescription("shift (toque longo: caps lock)");
            shift.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                shiftState = shiftState == 2 ? 0 : 2;
                rebuildKeyboard();
                return true;
            });
            for (char c : "zxcvbnm".toCharArray()) {
                insertKey(row, String.valueOf(c), 1f, lettersH);
            }
            addBackspaceKey(row, 1.5f, lettersH);
        } else {
            for (String line : new String[]{
                    "!?@#$%&*()",
                    "-_+=/\\|~<>",
                    ":;'\"[]{}.,"}) {
                LinearLayout row = keyRow();
                for (char c : line.toCharArray()) {
                    insertKey(row, String.valueOf(c), 1f, lettersH);
                }
            }
            LinearLayout accents = keyRow();
            for (char c : "áéíóúâêôãõà".toCharArray()) {
                insertKey(accents, String.valueOf(c), 1f, lettersH, grande ? 19 : 16);
            }
            addBackspaceKey(accents, 1.5f, lettersH);
        }

        // Fileira de baixo: símbolos/ABC, espaço, pontuação e enviar.
        LinearLayout bottom = keyRow();
        functionKey(bottom, symbolsPage ? "ABC" : "?123", 1.6f, bottomH, () -> {
            symbolsPage = !symbolsPage;
            rebuildKeyboard();
        });
        makeKey(bottom, "espaço", 4f, config.color("background"),
                config.color("muted"), grande ? 15 : 14, bottomH, () -> insertText(" "));
        insertKey(bottom, ".", 1f, bottomH);
        insertKey(bottom, ",", 1f, bottomH);
        Button enter = makeKey(bottom, "↵", 1.8f, config.color("accent"),
                config.color("background"), grande ? 22 : 20, bottomH, this::submit);
        enter.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        enter.setContentDescription("enviar comando");
    }

    private void addBackspaceKey(LinearLayout row, float weight, int heightDp) {
        Button key = makeKey(row, "⌫", weight, config.color("surface"),
                config.color("muted"), kbGrande() ? 20 : 18, heightDp, null);
        key.setContentDescription("apagar (segurar apaga repetindo)");
        key.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setAlpha(0.6f);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    deleteBackward();
                    stopBackspaceRepeat();
                    backspaceRepeat = new Runnable() {
                        @Override public void run() {
                            deleteBackward();
                            handler.postDelayed(this, 60);
                        }
                    };
                    handler.postDelayed(backspaceRepeat, 400);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setAlpha(1f);
                    stopBackspaceRepeat();
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        suppressBackspaceClick = true;
                        v.performClick();
                    }
                    return true;
                default:
                    return true;
            }
        });
        // Acessibilidade (clique sem toque) também apaga uma vez; o
        // clique disparado pelo toque acima já apagou no ACTION_DOWN.
        key.setOnClickListener(v -> {
            if (suppressBackspaceClick) {
                suppressBackspaceClick = false;
            } else {
                deleteBackward();
            }
        });
    }

    private void stopBackspaceRepeat() {
        if (backspaceRepeat != null) {
            handler.removeCallbacks(backspaceRepeat);
            backspaceRepeat = null;
        }
    }

    private void tapShift() {
        long now = System.currentTimeMillis();
        if (shiftState == 2) {
            shiftState = 0;
        } else if (shiftState == 1 && now - lastShiftTapAt < 400) {
            shiftState = 2; // toque duplo: caps lock
        } else {
            shiftState = shiftState == 1 ? 0 : 1;
        }
        lastShiftTapAt = now;
        rebuildKeyboard();
    }

    /** Insere no cursor (respeitando seleção) e mantém o foco. */
    private void insertText(String text) {
        String toInsert = text;
        if (shiftState > 0 && text.length() == 1
                && Character.isLetter(text.charAt(0))) {
            toInsert = text.toUpperCase(new Locale("pt", "BR"));
            if (shiftState == 1) {
                shiftState = 0;
                rebuildKeyboard();
            }
        }
        Editable editable = input.getText();
        int start = Math.max(0, input.getSelectionStart());
        int end = Math.max(start, input.getSelectionEnd());
        editable.replace(start, end, toInsert);
        input.requestFocus();
        input.setSelection(start + toInsert.length());
    }

    private void deleteBackward() {
        Editable editable = input.getText();
        int start = Math.max(0, input.getSelectionStart());
        int end = Math.max(start, input.getSelectionEnd());
        if (end > start) {
            editable.delete(start, end);
            input.setSelection(start);
        } else if (start > 0) {
            editable.delete(start - 1, start);
            input.setSelection(start - 1);
        }
        input.requestFocus();
    }

    private void clearInputLine() {
        input.setText("");
        historyIndex = -1;
        historyDraft = "";
        input.requestFocus();
        input.setSelection(0);
        updateSuggestions();
    }

    /** ↑/↓ do painel (e do teclado físico) navegam o histórico. */
    private void historyStep(int delta) {
        if (history.isEmpty()) return;
        if (historyIndex < 0) {
            if (delta > 0) return;
            historyDraft = input.getText().toString();
            historyIndex = history.size() - 1;
        } else {
            historyIndex += delta;
        }
        navigatingHistory = true;
        if (historyIndex >= history.size()) {
            historyIndex = -1;
            input.setText(historyDraft);
        } else {
            if (historyIndex < 0) historyIndex = 0;
            input.setText(history.get(historyIndex));
        }
        navigatingHistory = false;
        input.requestFocus();
        input.setSelection(input.length());
        updateSuggestions();
    }

    // ------------------------------------------------------- completar/tab

    private int[] currentTokenBounds() {
        String text = input.getText().toString();
        int cursor = Math.max(0, Math.min(input.getSelectionStart(), text.length()));
        int start = cursor;
        while (start > 0 && isTokenChar(text.charAt(start - 1))) start--;
        int end = cursor;
        while (end < text.length() && isTokenChar(text.charAt(end))) end++;
        return new int[]{start, end, cursor};
    }

    private boolean isTokenChar(char c) {
        return Character.isLetterOrDigit(c) || c == '.' || c == '_'
                || c == '-' || c == '#';
    }

    /** Uma sugestão da fileira: completar texto ou abrir algo. */
    private static final class Suggestion {
        enum Kind { COMPLETE, OPEN_APP, OPEN_SETTING }

        final Kind kind;
        /** Texto do chip, ex.: "set", "WhatsApp ↗", "⚙ wifi ↗". */
        final String chip;
        /** Texto usado ao completar com tab/toque (kind COMPLETE)
         *  ou nome completo para o tab (apps/configurações). */
        final String complete;
        final Launchables.AppEntry app;
        final Launchables.SettingEntry setting;

        private Suggestion(Kind kind, String chip, String complete,
                           Launchables.AppEntry app,
                           Launchables.SettingEntry setting) {
            this.kind = kind;
            this.chip = chip;
            this.complete = complete;
            this.app = app;
            this.setting = setting;
        }

        static Suggestion complete(String text) {
            return new Suggestion(Kind.COMPLETE, text, text, null, null);
        }

        static Suggestion complete(String chip, String complete) {
            return new Suggestion(Kind.COMPLETE, chip, complete, null, null);
        }

        static Suggestion app(Launchables.AppEntry app) {
            return new Suggestion(Kind.OPEN_APP, app.label + " ↗",
                    app.label, app, null);
        }

        static Suggestion setting(Launchables.SettingEntry setting) {
            return new Suggestion(Kind.OPEN_SETTING,
                    "⚙ " + setting.name + " ↗", setting.phrase,
                    null, setting);
        }
    }

    /** Resultado da análise do que foi digitado até o cursor. */
    private static final class SuggestionContext {
        final List<Suggestion> candidates;
        final String prefix;
        /** true quando o token atual já está completo (ex.: "config")
         *  e a sugestão entra depois dele, sem substituí-lo. */
        final boolean append;
        /** Início do trecho substituído ao completar (nome de app
         *  pode ter espaços); -1 = token atual. */
        final int replaceStart;

        SuggestionContext(List<Suggestion> candidates, String prefix,
                          boolean append) {
            this(candidates, prefix, append, -1);
        }

        SuggestionContext(List<Suggestion> candidates, String prefix,
                          boolean append, int replaceStart) {
            this.candidates = candidates;
            this.prefix = prefix;
            this.append = append;
            this.replaceStart = replaceStart;
        }
    }

    private static List<Suggestion> completes(List<String> texts) {
        List<Suggestion> out = new ArrayList<>();
        for (String text : texts) out.add(Suggestion.complete(text));
        return out;
    }

    /** Comandos de atalho: comportamento de sugestão inalterado. */
    private static boolean isShortcutCommand(String name) {
        return name.equals("add") || name.equals("rm") || name.equals("pin")
                || name.equals("unpin") || name.equals("shortcut");
    }

    private List<String> firstTokenPool() {
        List<String> pool = new ArrayList<>(commands.names());
        pool.addAll(config.aliases().keySet());
        for (Config.Shortcut s : config.shortcuts()) pool.add(s.name);
        Collections.sort(pool);
        List<String> out = new ArrayList<>();
        for (String name : pool) {
            if (!out.contains(name)) out.add(name);
        }
        return out;
    }

    private static List<String> opts(String... values) {
        return new ArrayList<>(Arrays.asList(values));
    }

    /** Valores fechados de uma chave de configuração, ou null. */
    private List<String> configValuesFor(String key) {
        switch (key) {
            case "theme":
                return new ArrayList<>(Themes.THEMES.keySet());
            case "clock.24h":
            case "clock.seconds":
            case "shortcuts.show":
            case "notifications.echo":
                return opts("true", "false");
            case "shortcuts.size":
            case "keyboard.size":
                return opts("grande", "normal");
            case "keyboard.mode":
                return opts("builtin", "system");
            case "keyboard.height":
                return opts("baixa", "normal", "alta");
            case "font.size":
                return opts("12", "14", "16", "18", "20");
            default:
                if (key.startsWith("color.")) {
                    return opts("#3DDC84", "#38BDF8", "#F59E0B",
                            "#F472B6", "#FFFFFF", "#000000");
                }
                return null;
        }
    }

    /**
     * Opções fechadas para o próximo token, dados os tokens já
     * completos (em minúsculas). null = sem sugestões neste ponto
     * (argumento livre ou comando sem subcomandos).
     */
    private List<String> optionsFor(List<String> done) {
        if (done.isEmpty()) return firstTokenPool();
        String cmd = done.get(0);
        switch (cmd) {
            case "config":
                if (done.size() == 1) {
                    return opts("list", "get", "set", "reset",
                            "export", "import");
                }
                if (done.size() == 2) {
                    switch (done.get(1)) {
                        case "get":
                        case "set":
                            return new ArrayList<>(Config.DEFAULTS.keySet());
                        case "reset": {
                            List<String> keys = opts("all");
                            keys.addAll(Config.DEFAULTS.keySet());
                            return keys;
                        }
                        case "import":
                            return opts("confirmo");
                        default:
                            return null;
                    }
                }
                if (done.size() == 3 && done.get(1).equals("set")) {
                    return configValuesFor(done.get(2));
                }
                return null;
            case "theme":
                if (done.size() == 1) {
                    List<String> out = opts("list", "current", "random");
                    out.addAll(Themes.THEMES.keySet());
                    return out;
                }
                return null;
            case "keyboard":
                if (done.size() == 1) {
                    return opts("builtin", "system", "size",
                            "height", "altura");
                }
                if (done.size() == 2 && done.get(1).equals("size")) {
                    return opts("grande", "normal");
                }
                if (done.size() == 2 && (done.get(1).equals("height")
                        || done.get(1).equals("altura"))) {
                    return opts("baixa", "normal", "alta");
                }
                return null;
            case "help":
                if (done.size() == 1) {
                    List<String> names = new ArrayList<>(commands.names());
                    Collections.sort(names);
                    return names;
                }
                return null;
            case "alias":
                if (done.size() == 1) return opts("list", "rm");
                if (done.size() == 2 && done.get(1).equals("rm")) {
                    return new ArrayList<>(config.aliases().keySet());
                }
                return null;
            case "notes":
                if (done.size() == 1) return opts("rm", "clear");
                if (done.size() == 2 && done.get(1).equals("rm")) {
                    List<String> numbers = new ArrayList<>();
                    for (int i = 1; i <= config.notes().size(); i++) {
                        numbers.add(String.valueOf(i));
                    }
                    return numbers;
                }
                return null;
            case "history":
                return done.size() == 1 ? opts("clear") : null;
            case "timer":
                return done.size() == 1
                        ? opts("cancel", "status", "30s", "1m", "5m", "10m")
                        : null;
            case "flash":
                return done.size() == 1
                        ? opts("on", "off", "toggle", "status") : null;
            case "volume":
                return done.size() == 1
                        ? opts("up", "down", "mute", "0", "25", "50", "75", "100")
                        : null;
            case "brightness":
                return done.size() == 1
                        ? opts("auto", "25", "50", "75", "100") : null;
            case "bluetooth":
                return done.size() == 1
                        ? opts("on", "off", "info", "status") : null;
            case "wifi":
                return done.size() == 1
                        ? opts("on", "off", "settings") : null;
            case "music":
                return done.size() == 1
                        ? opts("open", "play", "pause", "next", "prev", "stop")
                        : null;
            case "notifications":
                return done.size() == 1
                        ? opts("list", "access", "test", "settings") : null;
            case "sms":
                return done.size() == 1 ? opts("open", "send") : null;
            case "vibrate":
                return done.size() == 1
                        ? opts("100", "200", "500", "1000") : null;
            case "portscan":
                if (done.size() >= 2
                        && !done.contains("--confirmo-autorizacao")) {
                    return opts("--confirmo-autorizacao");
                }
                return null;
            default:
                return null;
        }
    }

    private static List<String> filterByPrefix(List<String> options,
                                               String prefix) {
        List<String> out = new ArrayList<>();
        String lower = prefix.toLowerCase(Locale.ROOT);
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)
                    && !out.contains(option)) {
                out.add(option);
            }
        }
        return out;
    }

    /**
     * Analisa o texto até o cursor e devolve as sugestões do ponto
     * atual:
     * - "open <busca>": aplicativos e configurações que casam;
     * - "apps <busca>": aplicativos que casam (toque completa);
     * - primeiro token / nome solto: comandos que casam, depois
     *   aplicativos e configurações que casam (filtrando a cada
     *   letra, sem diferenciar maiúsculas/acentos);
     * - comando completo com opções: subcomandos/valores (2.4.0).
     */
    private SuggestionContext suggestionContext() {
        String text = input.getText().toString();
        int cursor = Math.max(0,
                Math.min(input.getSelectionStart(), text.length()));
        String before = text.substring(0, cursor);
        String trimmed = before.trim();
        List<String> tokens = trimmed.isEmpty()
                ? new ArrayList<>()
                : new ArrayList<>(Arrays.asList(trimmed.split("\\s+")));
        boolean endsWithSpace = !before.isEmpty()
                && Character.isWhitespace(before.charAt(before.length() - 1));
        List<String> done;
        String prefix;
        if (endsWithSpace || tokens.isEmpty()) {
            done = tokens;
            prefix = "";
        } else {
            done = new ArrayList<>(tokens.subList(0, tokens.size() - 1));
            prefix = tokens.get(tokens.size() - 1);
        }
        List<String> doneLower = new ArrayList<>();
        for (String token : done) {
            doneLower.add(token.toLowerCase(Locale.ROOT));
        }
        // Primeiro token vazio: sem chips (como antes).
        if (doneLower.isEmpty() && prefix.isEmpty()) {
            return new SuggestionContext(new ArrayList<>(), prefix, false);
        }
        String first = tokens.isEmpty() ? ""
                : tokens.get(0).toLowerCase(Locale.ROOT);

        // open/apps: a busca é o resto da linha (nome pode ter espaços).
        if (first.equals("open") || first.equals("apps")) {
            int pos = 0;
            while (pos < before.length()
                    && Character.isWhitespace(before.charAt(pos))) pos++;
            while (pos < before.length()
                    && !Character.isWhitespace(before.charAt(pos))) pos++;
            int firstEnd = pos;
            while (pos < before.length()
                    && Character.isWhitespace(before.charAt(pos))) pos++;
            String query = before.substring(pos).trim();
            String lead = pos == firstEnd ? " " : "";
            List<Suggestion> out = new ArrayList<>();
            for (Launchables.AppEntry app : Launchables.matchApps(
                    commands.launchableApps(), query)) {
                if (first.equals("open")) {
                    out.add(Suggestion.app(app));
                } else {
                    out.add(Suggestion.complete(app.label,
                            lead + app.label + " "));
                }
            }
            if (first.equals("open")) {
                for (Launchables.SettingEntry e
                        : Launchables.matchSettings(query)) {
                    out.add(Suggestion.setting(e));
                }
            }
            return new SuggestionContext(out, query, false, pos);
        }

        // Comandos de atalho mantêm o comportamento anterior.
        if (!doneLower.isEmpty() && isShortcutCommand(doneLower.get(0))) {
            return new SuggestionContext(
                    completes(filterByPrefix(firstTokenPool(), prefix)),
                    prefix, false);
        }

        boolean knownFirst = commands.names().contains(first)
                || config.aliases().containsKey(first)
                || isShortcutName(first);
        if (!knownFirst) {
            // Nome solto: comandos (só no primeiro token), depois
            // aplicativos e configurações que casam com o digitado.
            List<Suggestion> out = new ArrayList<>();
            if (tokens.size() == 1 && !endsWithSpace) {
                out.addAll(completes(
                        filterByPrefix(firstTokenPool(), prefix)));
            }
            for (Launchables.AppEntry app : Launchables.matchApps(
                    commands.launchableApps(), trimmed)) {
                out.add(Suggestion.app(app));
            }
            for (Launchables.SettingEntry e
                    : Launchables.matchSettings(trimmed)) {
                out.add(Suggestion.setting(e));
            }
            int startAt = 0;
            while (startAt < before.length()
                    && Character.isWhitespace(before.charAt(startAt))) {
                startAt++;
            }
            return new SuggestionContext(out, trimmed, false, startAt);
        }

        List<String> options = optionsFor(doneLower);
        if (options == null) {
            return new SuggestionContext(new ArrayList<>(), prefix, false);
        }
        // Token atual já é uma opção completa com próximo nível
        // (ex.: "config", "config set", "keyboard size"): mostra o
        // próximo nível mesmo sem espaço no fim.
        if (!prefix.isEmpty()) {
            for (String option : options) {
                if (option.equalsIgnoreCase(prefix)) {
                    List<String> nextDone = new ArrayList<>(doneLower);
                    nextDone.add(prefix.toLowerCase(Locale.ROOT));
                    List<String> next = optionsFor(nextDone);
                    if (next != null) {
                        return new SuggestionContext(
                                completes(next), "", true);
                    }
                    break;
                }
            }
        }
        return new SuggestionContext(
                completes(filterByPrefix(options, prefix)), prefix, false);
    }

    private boolean isShortcutName(String name) {
        for (Config.Shortcut s : config.shortcuts()) {
            if (s.name.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private void replaceRange(int start, int end, String text) {
        Editable editable = input.getText();
        editable.replace(start, end, text);
        input.requestFocus();
        input.setSelection(start + text.length());
        updateSuggestions();
    }

    private void replaceCurrentToken(String replacement, boolean addSpace) {
        int[] bounds = currentTokenBounds();
        replaceRange(bounds[0], bounds[1],
                replacement + (addSpace ? " " : ""));
    }

    /**
     * Aplica uma sugestão: chip de aplicativo/configuração abre na
     * hora; chip de completar substitui o trecho atual (ou, se ele
     * já está completo, acrescenta depois dele).
     */
    private void applySuggestion(Suggestion suggestion,
                                 SuggestionContext context) {
        if (suggestion.kind == Suggestion.Kind.OPEN_APP) {
            print("abrindo " + suggestion.app.label + " ...");
            input.setText("");
            launchPackage(suggestion.app.pkg, suggestion.app.label);
            updateSuggestions();
            return;
        }
        if (suggestion.kind == Suggestion.Kind.OPEN_SETTING) {
            input.setText("");
            Launchables.openSetting(this, suggestion.setting);
            updateSuggestions();
            return;
        }
        if (context.append) {
            int[] bounds = currentTokenBounds();
            String text = " " + suggestion.complete + " ";
            input.getText().insert(bounds[1], text);
            input.requestFocus();
            input.setSelection(bounds[1] + text.length());
            updateSuggestions();
            return;
        }
        int[] bounds = currentTokenBounds();
        int start = context.replaceStart >= 0
                ? context.replaceStart : bounds[0];
        String text = suggestion.complete;
        if (!text.endsWith(" ")) text += " ";
        replaceRange(start, bounds[1], text);
    }

    /** Candidatos visíveis: completar igual ao já digitado some,
     *  mas abrir (app/configuração) continua aparecendo. */
    private List<Suggestion> visibleCandidates(SuggestionContext context) {
        List<Suggestion> out = new ArrayList<>(context.candidates);
        if (!context.append) {
            out.removeIf(c -> c.kind == Suggestion.Kind.COMPLETE
                    && c.complete.trim().equalsIgnoreCase(context.prefix));
        }
        return out;
    }

    /** Tab: completa no contexto atual (comando, subcomando, valor,
     *  aplicativo ou configuração); se houver vários, completa o
     *  prefixo comum ou mostra as opções. */
    private void completeCurrentToken(boolean announce) {
        SuggestionContext context = suggestionContext();
        List<Suggestion> candidates = visibleCandidates(context);
        if (candidates.isEmpty()) {
            if (context.prefix.isEmpty() && !context.append) {
                insertText("  ");
            }
            return;
        }
        if (candidates.size() == 1) {
            Suggestion only = candidates.get(0);
            if (only.kind == Suggestion.Kind.COMPLETE) {
                applySuggestion(only, context);
            } else {
                // Único app/configuração: tab completa o nome
                // (enviar abre); tocar no chip abre direto.
                int[] bounds = currentTokenBounds();
                int start = context.replaceStart >= 0
                        ? context.replaceStart : bounds[0];
                replaceRange(start, bounds[1], only.complete + " ");
            }
            return;
        }
        String common = Launchables.normalize(candidates.get(0).complete);
        for (Suggestion candidate : candidates) {
            String norm = Launchables.normalize(candidate.complete);
            int i = 0;
            while (i < common.length() && i < norm.length()
                    && common.charAt(i) == norm.charAt(i)) i++;
            common = common.substring(0, i);
        }
        if (!context.append
                && common.length()
                        > Launchables.normalize(context.prefix).length()) {
            int[] bounds = currentTokenBounds();
            int start = context.replaceStart >= 0
                    ? context.replaceStart : bounds[0];
            // Em "open"/"apps" sem busca ainda, mantém o espaço.
            String text = start > 0
                    && !Character.isWhitespace(
                            input.getText().charAt(start - 1))
                    && context.prefix.isEmpty()
                    ? " " + common : common;
            replaceRange(start, bounds[1], text);
        } else if (announce) {
            int cursor = Math.max(0, Math.min(input.getSelectionStart(),
                    input.length()));
            List<String> labels = new ArrayList<>();
            for (Suggestion c : candidates) labels.add(c.chip);
            print(String.join("  ", labels), config.color("muted"));
            input.requestFocus();
            input.setSelection(cursor);
            updateSuggestions();
        }
    }

    /** Chips de sugestão acima da entrada, ao digitar. */
    private void updateSuggestions() {
        if (suggestionsRow == null) return;
        suggestionsRow.removeAllViews();
        if (!anyKeyboardOpen()) {
            suggestionsScroll.setVisibility(View.GONE);
            return;
        }
        SuggestionContext context = suggestionContext();
        List<Suggestion> candidates = visibleCandidates(context);
        if (candidates.isEmpty()) {
            suggestionsScroll.setVisibility(View.GONE);
            return;
        }
        suggestionsScroll.setVisibility(View.VISIBLE);
        for (Suggestion candidate : candidates) {
            Button chip = new Button(this);
            chip.setText(candidate.chip);
            chip.setTypeface(Typeface.MONOSPACE);
            chip.setTextSize(14);
            chip.setAllCaps(false);
            chip.setTextColor(config.color("accent"));
            chip.setBackground(card(18, config.color("surface"),
                    config.color("border")));
            chip.setMinWidth(0);
            chip.setMinimumWidth(0);
            chip.setMinHeight(dp(36));
            chip.setMinimumHeight(dp(36));
            chip.setPadding(dp(14), 0, dp(14), 0);
            chip.setStateListAnimator(null);
            chip.setFocusable(false);
            chip.setFocusableInTouchMode(false);
            chip.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                applySuggestion(candidate, context);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(38));
            params.setMargins(0, 0, dp(8), 0);
            suggestionsRow.addView(chip, params);
        }
        suggestionsScroll.post(() -> suggestionsScroll.scrollTo(0, 0));
    }

    /** Redesenha as sugestões (ex.: cache de apps acabou de carregar). */
    void updateSuggestionsPublic() {
        updateSuggestions();
    }

    /** Trabalho em segundo plano sem mexer no cancelamento (ctrlc). */
    void runBackground(Runnable work) {
        executor.submit(work);
    }

    private void rebuildShortcuts() {
        List<Config.Shortcut> list = config.shortcuts();
        shortcutsHeader.setText(colored("~/", config.color("accent"),
                "atalhos  (" + list.size() + ")", config.color("muted")));
        editButton.setText(editMode ? "pronto" : "editar");
        shortcutsList.removeAllViews();
        for (int i = 0; i < list.size(); i++) {
            final int index = i;
            final Config.Shortcut s = list.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), 0, dp(16), 0);
            row.setBackground(card(16, config.color("surface"), config.color("border")));
            int rowHeight = "normal".equals(config.get("shortcuts.size")) ? 44 : 52;
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(rowHeight));
            if (i > 0) rowParams.topMargin = dp(8);
            row.setLayoutParams(rowParams);

            TextView number = mono(15);
            number.setText(String.format(Locale.US, "%02d", i + 1));
            number.setTextColor(config.color("muted"));
            number.setMinWidth(dp(44));
            row.addView(number);

            TextView name = mono(19);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setText(colored("./", config.color("accent"), s.name, config.color("text")));
            row.addView(name, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (editMode) {
                row.addView(editControl(s.pinned ? "★" : "☆",
                        s.pinned ? config.color("warning") : config.color("muted"),
                        v -> togglePin(index)));
                row.addView(editControl("↑", config.color("muted"), v -> moveShortcut(index, -1)));
                row.addView(editControl("↓", config.color("muted"), v -> moveShortcut(index, 1)));
                row.addView(editControl("✕", config.color("error"),
                        v -> removeShortcut(index)));
            } else {
                if (s.pinned) {
                    TextView star = mono(15);
                    star.setText("*");
                    star.setTextColor(config.color("warning"));
                    star.setPadding(0, 0, dp(18), 0);
                    row.addView(star);
                }
                TextView arrow = mono(16);
                arrow.setText("↗");
                arrow.setTextColor(config.color("muted"));
                row.addView(arrow);
                row.setOnClickListener(v -> openShortcut(s));
                row.setOnLongClickListener(v -> {
                    togglePin(index);
                    return true;
                });
            }
            shortcutsList.addView(row);
        }
    }

    private TextView mono(float sizeSp) {
        TextView tv = new TextView(this);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(sizeSp);
        return tv;
    }

    private Button editControl(String label, int textColor, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTypeface(Typeface.MONOSPACE);
        b.setTextSize(17);
        b.setAllCaps(false);
        b.setBackground(null);
        b.setTextColor(textColor);
        b.setMinWidth(dp(42));
        b.setMinimumWidth(dp(42));
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(2), dp(2), dp(2), dp(2));
        b.setStateListAnimator(null);
        b.setOnClickListener(listener);
        return b;
    }

    private void togglePin(int index) {
        List<Config.Shortcut> list = config.shortcuts();
        if (index < 0 || index >= list.size()) return;
        Config.Shortcut s = list.get(index);
        s.pinned = !s.pinned;
        config.saveShortcuts(list);
        rebuildShortcuts();
        print((s.pinned ? "fixado: " : "desfixado: ") + s.name, config.color("muted"));
    }

    private void moveShortcut(int index, int delta) {
        List<Config.Shortcut> list = config.shortcuts();
        int target = index + delta;
        if (index < 0 || index >= list.size() || target < 0 || target >= list.size()) return;
        Config.Shortcut s = list.remove(index);
        list.add(target, s);
        config.saveShortcuts(list);
        rebuildShortcuts();
    }

    private void removeShortcut(int index) {
        List<Config.Shortcut> list = config.shortcuts();
        if (index < 0 || index >= list.size()) return;
        Config.Shortcut removed = list.remove(index);
        config.saveShortcuts(list);
        rebuildShortcuts();
        print("atalho removido: " + removed.name, config.color("muted"));
    }

    void openShortcut(Config.Shortcut s) {
        openTarget(s.target, s.name);
    }

    void openTarget(String target, String label) {
        try {
            if (target.startsWith("pkg:")) {
                launchPackage(target.substring(4), label);
            } else if (target.startsWith("url:")) {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(target.substring(4))));
            } else if (target.equals("tel:")) {
                startActivity(new Intent(Intent.ACTION_DIAL));
            } else if (target.startsWith("tel:")) {
                startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse(target)));
            } else if (target.startsWith("sms:")) {
                startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse(target)));
            } else if (target.equals("intent:messages")) {
                Intent i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_APP_MESSAGING);
                try {
                    startActivity(i);
                } catch (ActivityNotFoundException e) {
                    startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse("sms:")));
                }
            } else if (target.equals("intent:camera")) {
                startActivity(new Intent(MediaStore.ACTION_IMAGE_CAPTURE));
            } else if (target.equals("intent:settings")) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } else if (target.equals("intent:files")) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivity(i);
            } else if (target.equals("intent:music")) {
                Intent i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_APP_MUSIC);
                startActivity(i);
            } else {
                err("atalho com destino desconhecido: " + target);
            }
        } catch (ActivityNotFoundException e) {
            err("não encontrei um app para abrir '" + label + "'.");
        } catch (Exception e) {
            err("erro ao abrir '" + label + "': " + friendly(e));
        }
    }

    void launchPackage(String pkg, String label) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null) {
            err("app não instalado (ou sem tela inicial): " + label + " (" + pkg + ")");
            print("instale pela Play Store ou remova o atalho com 'rm " + label + "'.");
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
    }

    // -------------------------------------------------------------- saída

    void print(String text) {
        print(text, config.color("text"));
    }

    void print(String text, int textColor) {
        if (text == null) text = "";
        appendToOutput(colored(text + "\n", textColor));
    }

    /**
     * Notificação recebida como saída do terminal:
     * [14:32] whatsapp · Maria: oi, chegou?
     */
    private void printNotificationEcho(LauncherNotificationListener.Entry e) {
        String time = new java.text.SimpleDateFormat("HH:mm",
                java.util.Locale.getDefault()).format(new java.util.Date(e.postTime));
        String title = e.title.replaceAll("\\s+", " ").trim();
        String text = e.text.replaceAll("\\s+", " ").trim();
        if (text.length() > 200) text = text.substring(0, 200) + "…";
        String body;
        if (!title.isEmpty() && !text.isEmpty()) body = title + ": " + text;
        else body = title.isEmpty() ? text : title;
        appendToOutput(colored(
                "[" + time + "] ", config.color("muted"),
                e.appLabel.toLowerCase(java.util.Locale.ROOT), config.color("accent"),
                " · " + body + "\n", config.color("text")));
    }

    private void appendToOutput(CharSequence chunk) {
        Runnable append = () -> {
            output.append(chunk);
            CharSequence all = output.getText();
            if (all.length() > 120_000) {
                output.setText(all.subSequence(all.length() - 80_000, all.length()));
            }
            if (scrollOnPrint) {
                middleScroll.post(() -> middleScroll.fullScroll(View.FOCUS_DOWN));
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) append.run();
        else runOnUiThread(append);
    }

    void err(String text) {
        print(text, config.color("error"));
    }

    void ok(String text) {
        print(text, config.color("success"));
    }

    void warn(String text) {
        print(text, config.color("warning"));
    }

    void clearOutput() {
        runOnUiThread(() -> {
            output.setText("");
            middleScroll.post(() -> middleScroll.scrollTo(0, 0));
        });
    }

    private void submit() {
        String line = input.getText().toString().trim();
        if (line.isEmpty()) return;
        boolean wasTyping = builtinPanelOpen || keyboardVisible || input.hasFocus();
        input.setText("");
        historyIndex = -1;
        historyDraft = "";
        runCommand(line);
        // Depois de enviar, foco e teclado continuam prontos p/ o próximo.
        if (wasTyping && !isFinishing()) {
            input.post(() -> {
                input.requestFocus();
                input.setSelection(input.length());
                if (builtinKeyboard()) {
                    if (builtinPanelOpen) openBuiltinKeyboard();
                } else if (keyboardVisible) {
                    showSystemKeyboard();
                }
            });
        }
    }

    // ------------------------------------------------------------ comandos

    private void runCommand(String line) {
        if (line == null || line.trim().isEmpty()) return;
        line = line.trim();
        print(config.prompt() + line, config.color("prompt"));
        if (history.isEmpty() || !history.get(history.size() - 1).equals(line)) {
            history.add(line);
            if (history.size() > 200) history.remove(0);
        }
        commands.execute(line);
    }

    // ------------------------------------------------- suporte aos comandos

    /** Roda trabalho longo fora da thread principal; cancelável com ctrlc. */
    void async(Runnable work) {
        cancelled = false;
        currentTask = executor.submit(() -> {
            try {
                work.run();
            } catch (Exception e) {
                if (!cancelled) err("erro: " + friendly(e));
            }
        });
    }

    boolean isCancelled() {
        return cancelled;
    }

    void setProcess(Process process) {
        currentProcess = process;
    }

    void cancelCurrent() {
        cancelled = true;
        Process process = currentProcess;
        if (process != null) process.destroy();
        if (currentTask != null) currentTask.cancel(true);
        commands.cancelTimer();
    }

    void restartLauncher() {
        handler.postDelayed(this::recreate, 300);
    }

    static String friendly(Exception e) {
        String msg = e.getMessage();
        if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
        return msg;
    }

    void toast(String text) {
        runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_SHORT).show());
    }

    // ------------------------------------------------------------- permissões

    boolean hasPermission(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** Pede permissões só quando um comando precisa; roda a ação se concedidas. */
    void requestPerms(String[] permissions, Runnable onGranted) {
        List<String> missing = new ArrayList<>();
        for (String permission : permissions) {
            if (!hasPermission(permission)) missing.add(permission);
        }
        if (missing.isEmpty()) {
            onGranted.run();
            return;
        }
        pendingPermissionAction = onGranted;
        pendingPermissionOptional = false;
        requestPermissions(missing.toArray(new String[0]), REQ_PERMISSION);
    }

    /** Como requestPerms, mas a ação roda mesmo se negarem (timer). */
    void requestPermsOptional(String[] permissions, Runnable action) {
        List<String> missing = new ArrayList<>();
        for (String permission : permissions) {
            if (!hasPermission(permission)) missing.add(permission);
        }
        if (missing.isEmpty()) {
            action.run();
            return;
        }
        pendingPermissionAction = action;
        pendingPermissionOptional = true;
        requestPermissions(missing.toArray(new String[0]), REQ_PERMISSION);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSION) return;
        boolean anyGranted = false;
        for (int result : grantResults) {
            if (result == PackageManager.PERMISSION_GRANTED) anyGranted = true;
        }
        Runnable action = pendingPermissionAction;
        boolean optional = pendingPermissionOptional;
        pendingPermissionAction = null;
        pendingPermissionOptional = false;
        if (action != null && (anyGranted || optional)) {
            action.run();
        } else if (action != null) {
            err("permissão negada — o comando não foi executado.");
            print("você pode liberar depois em Configurações > Apps > "
                    + "Launcher Minimalista > Permissões.");
        }
    }

    static final String PERM_LOCATION = Manifest.permission.ACCESS_FINE_LOCATION;
    static final String PERM_COARSE = Manifest.permission.ACCESS_COARSE_LOCATION;
    static final String PERM_CONTACTS = Manifest.permission.READ_CONTACTS;

}
