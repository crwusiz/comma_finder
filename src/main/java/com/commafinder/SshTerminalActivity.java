package com.commafinder;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.gson.Gson;
import com.commafinder.SshMacroFile.MacroItem;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchChangedHostKeyException;
import com.jcraft.jsch.JSchUnknownHostKeyException;
import com.jcraft.jsch.Session;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressLint({"SetTextI18n", "SpellCheckingInspection"})
public class SshTerminalActivity extends AppCompatActivity {

    private static final String TAG = "SshTerminal";
    private static final int MAX_CONSOLE_CHARS = 200_000;
    private static final float KEYBOARD_COLUMN_COUNT = 10.0f;
    private static final int KEYBOARD_KEY_HEIGHT_DP = 48;
    private static final int KEYBOARD_KEY_GAP_DP = 2;
    private static final float KEYBOARD_TEXT_SIZE_SP = 18f;
    private static final float KEYBOARD_ICON_SIZE_SP = 21f;
    private static final String CUSTOM_KEY_FILE_NAME = "custom_id_rsa";
    private static final String DEFAULT_KEY_FILE_NAME = "id_rsa_current";
    private static final String DEFAULT_KEY_STAGING_FILE_NAME = "id_rsa_staging";
    private static final String DEFAULT_KEY_ASSET_NAME = "id_rsa.pem";
    private static final Pattern OSC_PATTERN =
            Pattern.compile("\u001B].*?(?:\u0007|\u001B\\\\)");
    private static final Pattern CHARSET_PATTERN =
            Pattern.compile("\u001B[()][A-Za-z0-9]");
    private static final Pattern SINGLE_ESCAPE_PATTERN =
            Pattern.compile("\u001B[=><M78]");
    private static final Pattern CSI_PATTERN =
            Pattern.compile("\u001B\\[([0-9;?=<>]*)([a-zA-Z])");

    private String targetIp;
    private AlertDialog hostKeyDialog;
    private int keySelectionGeneration;

    private TextView tvStatusIcon;
    private TextView tvTitle;
    private TextView tvConsole;
    private ScrollView scrollConsole;
    private TextView reconnectButton;
    private EditText etInput;
    private LinearLayout macroContainer;

    private LinearLayout inputLayout;
    private LinearLayout customKeyboardLayout;
    private boolean isAutoScroll = true;
    private TextView btnAutoScroll;

    private LinearLayout macroHeader;
    private HorizontalScrollView macroScroll;
    private TextView btnToggleKb;
    private EditText macroKeyboardTarget;
    private EditText macroLabelInput;
    private EditText macroCommandInput;

    private static final String SHIFT_INACTIVE_KEY = "SHIFT_INACTIVE";
    private static final String SHIFT_ACTIVE_KEY = "SHIFT_ACTIVE";
    private static final String BACKSPACE_KEY = "BACKSPACE";
    private static final String NUMERIC_KEY = "NUMERIC";
    private static final String SYMBOL_KEY = "SYMBOL";
    private static final String ABC_KEY = "ABC";
    private static final String SPACE_KEY = "SPACE";
    private static final String ENTER_KEY = "ENTER";

    private enum KeyboardMode {
        LOWERCASE, UPPERCASE, NUMBERS, SPECIALS
    }

    private static final String[][] LOWERCASE_KEYBOARD = {
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {SHIFT_INACTIVE_KEY, "z", "x", "c", "v", "b", "n", "m", BACKSPACE_KEY},
            {NUMERIC_KEY, "/", "-", SPACE_KEY, ".", ENTER_KEY}
    };

    private static final String[][] UPPERCASE_KEYBOARD = {
            {"Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"},
            {"A", "S", "D", "F", "G", "H", "J", "K", "L"},
            {SHIFT_ACTIVE_KEY, "Z", "X", "C", "V", "B", "N", "M", BACKSPACE_KEY},
            {NUMERIC_KEY, "/", "-", SPACE_KEY, ".", ENTER_KEY}
    };

    private static final String[][] NUMBER_KEYBOARD = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
            {"-", "/", ":", ";", "(", ")", "$", "&", "@", "\""},
            {SYMBOL_KEY, "_", ",", "?", "!", "`", BACKSPACE_KEY},
            {ABC_KEY, SPACE_KEY, ".", ENTER_KEY}
    };

    private static final String[][] SPECIAL_KEYBOARD = {
            {"[", "]", "{", "}", "#", "%", "^", "*", "+", "="},
            {"_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•"},
            {NUMERIC_KEY, "-", ",", "?", "!", "'", BACKSPACE_KEY},
            {ABC_KEY, SPACE_KEY, ".", ENTER_KEY}
    };

    private KeyboardMode keyboardMode = KeyboardMode.LOWERCASE;
    private volatile boolean isSshConnected;

    private volatile Session session;
    private volatile ChannelShell channel;
    private volatile OutputStream outStream;
    private final ExecutorService connectionExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService commandExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService fileImportExecutor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService tmuxStateExecutor = Executors.newSingleThreadScheduledExecutor();
    private final AtomicInteger connectionGeneration = new AtomicInteger();
    private volatile boolean destroyed;

    // Accessed only by tmuxStateExecutor; disconnecting the SSH session also closes this channel.
    private TmuxStateRequest tmuxStateRequest;

    private static final class TmuxStateRequest {
        final int generation;
        final Session session;
        final ChannelShell shell;
        final ChannelExec inspectChannel;
        final ByteArrayOutputStream snapshot = new ByteArrayOutputStream();
        final byte[] buffer = new byte[1024];
        InputStream input;
        long deadline;

        TmuxStateRequest(int generation, Session session, ChannelShell shell, ChannelExec inspectChannel) {
            this.generation = generation;
            this.session = session;
            this.shell = shell;
            this.inspectChannel = inspectChannel;
        }
    }

    private volatile boolean isTmuxMode = false;

    private int currentTextColor = Color.parseColor("#DDDDDD");
    private int currentBgColor = Color.TRANSPARENT;
    private boolean currentIsBold = false;
    private String ansiLeftover = "";

    private static final String PREF_NAME = "CommaFinderPrefs";
    private static final String KEY_USE_CUSTOM_KEY = "use_custom_key";
    private ActivityResultLauncher<Intent> keyPickerLauncher;
    private ActivityResultLauncher<Intent> macroExportLauncher;
    private ActivityResultLauncher<Intent> macroImportLauncher;

    private final List<MacroItem> macroList = new ArrayList<>();
    private int macroRevision;
    private static final String PREF_MACROS = "MacroPrefs";
    private static final String KEY_MACROS_JSON = "macros_json";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        targetIp = getIntent().getStringExtra("IP");
        if (!NetworkUtils.isPrivateIpv4(targetIp)) {
            Toast.makeText(this, R.string.local_web_invalid_address, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        keyPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        Uri uri = result.getData().getData();
                        if (uri == null) return;
                        int selection = ++keySelectionGeneration;
                        fileImportExecutor.execute(() -> importCustomKey(uri, selection));
                    }
                }
        );

        macroExportLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        Uri uri = result.getData().getData();
                        if (uri == null) return;
                        try {
                            SharedPreferences prefs = getSharedPreferences(PREF_MACROS, Context.MODE_PRIVATE);
                            String jsonString = prefs.getString(KEY_MACROS_JSON, "[]");
                            try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                                if (output == null) return;
                                output.write(jsonString.getBytes(StandardCharsets.UTF_8));
                            }
                            Toast.makeText(this, "매크로 내보내기 완료!", Toast.LENGTH_SHORT).show();
                        } catch (Exception e) {
                            Log.e(TAG, "Macro export error", e);
                            Toast.makeText(this, "내보내기 실패: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    }
                }
        );

        macroImportLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        Uri uri = result.getData().getData();
                        if (uri == null) return;
                        int revision = ++macroRevision;
                        fileImportExecutor.execute(() -> importMacros(uri, revision));
                    }
                }
        );

        loadMacros();
        buildUI();
        connectSSH();
        tmuxStateExecutor.scheduleWithFixedDelay(this::pollTmuxState, 1, 1, TimeUnit.SECONDS);
    }

    private void buildUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0A0A0A"));
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            int top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
            int bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            v.setPadding(dp(16), dp(16) + top, dp(16), dp(16) + bottom);
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);

        tvStatusIcon = new TextView(this);
        tvStatusIcon.setText("🔴");
        tvStatusIcon.setTextSize(14f);
        tvStatusIcon.setPadding(0, 0, dp(8), 0);
        header.addView(tvStatusIcon);

        tvTitle = new TextView(this);
        tvTitle.setText("COMMA SSH ❯ " + targetIp);
        tvTitle.setTextColor(Color.parseColor("#00E676"));
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f));
        header.addView(tvTitle);

        btnAutoScroll = new TextView(this);
        btnAutoScroll.setText("📜스크롤:ON");
        btnAutoScroll.setTextColor(Color.parseColor("#4FC3F7"));
        btnAutoScroll.setPadding(dp(10), dp(5), dp(10), dp(5));
        btnAutoScroll.setOnClickListener(v -> {
            isAutoScroll = !isAutoScroll;
            btnAutoScroll.setText(isAutoScroll ? "📜스크롤:ON" : "📜스크롤:OFF");
            btnAutoScroll.setTextColor(Color.parseColor(isAutoScroll ? "#4FC3F7" : "#AAAAAA"));
            if (isAutoScroll) scrollConsole.post(() -> scrollConsole.fullScroll(View.FOCUS_DOWN));
        });
        header.addView(btnAutoScroll);

        TextView btnKey = new TextView(this);
        btnKey.setText("🔑 키 설정");
        btnKey.setTextColor(Color.parseColor("#4FC3F7"));
        btnKey.setPadding(dp(10), dp(5), dp(10), dp(5));
        btnKey.setOnClickListener(v -> showKeySettingDialog());
        header.addView(btnKey);

        androidx.appcompat.widget.AppCompatButton btnClose =
                new androidx.appcompat.widget.AppCompatButton(this);
        btnClose.setText("X");
        btnClose.setTextColor(Color.parseColor("#FF6666"));
        btnClose.setTextSize(24f);
        btnClose.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btnClose.setGravity(android.view.Gravity.CENTER);
        btnClose.setPadding(0, 0, 0, 0);
        btnClose.setMinWidth(0);
        btnClose.setMinHeight(0);
        btnClose.setIncludeFontPadding(false);
        btnClose.setContentDescription("SSH 터미널 닫기");
        btnClose.setTooltipText("SSH 터미널 닫기");

        GradientDrawable closeBackground = new GradientDrawable();
        closeBackground.setColor(Color.parseColor("#261616"));
        closeBackground.setStroke(dp(1), Color.parseColor("#884444"));
        closeBackground.setCornerRadius(dp(10));
        ViewCompat.setBackgroundTintList(btnClose, null);
        btnClose.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.parseColor("#55FF6666")),
                closeBackground, null));

        LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(dp(52), dp(52));
        closeParams.setMarginStart(dp(8));
        btnClose.setOnClickListener(v -> finish());
        header.addView(btnClose, closeParams);

        root.addView(header);
        root.addView(vSpace(10));

        scrollConsole = new ScrollView(this);
        GradientDrawable bgConsole = new GradientDrawable();
        bgConsole.setColor(Color.parseColor("#111111"));
        bgConsole.setStroke(dp(1), Color.parseColor("#333333"));
        bgConsole.setCornerRadius(dp(8));
        scrollConsole.setBackground(bgConsole);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f);
        scrollConsole.setLayoutParams(scrollParams);
        scrollConsole.setPadding(dp(10), dp(10), dp(10), dp(10));

        tvConsole = new TextView(this);
        tvConsole.setTextColor(Color.parseColor("#DDDDDD"));
        tvConsole.setTextSize(12f);
        tvConsole.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvConsole.setText("", TextView.BufferType.EDITABLE);
        scrollConsole.addView(tvConsole);
        root.addView(scrollConsole);
        root.addView(vSpace(10));
        reconnectButton = makeReconnectButton();
        root.addView(reconnectButton);

        inputLayout = new LinearLayout(this);
        inputLayout.setOrientation(LinearLayout.HORIZONTAL);
        inputLayout.setGravity(android.view.Gravity.CENTER_VERTICAL);

        etInput = new EditText(this);
        etInput.setHint("명령어를 입력하세요");
        etInput.setHintTextColor(Color.parseColor("#777777"));
        etInput.setTextColor(Color.parseColor("#FFFFFF"));
        etInput.setSingleLine(true);
        etInput.setPadding(dp(12), dp(12), dp(12), dp(12));

        // ★ 안드로이드 기본 키보드가 절대 나타나지 않도록 차단
        etInput.setShowSoftInputOnFocus(false);
        // ★ 가로모드(가로형 디스플레이)에서 전체화면 입력창 추출 방지 (필수 옵션 유지)
        etInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);

        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(Color.parseColor("#151515"));
        etBg.setStroke(dp(1), Color.parseColor("#444444"));
        etBg.setCornerRadius(dp(8));
        etInput.setBackground(etBg);

        // ★ 입력창 클릭 시 키보드 열기(동시에 매크로 숨기기)
        etInput.setOnClickListener(v -> toggleKeyboard(true));

        etInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                etBg.setStroke(dp(2), Color.parseColor("#00E676"));
                toggleKeyboard(true);
            } else {
                etBg.setStroke(dp(1), Color.parseColor("#444444"));
            }
        });

        LinearLayout.LayoutParams etParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        etParams.setMargins(0, 0, dp(10), 0);
        etInput.setLayoutParams(etParams);
        inputLayout.addView(etInput);

        btnToggleKb = new TextView(this);
        btnToggleKb.setText("⌨️");
        btnToggleKb.setTextColor(Color.parseColor("#AAAAAA"));
        btnToggleKb.setTextSize(20f);
        btnToggleKb.setGravity(android.view.Gravity.CENTER);
        btnToggleKb.setPadding(dp(24), 0, dp(24), 0);

        GradientDrawable kbBg = new GradientDrawable();
        kbBg.setColor(Color.parseColor("#151515"));
        kbBg.setStroke(dp(1), Color.parseColor("#444444"));
        kbBg.setCornerRadius(dp(8));
        btnToggleKb.setBackground(kbBg);

        LinearLayout.LayoutParams kbParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
        btnToggleKb.setLayoutParams(kbParams);

        btnToggleKb.setOnClickListener(v -> {
            boolean isKbVisible = customKeyboardLayout.getVisibility() == View.VISIBLE;
            toggleKeyboard(!isKbVisible);
        });
        inputLayout.addView(btnToggleKb);
        root.addView(inputLayout);
        root.addView(vSpace(15));

        macroHeader = new LinearLayout(this);
        macroHeader.setOrientation(LinearLayout.HORIZONTAL);
        macroHeader.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView macroTitle = new TextView(this);
        macroTitle.setText("매크로 (길게 눌러 편집)");
        macroTitle.setTextColor(Color.parseColor("#888888"));
        macroTitle.setTextSize(11f);
        macroTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f));
        macroHeader.addView(macroTitle);

        TextView btnExport = new TextView(this);
        btnExport.setText("↑내보내기");
        btnExport.setTextColor(Color.parseColor("#AAAAAA"));
        btnExport.setTextSize(12f);
        btnExport.setPadding(0, 0, dp(12), 0);
        btnExport.setOnClickListener(v -> exportMacros());
        macroHeader.addView(btnExport);

        TextView btnImport = new TextView(this);
        btnImport.setText("↓가져오기");
        btnImport.setTextColor(Color.parseColor("#AAAAAA"));
        btnImport.setTextSize(12f);
        btnImport.setPadding(0, 0, dp(12), 0);
        btnImport.setOnClickListener(v -> importMacros());
        macroHeader.addView(btnImport);

        TextView btnAddMacro = new TextView(this);
        btnAddMacro.setText("+ 추가");
        btnAddMacro.setTextColor(Color.parseColor("#4FC3F7"));
        btnAddMacro.setTextSize(13f);
        btnAddMacro.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btnAddMacro.setOnClickListener(v -> showMacroDialog(-1));
        macroHeader.addView(btnAddMacro);

        root.addView(macroHeader);
        root.addView(vSpace(8));

        macroScroll = new HorizontalScrollView(this);
        macroScroll.setScrollbarFadingEnabled(false);
        macroContainer = new LinearLayout(this);
        macroContainer.setOrientation(LinearLayout.HORIZONTAL);
        macroScroll.addView(macroContainer);
        root.addView(macroScroll);

        customKeyboardLayout = createCustomKeyboard();
        root.addView(customKeyboardLayout);

        refreshMacroUI();
        setContentView(root);
    }

    private TextView makeReconnectButton() {
        TextView reconnectButton = new TextView(this);
        reconnectButton.setVisibility(View.GONE);
        reconnectButton.setText("↻ 재접속");
        reconnectButton.setTextColor(Color.parseColor("#FFCA28"));
        reconnectButton.setTextSize(20f);
        reconnectButton.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        reconnectButton.setGravity(android.view.Gravity.CENTER);
        reconnectButton.setPadding(dp(28), dp(16), dp(28), dp(16));
        reconnectButton.setContentDescription("SSH 재접속");

        GradientDrawable reconnectBackground = new GradientDrawable();
        reconnectBackground.setColor(Color.parseColor("#DD1A1A1A"));
        reconnectBackground.setStroke(dp(2), Color.parseColor("#FFCA28"));
        reconnectBackground.setCornerRadius(dp(12));
        reconnectButton.setBackground(reconnectBackground);
        reconnectButton.setOnClickListener(v -> reconnectSSH());

        return reconnectButton;
    }

    private void toggleKeyboard(boolean show) {
        if (show) {
            customKeyboardLayout.setVisibility(View.VISIBLE);
            macroHeader.setVisibility(View.GONE);
            macroScroll.setVisibility(View.GONE);

            GradientDrawable bg = (GradientDrawable) btnToggleKb.getBackground();
            bg.setColor(Color.parseColor("#00E676"));
            btnToggleKb.setTextColor(Color.parseColor("#000000"));

            if (isAutoScroll) scrollConsole.post(() -> scrollConsole.fullScroll(View.FOCUS_DOWN));
        } else {
            customKeyboardLayout.setVisibility(View.GONE);
            macroHeader.setVisibility(View.VISIBLE);
            macroScroll.setVisibility(View.VISIBLE);

            GradientDrawable bg = (GradientDrawable) btnToggleKb.getBackground();
            bg.setColor(Color.parseColor("#151515"));
            btnToggleKb.setTextColor(Color.parseColor("#AAAAAA"));
        }
    }

    private LinearLayout createCustomKeyboard() {
        return createCustomKeyboard(false);
    }

    private LinearLayout createCustomKeyboard(boolean isMacroKeyboard) {
        LinearLayout kb = new LinearLayout(this);
        kb.setOrientation(LinearLayout.VERTICAL);
        kb.setBackgroundColor(Color.parseColor("#050505"));
        kb.setPadding(0, dp(isMacroKeyboard ? 6 : 8), 0, 0);
        kb.setVisibility(isMacroKeyboard ? View.VISIBLE : View.GONE);
        kb.setTag(keyboardMode);
        renderKeyboard(kb, isMacroKeyboard);
        return kb;
    }

    private void renderKeyboard(LinearLayout keyboard, boolean isMacroKeyboard) {
        keyboard.removeAllViews();

        for (String[] row : getCurrentKeyboardLayout(keyboard)) {
            LinearLayout rowLayout = new LinearLayout(this);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            rowLayout.setGravity(android.view.Gravity.CENTER);

            float rowWeight = 0f;
            for (String key : row) rowWeight += getKeyWeight(key);
            float sideSpacerWeight = Math.max(0f, KEYBOARD_COLUMN_COUNT - rowWeight) / 2f;
            addKeyboardSpacer(rowLayout, sideSpacerWeight);

            for (String key : row) {
                TextView btn = new TextView(this);
                btn.setTag(key);
                btn.setText(getKeyLabel(key));
                boolean isActiveShift = SHIFT_ACTIVE_KEY.equals(key);
                boolean isEnterKey = ENTER_KEY.equals(key);
                boolean isLargeSpecialKey = BACKSPACE_KEY.equals(key)
                        || SPACE_KEY.equals(key)
                        || ENTER_KEY.equals(key)
                        || SHIFT_INACTIVE_KEY.equals(key)
                        || SHIFT_ACTIVE_KEY.equals(key);
                btn.setTextColor(isActiveShift || isEnterKey ? Color.BLACK : Color.WHITE);
                btn.setTextSize(isLargeSpecialKey ? KEYBOARD_ICON_SIZE_SP : KEYBOARD_TEXT_SIZE_SP);
                btn.setTypeface(android.graphics.Typeface.DEFAULT,
                        isLargeSpecialKey ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                btn.setContentDescription(getKeyContentDescription(key));
                btn.setGravity(android.view.Gravity.CENTER);
                btn.setIncludeFontPadding(false);
                btn.setPadding(0, 0, 0, 0);

                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.parseColor(isEnterKey
                        ? "#00E676"
                        : isActiveShift ? "#4FC3F7" : "#222222"));
                bg.setCornerRadius(dp(5));
                bg.setStroke(dp(1), Color.parseColor(isEnterKey ? "#69F0AE" : "#444444"));
                btn.setBackground(bg);

                float keyWeight = getKeyWeight(key);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        0, dp(KEYBOARD_KEY_HEIGHT_DP), keyWeight);
                params.setMargins(dp(KEYBOARD_KEY_GAP_DP / 2), dp(KEYBOARD_KEY_GAP_DP),
                        dp(KEYBOARD_KEY_GAP_DP / 2), dp(KEYBOARD_KEY_GAP_DP));
                btn.setLayoutParams(params);

                btn.setOnClickListener(v -> {
                    EditText target = isMacroKeyboard ? macroKeyboardTarget : etInput;
                    if (target == null || !target.isEnabled()) return;

                    int start = Math.max(0, target.getSelectionStart());
                    int end = Math.max(0, target.getSelectionEnd());
                    if (start > end) {
                        int temporary = start;
                        start = end;
                        end = temporary;
                    }

                    switch (key) {
                        case BACKSPACE_KEY -> {
                            if (start != end) {
                                target.getText().delete(start, end);
                            } else if (start > 0) {
                                target.getText().delete(start - 1, start);
                            }
                        }
                        case ENTER_KEY -> {
                            if (isMacroKeyboard) {
                                if (target == macroLabelInput && macroCommandInput != null) {
                                    macroCommandInput.requestFocus();
                                } else {
                                    replaceSelection(target, start, end, "\n");
                                }
                            } else {
                                sendCommand(etInput.getText().toString() + "\n");
                            }
                        }
                        case SPACE_KEY -> replaceSelection(target, start, end, " ");
                        case SHIFT_INACTIVE_KEY -> switchKeyboardMode(KeyboardMode.UPPERCASE, keyboard, isMacroKeyboard);
                        case SHIFT_ACTIVE_KEY -> switchKeyboardMode(KeyboardMode.LOWERCASE, keyboard, isMacroKeyboard);
                        case NUMERIC_KEY -> switchKeyboardMode(KeyboardMode.NUMBERS, keyboard, isMacroKeyboard);
                        case SYMBOL_KEY -> switchKeyboardMode(KeyboardMode.SPECIALS, keyboard, isMacroKeyboard);
                        case ABC_KEY -> switchKeyboardMode(KeyboardMode.LOWERCASE, keyboard, isMacroKeyboard);
                        default -> replaceSelection(target, start, end, key);
                    }
                });
                rowLayout.addView(btn);
            }
            addKeyboardSpacer(rowLayout, sideSpacerWeight);
            keyboard.addView(rowLayout);
        }
    }

    private void addKeyboardSpacer(LinearLayout row, float weight) {
        if (weight <= 0f) return;
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, weight));
        row.addView(spacer);
    }

    private void replaceSelection(EditText target, int start, int end, String value) {
        target.getText().replace(start, end, value);
    }

    private String[][] getCurrentKeyboardLayout(LinearLayout keyboard) {
        KeyboardMode mode = keyboard.getTag() instanceof KeyboardMode
                ? (KeyboardMode) keyboard.getTag()
                : KeyboardMode.LOWERCASE;
        return switch (mode) {
            case LOWERCASE -> LOWERCASE_KEYBOARD;
            case UPPERCASE -> UPPERCASE_KEYBOARD;
            case NUMBERS -> NUMBER_KEYBOARD;
            case SPECIALS -> SPECIAL_KEYBOARD;
        };
    }

    private void switchKeyboardMode(
            KeyboardMode mode, LinearLayout keyboard, boolean isMacroKeyboard) {
        keyboard.setTag(mode);
        if (!isMacroKeyboard) keyboardMode = mode;
        renderKeyboard(keyboard, isMacroKeyboard);
    }

    private String getKeyLabel(String key) {
        return switch (key) {
            case SHIFT_INACTIVE_KEY, SHIFT_ACTIVE_KEY -> "⇧";
            case BACKSPACE_KEY -> "⌫";
            case NUMERIC_KEY -> "123";
            case SYMBOL_KEY -> "#+=";
            case ABC_KEY -> "ABC";
            case SPACE_KEY -> "␣";
            case ENTER_KEY -> "↵";
            default -> key;
        };
    }

    private String getKeyContentDescription(String key) {
        return switch (key) {
            case SHIFT_INACTIVE_KEY, SHIFT_ACTIVE_KEY -> "시프트";
            case BACKSPACE_KEY -> "백스페이스";
            case SPACE_KEY -> "스페이스";
            case ENTER_KEY -> "엔터";
            default -> getKeyLabel(key);
        };
    }

    private float getKeyWeight(String key) {
        return switch (key) {
            case SPACE_KEY -> 2.5f;
            case ENTER_KEY, SHIFT_INACTIVE_KEY, SHIFT_ACTIVE_KEY,
                    BACKSPACE_KEY, NUMERIC_KEY, SYMBOL_KEY, ABC_KEY -> 1.5f;
            default -> 1.0f;
        };
    }

    private void updateConnectionStatus(String status) {
        runOnUiThread(() -> {
            if (destroyed || tvStatusIcon == null) return;
            switch (status) {
                case "CONNECTING":
                    isSshConnected = false;
                    tvStatusIcon.setText("🟡");
                    reconnectButton.setVisibility(View.GONE);
                    break;
                case "CONNECTED":
                    isSshConnected = true;
                    tvStatusIcon.setText("🟢");
                    reconnectButton.setVisibility(View.GONE);
                    break;
                case "DISCONNECTED":
                    isSshConnected = false;
                    setTmuxMode(false);
                    tvStatusIcon.setText("🔴");
                    reconnectButton.setVisibility(View.VISIBLE);
                    break;
            }
            updateMacroAvailability();
        });
    }

    private void updateMacroAvailability() {
        if (macroContainer == null) return;
        for (int i = 0; i < macroContainer.getChildCount(); i++) {
            View child = macroContainer.getChildAt(i);
            child.setEnabled(isSshConnected);
            if (child instanceof TextView) child.setAlpha(isSshConnected ? 1.0f : 0.4f);
        }
    }

    private void updateModeUI() {
        if (isTmuxMode) {
            tvTitle.setText("COMMA SSH ❯ TMUX 모드");
            tvTitle.setTextColor(Color.parseColor("#FFCA28"));

            if (inputLayout != null) inputLayout.setVisibility(View.GONE);
            if (customKeyboardLayout != null) customKeyboardLayout.setVisibility(View.GONE);

            if (macroHeader != null) macroHeader.setVisibility(View.VISIBLE);
            if (macroScroll != null) macroScroll.setVisibility(View.VISIBLE);
        } else {
            tvTitle.setText("COMMA SSH ❯ " + targetIp);
            tvTitle.setTextColor(Color.parseColor("#00E676"));

            if (inputLayout != null) inputLayout.setVisibility(View.VISIBLE);
            if (customKeyboardLayout != null && customKeyboardLayout.getVisibility() == View.VISIBLE) {
                if (macroHeader != null) macroHeader.setVisibility(View.GONE);
                if (macroScroll != null) macroScroll.setVisibility(View.GONE);
            } else {
                if (macroHeader != null) macroHeader.setVisibility(View.VISIBLE);
                if (macroScroll != null) macroScroll.setVisibility(View.VISIBLE);
            }
        }
        refreshMacroUI();
    }

    // Called on the UI thread so the title, input and macros change together.
    private void setTmuxMode(boolean enabled) {
        if (isTmuxMode == enabled) return;
        isTmuxMode = enabled;
        updateModeUI();
    }

    private void showKeySettingDialog() {
        boolean useCustom = getSharedPreferences(PREF_NAME, MODE_PRIVATE).getBoolean(KEY_USE_CUSTOM_KEY, false);
        String currentStatus = useCustom ? "[사용자 키 사용 중]" : "[기본 키 사용 중]";

        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle("SSH 개인키 설정");
        builder.setMessage(currentStatus + "\n\n새로운 개인 키를 기기에서 불러오시겠습니까?");

        builder.setPositiveButton("새 키 가져오기", (dialog, which) -> {
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.setType("*/*");
            keyPickerLauncher.launch(intent);
        });

        builder.setNegativeButton("기본 키로 초기화", (dialog, which) -> {
            keySelectionGeneration++;
            if (!clearDefaultKeyCache()) {
                Toast.makeText(this, "저장된 기본 키를 삭제하지 못했습니다.", Toast.LENGTH_SHORT).show();
                return;
            }
            getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit().putBoolean(KEY_USE_CUSTOM_KEY, false).apply();
            Toast.makeText(this, "APK에 내장된 기본 키를 복원합니다.", Toast.LENGTH_SHORT).show();
            reconnectSSH();
        });

        builder.setNeutralButton("취소", null);
        builder.show();
    }

    private void importCustomKey(Uri uri, int selection) {
        Path staged = null;
        try {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("선택한 파일을 열 수 없습니다.");
                staged = SshKeyFile.stage(input, getCacheDir().toPath());
            }
            Path validated = staged;
            runOnUiThread(() -> {
                try {
                    if (destroyed || isFinishing() || selection != keySelectionGeneration) return;
                    SshKeyFile.install(validated, new File(getFilesDir(), CUSTOM_KEY_FILE_NAME).toPath());
                    getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit().putBoolean(KEY_USE_CUSTOM_KEY, true).apply();
                    Toast.makeText(this, "사용자 키 등록 완료! 다시 접속합니다.", Toast.LENGTH_SHORT).show();
                    reconnectSSH();
                } catch (IOException e) {
                    Toast.makeText(this, "키 저장 실패: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                } finally {
                    discardStagedKey(validated);
                }
            });
        } catch (Exception e) {
            if (staged != null) discardStagedKey(staged);
            runOnUiThread(() -> {
                if (!destroyed && !isFinishing() && selection == keySelectionGeneration) {
                    Toast.makeText(this, "키 등록 실패: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private static void discardStagedKey(Path staged) {
        try {
            Files.deleteIfExists(staged);
        } catch (IOException failure) {
            Log.w(TAG, "Could not remove staged SSH key", failure);
        }
    }

    private void reconnectSSH() {
        updateConnectionStatus("DISCONNECTED");
        disconnectCurrentConnection();

        tvConsole.setText("");
        resetAnsiState();
        ansiLeftover = "";
        isTmuxMode = false;
        runOnUiThread(this::updateModeUI);

        connectSSH();
    }

    private void loadMacros() {
        SharedPreferences prefs = getSharedPreferences(PREF_MACROS, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY_MACROS_JSON, null);
        try {
            List<MacroItem> restored = SshMacroFile.readStored(json);
            boolean migrated = SshMacroFile.migrateLegacyCommands(restored);
            macroList.clear();
            macroList.addAll(restored);
            if (json == null || migrated) saveMacros();
        } catch (IOException | IllegalStateException e) {
            Log.e(TAG, "Could not read saved macros", e);
        }
    }

    private void saveMacros() {
        macroRevision++;
        try {
            String jsonString = new Gson().toJson(macroList);
            SharedPreferences prefs = getSharedPreferences(PREF_MACROS, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_MACROS_JSON, jsonString).apply();
        } catch (Exception e) {
            Log.e(TAG, "Gson Create Error", e);
        }
    }

    private void exportMacros() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "comma_macros.json");
        macroExportLauncher.launch(intent);
    }

    private void importMacros() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        macroImportLauncher.launch(intent);
    }

    private void importMacros(Uri uri, int revision) {
        try {
            InputStream input = getContentResolver().openInputStream(uri);
            if (input == null) throw new IOException("선택한 파일을 열 수 없습니다.");
            List<MacroItem> imported = SshMacroFile.read(input);
            SshMacroFile.migrateLegacyCommands(imported);
            String json = new Gson().toJson(imported);
            runOnUiThread(() -> {
                if (destroyed || isFinishing() || revision != macroRevision) return;
                getSharedPreferences(PREF_MACROS, MODE_PRIVATE).edit().putString(KEY_MACROS_JSON, json).apply();
                macroList.clear();
                macroList.addAll(imported);
                refreshMacroUI();
                Toast.makeText(this, "매크로 가져오기 완료!", Toast.LENGTH_SHORT).show();
            });
        } catch (Exception e) {
            runOnUiThread(() -> {
                if (!destroyed && !isFinishing() && revision == macroRevision) {
                    Toast.makeText(this, "매크로 가져오기 실패. JSON 파일을 확인하세요.", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private void refreshMacroUI() {
        macroContainer.removeAllViews();
        for (int i = 0; i < macroList.size(); i++) {
            MacroItem item = macroList.get(i);

            boolean isTmuxSpecialMacro = isTmuxControlCommand(item.command);

            if (isTmuxMode) {
                if (!isTmuxSpecialMacro) continue;
            } else {
                if (isTmuxSpecialMacro) continue;
            }

            TextView btn = makeDynamicMacroBtn(item, i);
            macroContainer.addView(btn);
            macroContainer.addView(hSpace(8));
        }
        updateMacroAvailability();
    }

    private TextView makeDynamicMacroBtn(MacroItem item, int position) {
        TextView btn = new TextView(this);
        btn.setText(item.label);
        btn.setTextColor(Color.parseColor("#DDDDDD"));
        btn.setTextSize(13f);
        btn.setPadding(dp(16), dp(10), dp(16), dp(10));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#2A2A2A"));

        if (isTmuxMode) {
            bg.setStroke(dp(1), Color.parseColor("#806600"));
        } else {
            bg.setStroke(dp(1), Color.parseColor("#444444"));
        }

        bg.setCornerRadius(dp(8));
        btn.setBackground(bg);

        btn.setOnClickListener(v -> {
            if (item.isByte) {
                try {
                    byte b = Byte.parseByte(item.command);
                    sendCommand(new byte[]{b});
                } catch (Exception ignored) {}
            } else {
                sendCommand(item.command);
            }
        });

        btn.setOnLongClickListener(v -> {
            showMacroDialog(position);
            return true;
        });

        return btn;
    }

    private AlertDialog.Builder createMacroDialogBuilder(int position, boolean isEdit, EditText etLabel, EditText etCommand, LinearLayout layout) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);

        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(16), dp(6), dp(16), dp(8));

        etLabel.setHint("버튼 이름 (예: Reboot)");
        etLabel.setTextColor(Color.WHITE);
        etLabel.setSingleLine(true);
        configureForBuiltInKeyboard(etLabel);
        layout.addView(etLabel);

        etCommand.setHint("명령어 (예: sudo reboot)");
        etCommand.setTextColor(Color.WHITE);
        etCommand.setSingleLine(false);
        etCommand.setMaxLines(3);
        configureForBuiltInKeyboard(etCommand);
        layout.addView(etCommand);

        View.OnFocusChangeListener macroFocusListener = (view, hasFocus) -> {
            if (hasFocus) macroKeyboardTarget = (EditText) view;
        };
        etLabel.setOnFocusChangeListener(macroFocusListener);
        etCommand.setOnFocusChangeListener(macroFocusListener);

        if (isEdit) {
            MacroItem item = macroList.get(position);
            etLabel.setText(item.label);
            String displayCmd = item.command.endsWith("\n")
                    ? item.command.substring(0, item.command.length() - 1)
                    : item.command;
            if (item.isByte && item.command.equals("3")) displayCmd = "Ctrl+C (특수)";
            etCommand.setText(displayCmd);
            if (item.isByte) etCommand.setEnabled(false);
        }

        builder.setView(layout);
        return builder;
    }

    private void configureForBuiltInKeyboard(EditText input) {
        input.setShowSoftInputOnFocus(false);
        input.setImeOptions(input.getImeOptions()
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
    }

    private void hideSystemKeyboard(View view) {
        InputMethodManager inputMethodManager =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (inputMethodManager != null) {
            inputMethodManager.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    private LinearLayout createOrderLayout(final int position, final AlertDialog dialog) {
        LinearLayout orderLayout = new LinearLayout(this);
        orderLayout.setOrientation(LinearLayout.HORIZONTAL);
        orderLayout.setPadding(0, dp(15), 0, dp(5));

        if (position > 0) {
            TextView btnUp = new TextView(this);
            btnUp.setText("▲ 순서 앞으로");
            btnUp.setTextColor(Color.parseColor("#4FC3F7"));
            btnUp.setPadding(0, dp(10), dp(20), dp(10));
            btnUp.setOnClickListener(v -> {
                Collections.swap(macroList, position, position - 1);
                saveMacros();
                refreshMacroUI();
                dialog.dismiss();
            });
            orderLayout.addView(btnUp);
        }

        if (position < macroList.size() - 1) {
            TextView btnDown = new TextView(this);
            btnDown.setText("▼ 순서 뒤로");
            btnDown.setTextColor(Color.parseColor("#4FC3F7"));
            btnDown.setPadding(0, dp(10), dp(20), dp(10));
            btnDown.setOnClickListener(v -> {
                Collections.swap(macroList, position, position + 1);
                saveMacros();
                refreshMacroUI();
                dialog.dismiss();
            });
            orderLayout.addView(btnDown);
        }
        return orderLayout;
    }

    private TextView createMacroDialogAction(String text, int color) {
        TextView action = new TextView(this);
        action.setText(text);
        action.setTextColor(color);
        action.setTextSize(14f);
        action.setGravity(android.view.Gravity.CENTER);
        action.setPadding(dp(10), dp(8), dp(10), dp(8));
        return action;
    }

    private void showMacroDialog(final int position) {
        macroRevision++;
        boolean isEdit = (position >= 0);
        LinearLayout layout = new LinearLayout(this);
        final EditText etLabel = new EditText(this);
        final EditText etCommand = new EditText(this);

        macroLabelInput = etLabel;
        macroCommandInput = etCommand;
        AlertDialog.Builder builder = createMacroDialogBuilder(position, isEdit, etLabel, etCommand, layout);
        macroKeyboardTarget = etLabel;

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(isEdit ? "명령어 편집" : "새 명령어 추가");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18f);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(title);

        TextView deleteAction = null;
        if (isEdit) {
            deleteAction = createMacroDialogAction("삭제", Color.parseColor("#FF8A80"));
            header.addView(deleteAction);
        }

        TextView cancelAction = createMacroDialogAction("취소", Color.parseColor("#BDBDBD"));
        TextView saveAction = createMacroDialogAction("저장", Color.parseColor("#4FC3F7"));
        header.addView(cancelAction);
        header.addView(saveAction);
        layout.addView(header, 0);

        layout.addView(createCustomKeyboard(true));
        final AlertDialog dialog = builder.create();

        cancelAction.setOnClickListener(v -> dialog.cancel());

        if (deleteAction != null) {
            deleteAction.setOnClickListener(v -> {
                macroList.remove(position);
                saveMacros();
                refreshMacroUI();
                dialog.dismiss();
            });
        }

        saveAction.setOnClickListener(v -> {
            String label = etLabel.getText().toString().trim();
            String cmd = etCommand.getText().toString().trim();

            if (label.isEmpty() || cmd.isEmpty() && (!isEdit || !macroList.get(position).isByte)) {
                Toast.makeText(this, "이름과 명령어를 모두 입력하세요.", Toast.LENGTH_SHORT).show();
                return;
            }

            if (!isEdit || !macroList.get(position).isByte) {
                if (!cmd.equals("`x") && !cmd.equals("`d") && !cmd.endsWith("\n")) {
                    cmd += "\n";
                }
            } else {
                cmd = macroList.get(position).command;
            }

            MacroItem previous = isEdit ? macroList.get(position) : null;
            String limitError = SshMacroFile.editLimitError(macroList.size(), previous, label, cmd);
            if (limitError != null) {
                Toast.makeText(this, limitError, Toast.LENGTH_SHORT).show();
                return;
            }

            if (isEdit) {
                previous.label = label;
                previous.command = cmd;
            } else {
                macroList.add(new MacroItem(label, cmd, false));
            }

            saveMacros();
            refreshMacroUI();
            dialog.dismiss();
        });

        if (isEdit) {
            layout.addView(createOrderLayout(position, dialog));
        }

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            dialog.getWindow().setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        etLabel.requestFocus();
        etLabel.setSelection(etLabel.getText().length());
        hideSystemKeyboard(etLabel);
        dialog.setOnDismissListener(ignored -> {
            if (macroKeyboardTarget == etLabel || macroKeyboardTarget == etCommand) {
                macroKeyboardTarget = null;
            }
            if (macroLabelInput == etLabel) macroLabelInput = null;
            if (macroCommandInput == etCommand) macroCommandInput = null;
        });
    }

    private void connectSSH() {
        if (!LocalNetworkPermission.isGranted(this)) {
            updateConnectionStatus("DISCONNECTED");
            printConsole(getString(R.string.local_network_permission_message) + "\n");
            return;
        }
        final int generation = connectionGeneration.incrementAndGet();
        updateConnectionStatus("CONNECTING");
        printConsole("SSH 키 준비 중...\n");
        connectionExecutor.execute(() -> runSshConnection(generation));
    }

    private void runSshConnection(int generation) {
        Session newSession = null;
        ChannelShell newChannel = null;
        try {
            if (!isConnectionActive(generation)) return;
            File customKeyFile = new File(getFilesDir(), CUSTOM_KEY_FILE_NAME);
            File defaultKeyFile = new File(getFilesDir(), DEFAULT_KEY_FILE_NAME);
            File targetKeyFile;

            boolean useCustomKey = getSharedPreferences(PREF_NAME, MODE_PRIVATE)
                    .getBoolean(KEY_USE_CUSTOM_KEY, false);

            if (useCustomKey) {
                if (!customKeyFile.isFile()) throw new IOException("등록된 사용자 키가 없습니다. 키 설정에서 다시 선택하세요.");
                printConsole("사용자 개인 키를 불러옵니다.\n");
                targetKeyFile = customKeyFile;
                SshKeyFile.validate(targetKeyFile.toPath());
            } else {
                if (!prepareDefaultKey(defaultKeyFile, generation)) return;
                targetKeyFile = defaultKeyFile;
            }

            if (!isConnectionActive(generation)) return;

            JSch jsch = new JSch();
            jsch.addIdentity(targetKeyFile.getAbsolutePath());

            printConsole("Connecting to " + targetIp + "...\n");

            newSession = jsch.getSession("comma", targetIp, 22);
            newSession.setConfig("StrictHostKeyChecking", "yes");
            SharedPreferences knownHosts = getSharedPreferences("SshKnownHosts", MODE_PRIVATE);
            String savedKey = knownHosts.getString(targetIp, null);
            if (savedKey != null) {
                HostKey trusted = new HostKey(targetIp, Base64.getDecoder().decode(savedKey));
                jsch.getHostKeyRepository().add(trusted, null);
            }
            newSession.setServerAliveInterval(5000);
            newSession.setServerAliveCountMax(3);
            if (!assignSession(generation, newSession)) return;
            try {
                newSession.connect(10000);
            } catch (JSchUnknownHostKeyException | JSchChangedHostKeyException e) {
                HostKey presented = newSession.getHostKey();
                if (presented == null) throw e;
                String fingerprint = presented.getFingerPrint(jsch);
                runOnUiThread(() -> confirmHostKey(generation, knownHosts, savedKey, presented, fingerprint));
                return;
            }

            newChannel = (ChannelShell) newSession.openChannel("shell");
            newChannel.setPtyType("xterm-256color");

            InputStream input = newChannel.getInputStream();
            OutputStream output = newChannel.getOutputStream();
            if (!assignChannel(generation, newChannel)) return;
            newChannel.connect(10000);
            if (!assignOutput(generation, newChannel, output)) return;

            updateConnectionStatus("CONNECTED");
            printConsole("\n✅ 접속 성공! 쉘(Shell) 터미널을 시작합니다.\n\n");

            try (InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                char[] buffer = new char[1024];
                int length;
                while (isConnectionActive(generation)
                        && (length = reader.read(buffer)) != -1) {
                    printConsole(new String(buffer, 0, length));
                }
            }

            if (isConnectionActive(generation)) {
                updateConnectionStatus("DISCONNECTED");
                printConsole("\n\u001B[31m[서버와의 연결이 종료되었습니다.]\u001B[0m\n");
            }
        } catch (Exception e) {
            if (isConnectionActive(generation)) {
                updateConnectionStatus("DISCONNECTED");
                printConsole("""
                        
                        \u001B[31m❌ [접속 실패 / 끊김]\u001B[0m
                        """ + e.getMessage() + """
                        
                        
                        우측 상단의 [🔑 키 설정] 또는 네트워크 상태를 확인해주세요.
                        """);
            }
        } finally {
            if (newChannel != null) newChannel.disconnect();
            if (newSession != null) newSession.disconnect();
            clearConnectionReferences(newSession, newChannel);
        }
    }

    private void confirmHostKey(int generation, SharedPreferences knownHosts, String savedKey,
                                HostKey presented, String fingerprint) {
        if (!isConnectionActive(generation) || isFinishing()) return;
        String message = savedKey == null
                ? "이 기기의 SSH 호스트 키 지문을 확인하세요."
                : "이 주소의 SSH 호스트 키가 변경되었습니다. 기기에서 새 지문을 확인한 뒤 저장하세요.";
        hostKeyDialog = new AlertDialog.Builder(this)
                .setTitle("SSH 기기 확인")
                .setMessage(message + "\n\n" + targetIp + "\n" + presented.getType() + " " + fingerprint)
                .setPositiveButton("확인 후 연결", (dialog, which) -> {
                    if (!isConnectionActive(generation)) return;
                    knownHosts.edit().putString(targetIp, presented.getKey()).apply();
                    connectSSH();
                })
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    private boolean isTmuxControlCommand(String command) {
        return SshMacroFile.TMUX_DETACH_COMMAND.equals(command)
                || SshMacroFile.TMUX_CLOSE_LEGACY_COMMAND.equals(command)
                || SshMacroFile.TMUX_CLOSE_COMMAND.equals(command);
    }

    private synchronized boolean assignSession(int generation, Session newSession) {
        if (!isConnectionActive(generation)) return false;
        session = newSession;
        return true;
    }

    private synchronized boolean assignChannel(int generation, ChannelShell newChannel) {
        if (!isConnectionActive(generation)) return false;
        channel = newChannel;
        return true;
    }

    private synchronized boolean assignOutput(
            int generation, ChannelShell expectedChannel, OutputStream output) {
        if (!isConnectionActive(generation) || channel != expectedChannel) return false;
        outStream = output;
        return true;
    }

    private synchronized void clearConnectionReferences(
            Session oldSession, ChannelShell oldChannel) {
        if (channel == oldChannel) {
            channel = null;
            outStream = null;
        }
        if (session == oldSession) session = null;
    }

    private boolean isConnectionActive(int generation) {
        return !destroyed && connectionGeneration.get() == generation;
    }

    private synchronized void disconnectCurrentConnection() {
        connectionGeneration.incrementAndGet();
        outStream = null;
        ChannelShell oldChannel = channel;
        Session oldSession = session;
        channel = null;
        session = null;
        if (oldChannel != null) oldChannel.disconnect();
        if (oldSession != null) oldSession.disconnect();
    }

    private boolean prepareDefaultKey(File defaultKeyFile, int generation) throws Exception {
        if (defaultKeyFile.isFile()) {
            try {
                SshKeyFile.validate(defaultKeyFile.toPath());
                printConsole("저장된 기본 키를 사용합니다.\n");
                return true;
            } catch (Exception invalidCache) {
                Log.w(TAG, "Cached default key is invalid; restoring the embedded key", invalidCache);
                printConsole("저장된 기본 키가 손상되어 APK 내장 키로 복원합니다.\n");
            }
        } else {
            printConsole("저장된 기본 키가 없어 APK 내장 키를 준비합니다.\n");
        }

        if (!isConnectionActive(generation)) return false;

        Path staged = null;
        try {
            printConsole("APK 내장 기본 키 준비 중...\n");
            try (InputStream input = getAssets().open(DEFAULT_KEY_ASSET_NAME)) {
                staged = SshKeyFile.stage(input, getCacheDir().toPath());
            }
            if (!isConnectionActive(generation)) return false;
            SshKeyFile.install(staged, defaultKeyFile.toPath());
            printConsole("APK 내장 기본 키 저장 완료.\n");
            return true;
        } finally {
            if (staged != null) discardStagedKey(staged);
        }
    }

    private boolean clearDefaultKeyCache() {
        File defaultKeyFile = new File(getFilesDir(), DEFAULT_KEY_FILE_NAME);
        File stagingFile = new File(getFilesDir(), DEFAULT_KEY_STAGING_FILE_NAME);
        boolean defaultDeleted = !defaultKeyFile.exists() || defaultKeyFile.delete();
        boolean stagingDeleted = !stagingFile.exists() || stagingFile.delete();
        return defaultDeleted && stagingDeleted;
    }

    private void sendCommand(String cmd) {
        OutputStream stream = outStream;
        int generation = connectionGeneration.get();
        if (stream != null && isConnectionActive(generation)) {
            commandExecutor.execute(() -> {
                try {
                    if (!isConnectionActive(generation) || outStream != stream) return;
                    stream.write(cmd.getBytes(StandardCharsets.UTF_8));
                    stream.flush();
                    runOnUiThread(() -> {
                        if (!destroyed) etInput.setText("");
                    });
                } catch (Exception e) {
                    Log.e(TAG, "Send command error", e);
                    if (isConnectionActive(generation)) updateConnectionStatus("DISCONNECTED");
                }
            });
        } else {
            updateConnectionStatus("DISCONNECTED");
        }
    }

    private void pollTmuxState() {
        TmuxStateRequest request = tmuxStateRequest;
        boolean pending = false;
        try {
            if (request == null) {
                int generation = connectionGeneration.get();
                Session currentSession = session;
                ChannelShell currentChannel = channel;
                if (!isSshConnected || !isConnectionActive(generation)
                        || currentSession == null || !currentSession.isConnected()
                        || currentChannel == null || !currentChannel.isConnected()) {
                    return;
                }

                ChannelExec inspectChannel = (ChannelExec) currentSession.openChannel("exec");
                request = new TmuxStateRequest(generation, currentSession, currentChannel, inspectChannel);
                inspectChannel.setCommand(TmuxStateProbe.COMMAND);
                request.input = inspectChannel.getInputStream();
                inspectChannel.connect(3000);
                request.deadline = android.os.SystemClock.elapsedRealtime() + 3000;
            }

            if (!isConnectionActive(request.generation) || !isSshConnected
                    || session != request.session || channel != request.shell
                    || !request.shell.isConnected()) {
                return;
            }

            int available;
            while ((available = request.input.available()) > 0) {
                int count = request.input.read(request.buffer, 0, Math.min(request.buffer.length, available));
                if (count < 0) break;
                request.snapshot.write(request.buffer, 0, count);
                if (request.snapshot.size() > 64 * 1024) return;
            }

            if (!request.inspectChannel.isClosed() || request.input.available() > 0) {
                // Resume on the next scheduled tick instead of sleeping in a polling loop.
                if (android.os.SystemClock.elapsedRealtime() < request.deadline) {
                    tmuxStateRequest = request;
                    pending = true;
                }
                return;
            }
            if (request.inspectChannel.getExitStatus() != 0) return;
            Boolean detected = TmuxStateProbe.parse(
                    new String(request.snapshot.toByteArray(), StandardCharsets.UTF_8));
            if (detected == null) return;
            TmuxStateRequest completed = request;
            runOnUiThread(() -> {
                if (isConnectionActive(completed.generation) && isSshConnected
                        && session == completed.session && channel == completed.shell
                        && completed.shell.isConnected()) {
                    setTmuxMode(detected);
                }
            });
        } catch (Exception e) {
            // A failed status probe must not interrupt commands or mark SSH disconnected.
            Log.d(TAG, "Unable to inspect terminal tmux state", e);
        } finally {
            if (!pending) {
                tmuxStateRequest = null;
                if (request != null) request.inspectChannel.disconnect();
            }
        }
    }

    private void sendCommand(byte[] cmd) {
        OutputStream stream = outStream;
        int generation = connectionGeneration.get();
        if (stream != null && isConnectionActive(generation)) {
            commandExecutor.execute(() -> {
                try {
                    if (!isConnectionActive(generation) || outStream != stream) return;
                    stream.write(cmd);
                    stream.flush();
                } catch (Exception e) {
                    Log.e(TAG, "Send byte command error", e);
                    if (isConnectionActive(generation)) updateConnectionStatus("DISCONNECTED");
                }
            });
        }
    }

    private void resetAnsiState() {
        currentTextColor = Color.parseColor("#DDDDDD");
        currentBgColor = Color.TRANSPARENT;
        currentIsBold = false;
    }

    private void applyAnsiCode(int code) {
        switch (code) {
            case 0: resetAnsiState(); break;
            case 1: currentIsBold = true; break;
            case 22: currentIsBold = false; break;

            case 30: currentTextColor = Color.parseColor("#808080"); break;
            case 31: case 91: currentTextColor = Color.parseColor("#FF5555"); break;
            case 32: case 92: currentTextColor = Color.parseColor("#55FF55"); break;
            case 33: case 93: currentTextColor = Color.parseColor("#FFFF55"); break;
            case 34: case 94: currentTextColor = Color.parseColor("#55AAFF"); break;
            case 35: case 95: currentTextColor = Color.parseColor("#FF55FF"); break;
            case 36: case 96: currentTextColor = Color.parseColor("#55FFFF"); break;
            case 37: case 97: currentTextColor = Color.parseColor("#FFFFFF"); break;
            case 39: currentTextColor = Color.parseColor("#DDDDDD"); break;

            case 90: currentTextColor = Color.parseColor("#555555"); break;

            case 40: currentBgColor = Color.parseColor("#000000"); break;
            case 41: currentBgColor = Color.parseColor("#AA0000"); break;
            case 42: currentBgColor = Color.parseColor("#00AA00"); break;
            case 43: currentBgColor = Color.parseColor("#AAAA00"); break;
            case 44: currentBgColor = Color.parseColor("#0000AA"); break;
            case 45: currentBgColor = Color.parseColor("#AA00AA"); break;
            case 46: currentBgColor = Color.parseColor("#00AAAA"); break;
            case 47: currentBgColor = Color.parseColor("#AAAAAA"); break;
            case 49: currentBgColor = Color.TRANSPARENT; break;
        }
    }

    private int get256Color(int index) {
        if (index >= 0 && index <= 15) {
            int[] std = {
                    0x000000, 0xCD0000, 0x00CD00, 0xCDCD00, 0x0000EE, 0xCD00CD, 0x00CDCD, 0xE5E5E5,
                    0x7F7F7F, 0xFF0000, 0x00FF00, 0xFFFF00, 0x5C5CFF, 0xFF00FF, 0x00FFFF, 0xFFFFFF
            };
            return 0xFF000000 | std[index];
        } else if (index >= 16 && index <= 231) {
            index -= 16;
            int r = (index / 36) > 0 ? 55 + (index / 36) * 40 : 0;
            int g = ((index % 36) / 6) > 0 ? 55 + ((index % 36) / 6) * 40 : 0;
            int b = (index % 6) > 0 ? 55 + (index % 6) * 40 : 0;
            return Color.rgb(r, g, b);
        } else if (index >= 232 && index <= 255) {
            int gray = 8 + (index - 232) * 10;
            return Color.rgb(gray, gray, gray);
        }
        return Color.parseColor("#DDDDDD");
    }

    private void appendSpannableChunk(SpannableStringBuilder ssb, String text) {
        if (text.isEmpty()) return;
        int start = ssb.length();
        ssb.append(text);

        ssb.setSpan(new ForegroundColorSpan(currentTextColor), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (currentBgColor != Color.TRANSPARENT) {
            ssb.setSpan(new BackgroundColorSpan(currentBgColor), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (currentIsBold) {
            ssb.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), start, ssb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private void printConsole(String text) {
        String combined = ansiLeftover + text;
        ansiLeftover = "";

        combined = combined.replace("\r\n", "\n");

        if (combined.endsWith("\r")) {
            ansiLeftover = "\r";
            combined = combined.substring(0, combined.length() - 1);
        }

        int lastEsc = combined.lastIndexOf('\u001B');
        if (lastEsc >= 0) {
            String afterEsc = combined.substring(lastEsc);
            boolean isComplete = false;

            if (afterEsc.length() > 1) {
                char type = afterEsc.charAt(1);
                if (type == '[') {
                    for (int i = 2; i < afterEsc.length(); i++) {
                        if (Character.isLetter(afterEsc.charAt(i))) {
                            isComplete = true; break;
                        }
                    }
                } else if (type == ']') {
                    if (afterEsc.contains("\u0007") || afterEsc.contains("\u001B\\")) {
                        isComplete = true;
                    }
                } else if (type == '(' || type == ')') {
                    if (afterEsc.length() >= 3) isComplete = true;
                } else {
                    isComplete = true;
                }
            }

            if (!isComplete) {
                ansiLeftover = afterEsc + ansiLeftover;
                combined = combined.substring(0, lastEsc);
            }
        }

        if (combined.isEmpty()) return;

        String preFiltered = OSC_PATTERN.matcher(combined).replaceAll("");
        preFiltered = CHARSET_PATTERN.matcher(preFiltered).replaceAll("");
        preFiltered = SINGLE_ESCAPE_PATTERN.matcher(preFiltered).replaceAll("");

        final String[] carriageParts = preFiltered.split("\r", -1);

        runOnUiThread(() -> {
            android.text.Editable editable = tvConsole.getEditableText();
            if (editable == null) return;

            for (int p = 0; p < carriageParts.length; p++) {
                if (p > 0) {
                    int lastNewline = android.text.TextUtils.lastIndexOf(editable, '\n');
                    if (lastNewline != -1) {
                        editable.delete(lastNewline + 1, editable.length());
                    } else {
                        editable.clear();
                    }
                }

                String part = carriageParts[p];
                if (part.isEmpty()) continue;

                Matcher matcher = CSI_PATTERN.matcher(part);
                int lastEnd = 0;
                SpannableStringBuilder ssb = new SpannableStringBuilder();

                while (matcher.find()) {
                    if (matcher.start() > lastEnd) {
                        appendSpannableChunk(ssb, part.substring(lastEnd, matcher.start()));
                    }

                    String codes = matcher.group(1);
                    String type = matcher.group(2);

                    if ("m".equals(type)) {
                        if (codes == null || codes.isEmpty()) {
                            resetAnsiState();
                        } else {
                            String[] parts = codes.split(";");
                            for (int i = 0; i < parts.length; i++) {
                                String colorCode = parts[i];
                                if (colorCode.isEmpty()) continue;
                                try {
                                    int code = Integer.parseInt(colorCode);
                                    if (code == 38 && i + 2 < parts.length && "5".equals(parts[i+1])) {
                                        currentTextColor = get256Color(Integer.parseInt(parts[i+2]));
                                        i += 2;
                                    } else if (code == 48 && i + 2 < parts.length && "5".equals(parts[i+1])) {
                                        currentBgColor = get256Color(Integer.parseInt(parts[i+2]));
                                        i += 2;
                                    } else {
                                        applyAnsiCode(code);
                                    }
                                }
                                catch (NumberFormatException ignored) {}
                            }
                        }
                    } else if ("J".equals(type)) {
                        if ("2".equals(codes) || "3".equals(codes)) {
                            editable.clear();
                            ssb.clear();
                        }
                    }
                    lastEnd = matcher.end();
                }

                if (lastEnd < part.length()) {
                    appendSpannableChunk(ssb, part.substring(lastEnd));
                }

                editable.append(ssb);
                trimConsole(editable);
            }

            if (isAutoScroll) {
                scrollConsole.post(() -> scrollConsole.fullScroll(View.FOCUS_DOWN));
            }
        });
    }

    private void trimConsole(android.text.Editable editable) {
        if (editable.length() <= MAX_CONSOLE_CHARS) return;
        int targetStart = editable.length() - MAX_CONSOLE_CHARS;
        int nextNewline = android.text.TextUtils.indexOf(editable, '\n', targetStart);
        editable.delete(0, nextNewline >= 0 ? nextNewline + 1 : targetStart);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (hostKeyDialog != null) hostKeyDialog.dismiss();
        disconnectCurrentConnection();
        connectionExecutor.shutdownNow();
        commandExecutor.shutdownNow();
        fileImportExecutor.shutdownNow();
        tmuxStateExecutor.shutdownNow();
        super.onDestroy();
    }

    private View vSpace(int dpVal) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(dpVal)));
        return v;
    }

    @SuppressWarnings("SameParameterValue")
    private View hSpace(int dpVal) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(dpVal), LinearLayout.LayoutParams.MATCH_PARENT));
        return v;
    }

    private int dp(int dpVal) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dpVal, getResources().getDisplayMetrics());
    }
}
