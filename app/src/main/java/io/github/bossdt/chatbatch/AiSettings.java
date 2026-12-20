package io.github.bossdt.chatbatch;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class AiSettings extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AiProvider provider;
    private EditText vendor;
    private EditText baseUrl;
    private EditText model;
    private EditText key;
    private EditText rules;
    private EditText role;
    private EditText limits;
    private TextView status;
    private TextView test;
    private TextView simulation;
    private TextView profile;
    private ImageButton keyVisibility;
    private Switch automatic;
    private Switch allAutomatic;
    private boolean dark;
    private int ink;
    private int muted;
    private int surface;
    private int fieldColor;
    private int accent;
    private String savedKey = "";
    private String savedBaseUrl = "";
    private String profileId = "";
    private boolean keyVisible;
    private boolean revealedStoredKey;
    private int testGeneration;
    private SimulationChat activeSimulation;

    @Override
    protected void onCreate(Bundle state) {
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        ink = dark ? Color.rgb(230, 239, 239) : Color.rgb(19, 31, 32);
        muted = dark ? Color.rgb(168, 189, 190) : Color.rgb(77, 99, 101);
        surface = dark ? Color.rgb(18, 28, 30) : Color.WHITE;
        fieldColor = dark ? Color.rgb(34, 49, 52) : Color.rgb(244, 247, 247);
        accent = dark ? Color.rgb(115, 224, 218) : Color.rgb(0, 112, 116);
        provider = new AiProvider(this);
        buildForm();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) {
                int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                bars.setSystemBarsAppearance(dark ? 0 : appearance, appearance);
            }
        }
        loadSettings();
        if (provider.profiles().isEmpty()) {
            worker.execute(() -> {
                if (ConfigurationMigration.transfer(this, provider)) runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) loadSettings();
                });
            });
        }
    }

    private void buildForm() {
        LinearLayout page = new LinearLayout(this);
        page.setBackgroundColor(surface);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            applyInsets(page, insets);
            return insets;
        });

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(8), 0, dp(16), 0);
        page.addView(toolbar, new LinearLayout.LayoutParams(MATCH, dp(58)));
        TextView back = action("‹", false);
        back.setTextSize(29);
        back.setContentDescription("返回");
        back.setOnClickListener(view -> finish());
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(44)));
        TextView title = text("AI 坐席设置", 20, ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        TextView save = action("保存", true);
        save.setOnClickListener(view -> saveSettings());
        toolbar.addView(save, new LinearLayout.LayoutParams(WRAP, dp(42)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22), dp(12), dp(22), dp(28));
        scroll.addView(form, new ScrollView.LayoutParams(MATCH, WRAP));

        addProfilePicker(form);
        vendor = field(form, "厂商名称", "如 DeepSeek、自建服务", InputType.TYPE_CLASS_TEXT, 100);
        baseUrl = field(form, "API 地址", "https://api.example.com/v1",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 1024);
        TextView destination = text("使用坐席时，会话文本会发送到此接口生成回复。", 13, muted);
        LinearLayout.LayoutParams destinationSize = new LinearLayout.LayoutParams(MATCH, WRAP);
        destinationSize.topMargin = dp(6);
        form.addView(destination, destinationSize);
        model = field(form, "模型 ID", "如 deepseek-chat",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 200);
        addKeyField(form);
        role = roleField(form);
        rules = multiline(form, "回复规则（选填）", "如优先沟通广州的实习，薪资和到岗时间待确认");
        limits = multiline(form, "禁止事项（选填）", "如不承诺到岗时间，不提供联系方式或发送简历");

        automatic = new Switch(this);
        automatic.setText("允许自动回复");
        automatic.setTextColor(ink);
        automatic.setOnClickListener(view -> updateAutomatic());
        LinearLayout.LayoutParams switchSize = new LinearLayout.LayoutParams(MATCH, dp(48));
        switchSize.topMargin = dp(12);
        form.addView(automatic, switchSize);
        form.addView(text("开启后，可在指定聊天打开自动回复。", 13, muted),
                new LinearLayout.LayoutParams(MATCH, WRAP));

        allAutomatic = new Switch(this);
        allAutomatic.setText("全部消息自动回复");
        allAutomatic.setTextColor(ink);
        allAutomatic.setOnClickListener(view -> updateAllAutomatic());
        LinearLayout.LayoutParams allSize = new LinearLayout.LayoutParams(MATCH, dp(48));
        allSize.topMargin = dp(8);
        form.addView(allAutomatic, allSize);
        form.addView(text("仅在 BOSS 消息列表处于前台时，自动回复新收到的文字消息。", 13, muted),
                new LinearLayout.LayoutParams(MATCH, WRAP));

        LinearLayout testActions = new LinearLayout(this);
        testActions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams testRow = new LinearLayout.LayoutParams(MATCH, WRAP);
        testRow.topMargin = dp(24);
        form.addView(testActions, testRow);
        test = action("测试连接", false);
        test.setOnClickListener(view -> testConnection());
        testActions.addView(test, new LinearLayout.LayoutParams(0, dp(48), 1));
        simulation = action("模拟对话", false);
        simulation.setOnClickListener(view -> simulateChat());
        LinearLayout.LayoutParams simulationSize = new LinearLayout.LayoutParams(0, dp(48), 1);
        simulationSize.setMarginStart(dp(10));
        testActions.addView(simulation, simulationSize);

        status = text("", 14, muted);
        status.setTextIsSelectable(true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams statusSize = new LinearLayout.LayoutParams(MATCH, WRAP);
        statusSize.topMargin = dp(12);
        form.addView(status, statusSize);
        setContentView(page);
        page.requestApplyInsets();
        page.requestFocus();
    }

    private void updateAutomatic() {
        try {
            provider.setAutomaticAllowed(automatic.isChecked());
        } catch (RuntimeException error) {
            Toast.makeText(this, AiProvider.errorMessage(error), Toast.LENGTH_SHORT).show();
        }
        refreshAutomaticSwitches();
    }

    private void updateAllAutomatic() {
        if (!allAutomatic.isChecked()) {
            persistAllAutomatic(false);
            return;
        }
        refreshAutomaticSwitches();
        new AlertDialog.Builder(this)
                .setTitle("开启全部消息自动回复")
                .setMessage("在 BOSS 消息列表处于前台时，新收到的文字消息会发送给已配置的 AI 厂商。"
                        + "坐席会自动发送生成的回复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开启", (dialog, button) -> persistAllAutomatic(true))
                .show();
    }

    private void persistAllAutomatic(boolean enabled) {
        try {
            if (enabled) provider.load().validate();
            provider.setAllAutomaticAllowed(enabled);
        } catch (RuntimeException error) {
            Toast.makeText(this, AiProvider.errorMessage(error), Toast.LENGTH_SHORT).show();
        }
        refreshAutomaticSwitches();
    }

    private void refreshAutomaticSwitches() {
        boolean enabled = provider.automaticAllowed();
        automatic.setChecked(enabled);
        allAutomatic.setEnabled(enabled);
        allAutomatic.setChecked(provider.allAutomaticAllowed());
    }

    private void addProfilePicker(LinearLayout form) {
        addLabel(form, "API 配置");
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        form.addView(row, new LinearLayout.LayoutParams(MATCH, dp(48)));
        profile = action("选择配置", false);
        profile.setSingleLine();
        profile.setEllipsize(TextUtils.TruncateAt.END);
        profile.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        profile.setOnClickListener(view -> chooseProfile());
        row.addView(profile, new LinearLayout.LayoutParams(0, MATCH, 1));
        TextView add = action("新增", false);
        add.setOnClickListener(view -> openProfile("", true));
        LinearLayout.LayoutParams addSize = new LinearLayout.LayoutParams(WRAP, MATCH);
        addSize.setMarginStart(dp(10));
        row.addView(add, addSize);
    }

    private void addKeyField(LinearLayout form) {
        TextView label = addLabel(form, "API Key");
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(background(fieldColor, 10));
        form.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));
        key = input("输入厂商提供的 Key", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 2048);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        key.setSaveEnabled(false);
        key.setImeOptions(key.getImeOptions() | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        label.setLabelFor(key.getId());
        row.addView(key, new LinearLayout.LayoutParams(0, WRAP, 1));
        keyVisibility = new ImageButton(this);
        keyVisibility.setPadding(dp(12), dp(12), dp(12), dp(12));
        keyVisibility.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30018888),
                null, background(Color.WHITE, 10)));
        keyVisibility.setOnClickListener(view -> setKeyVisible(!keyVisible));
        row.addView(keyVisibility, new LinearLayout.LayoutParams(dp(48), dp(48)));
        setKeyVisible(false);
    }

    private void setKeyVisible(boolean visible) {
        if (visible && key.length() == 0 && !savedKey.isEmpty()
                && savedBaseUrl.equals(baseUrl.getText().toString().trim())) {
            key.setText(savedKey);
            revealedStoredKey = true;
        } else if (!visible && revealedStoredKey) {
            if (savedKey.contentEquals(key.getText())) key.setText("");
            revealedStoredKey = false;
        }
        keyVisible = visible;
        int selection = key.getSelectionStart();
        key.setTransformationMethod(visible ? HideReturnsTransformationMethod.getInstance()
                : PasswordTransformationMethod.getInstance());
        if (selection >= 0) key.setSelection(Math.min(selection, key.length()));
        keyVisibility.setContentDescription(visible ? "隐藏 API Key" : "显示 API Key");
        keyVisibility.setImageDrawable(new EyeIcon(accent, !visible));
    }

    private void applyInsets(View page, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            Insets area = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int keyboard = insets.isVisible(WindowInsets.Type.ime())
                    ? insets.getInsets(WindowInsets.Type.ime()).bottom : 0;
            page.setPadding(area.left, area.top, area.right, Math.max(area.bottom, keyboard));
        }
    }

    private EditText field(LinearLayout form, String caption, String hint, int inputType, int limit) {
        TextView label = addLabel(form, caption);
        EditText entry = input(hint, inputType, limit);
        label.setLabelFor(entry.getId());
        entry.setBackground(background(fieldColor, 10));
        form.addView(entry, new LinearLayout.LayoutParams(MATCH, WRAP));
        return entry;
    }

    private TextView addLabel(LinearLayout form, String caption) {
        TextView label = text(caption, 15, ink);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        LinearLayout.LayoutParams labelSize = new LinearLayout.LayoutParams(MATCH, WRAP);
        labelSize.topMargin = dp(18);
        labelSize.bottomMargin = dp(7);
        form.addView(label, labelSize);
        return label;
    }

    private EditText input(String hint, int inputType, int limit) {
        EditText entry = new EditText(this);
        entry.setId(View.generateViewId());
        entry.setHint(hint);
        entry.setTextSize(15);
        entry.setTextColor(ink);
        entry.setHintTextColor(muted);
        entry.setMinHeight(dp(48));
        entry.setPadding(dp(13), dp(10), dp(13), dp(10));
        entry.setSingleLine((inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        entry.setInputType(inputType);
        entry.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        entry.setBackground(null);
        return entry;
    }

    private EditText multiline(LinearLayout form, String caption, String hint) {
        return multiline(form, addLabel(form, caption), hint);
    }

    private EditText roleField(LinearLayout form) {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(MATCH, dp(44));
        size.topMargin = dp(12);
        size.bottomMargin = dp(5);
        form.addView(header, size);

        TextView label = text("坐席角色（选填）", 15, ink);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(label, new LinearLayout.LayoutParams(0, WRAP, 1));

        TextView reset = action("重置为模板", false);
        reset.setTextSize(13);
        reset.setOnClickListener(view -> resetPromptTemplate());
        header.addView(reset, new LinearLayout.LayoutParams(WRAP, MATCH));
        return multiline(form, label, "如2027届计算机科学与技术专业毕业生，目前住广州");
    }

    private EditText multiline(LinearLayout form, TextView label, String hint) {
        EditText entry = input(hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 3000);
        label.setLabelFor(entry.getId());
        entry.setBackground(background(fieldColor, 10));
        entry.setMinLines(3);
        entry.setGravity(Gravity.TOP | Gravity.START);
        form.addView(entry, new LinearLayout.LayoutParams(MATCH, WRAP));
        return entry;
    }

    private void resetPromptTemplate() {
        role.setText(AiProvider.Config.DEFAULT_ROLE);
        rules.setText(AiProvider.Config.DEFAULT_RULES);
        limits.setText(AiProvider.Config.DEFAULT_LIMITS);
        Toast.makeText(this, "已填入模板，保存后生效", Toast.LENGTH_SHORT).show();
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private TextView action(String caption, boolean primary) {
        int fill = primary ? accent : (dark ? Color.rgb(35, 62, 64) : Color.rgb(232, 249, 248));
        int foreground = primary ? (dark ? Color.rgb(6, 48, 48) : Color.WHITE) : accent;
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setText(caption);
        view.setTextSize(15);
        view.setTextColor(foreground);
        view.setGravity(Gravity.CENTER);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setMinWidth(dp(64));
        view.setMinimumWidth(dp(48));
        view.setMinHeight(0);
        view.setMinimumHeight(0);
        view.setStateListAnimator(null);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30018888),
                background(fill, 10), null));
        return view;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(color);
        result.setCornerRadius(dp(radius));
        return result;
    }

    private void loadSettings() {
        try {
            String active = provider.activeProfileId();
            loadForm(active, provider.load());
        } catch (Exception e) {
            status.setText("读取已保存配置失败，请重新填写。");
        }
    }

    private void chooseProfile() {
        try {
            List<AiProvider.Profile> profiles = provider.profiles();
            if (profiles.isEmpty()) {
                Toast.makeText(this, "保存配置后可在此切换", Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence[] labels = new CharSequence[profiles.size()];
            int selected = -1;
            for (int i = 0; i < profiles.size(); i++) {
                AiProvider.Profile item = profiles.get(i);
                labels[i] = (i + 1) + " · " + profileLabel(item.vendor, item.model, item.baseUrl);
                if (item.id.equals(profileId)) selected = i;
            }
            new AlertDialog.Builder(this).setTitle("切换 API 配置")
                    .setSingleChoiceItems(labels, selected, (dialog, chosen) -> {
                        dialog.dismiss();
                        String id = profiles.get(chosen).id;
                        if (!id.equals(profileId)) openProfile(id, false);
                    })
                    .setNegativeButton("取消", null).show();
        } catch (Exception e) {
            status.setText(AiProvider.errorMessage(e));
        }
    }

    private void openProfile(String id, boolean blank) {
        try {
            if (!blank) provider.selectProfile(id);
            loadForm(id, blank ? AiProvider.Config.blank() : provider.load(id));
        } catch (Exception e) {
            status.setText(AiProvider.errorMessage(e));
        }
    }

    private void loadForm(String id, AiProvider.Config config) {
        ++testGeneration;
        setTestBusy(false);
        status.setText("");
        setKeyVisible(false);
        profileId = id;
        profile.setText(id.isEmpty() ? "新配置 ▾" : profileLabel(config.vendor, config.model, config.baseUrl));
        vendor.setText(config.vendor);
        baseUrl.setText(config.baseUrl);
        model.setText(config.model);
        rules.setText(config.rules);
        role.setText(config.role);
        limits.setText(config.limits);
        savedKey = config.apiKey;
        savedBaseUrl = config.baseUrl;
        key.setText("");
        key.setHint(savedKey.isEmpty() ? "输入厂商提供的 Key" : "已保存，输入新 Key 可替换");
        refreshAutomaticSwitches();
    }

    private static String profileLabel(String vendor, String model, String baseUrl) {
        if (vendor.isEmpty()) return model.isEmpty() ? baseUrl : model + " · " + baseUrl;
        return model.isEmpty() ? vendor : vendor + " · " + model;
    }

    private AiProvider.Config formConfig() {
        String replacement = key.getText().toString().trim();
        String address = baseUrl.getText().toString().trim();
        if (revealedStoredKey && replacement.equals(savedKey)) replacement = "";
        if (replacement.isEmpty() && address.equals(savedBaseUrl)) replacement = savedKey;
        return new AiProvider.Config(vendor.getText().toString().trim(),
                address, model.getText().toString().trim(), replacement, rules.getText().toString().trim(),
                role.getText().toString().trim(), limits.getText().toString().trim());
    }

    private void saveSettings() {
        AiProvider.Config config = formConfig();
        try {
            config.validate();
        } catch (IllegalArgumentException e) {
            showSaveError(e);
            return;
        }
        try {
            provider.save(profileId, config, automatic.isChecked());
            loadForm(provider.activeProfileId(), config);
            Toast.makeText(this, "AI 坐席配置已保存", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            showSaveError(e);
        }
    }

    private void showSaveError(Exception error) {
        String message = AiProvider.errorMessage(error);
        status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void testConnection() {
        AiProvider.Config current = formConfig();
        AiProvider.Config config = new AiProvider.Config(current.vendor, current.baseUrl, current.model,
                current.apiKey, "", "", "");
        runTest(config, "这是连通性测试，请简短回复。", "请回复 OK。", "连接成功");
    }

    private void simulateChat() {
        AiProvider.Config config = formConfig();
        try {
            config.validate();
        } catch (IllegalArgumentException e) {
            showSaveError(e);
            return;
        }
        setKeyVisible(false);
        activeSimulation = new SimulationChat(config);
        activeSimulation.show();
    }

    private void runTest(AiProvider.Config config, String system, String input, String resultLabel) {
        try {
            config.validate();
        } catch (IllegalArgumentException e) {
            status.setText(AiProvider.errorMessage(e));
            return;
        }
        int generation = ++testGeneration;
        setTestBusy(true);
        status.setText("正在用测试文本连接模型…");
        worker.execute(() -> {
            String result;
            try {
                String reply = AiProvider.complete(config, system, input);
                result = reply == null || reply.isEmpty() ? "模型没有返回测试回复。"
                        : resultLabel + "\n" + reply.replace(config.apiKey, "[已遮盖]");
            } catch (Exception e) {
                result = AiProvider.errorMessage(e);
            }
            String message = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation != testGeneration) return;
                status.setText(message);
                status.post(() -> status.requestRectangleOnScreen(
                        new Rect(0, 0, status.getWidth(), status.getHeight())));
                setTestBusy(false);
            });
        });
    }

    private void setTestBusy(boolean busy) {
        test.setEnabled(!busy);
        test.setAlpha(busy ? 0.5f : 1f);
        simulation.setEnabled(!busy);
        simulation.setAlpha(busy ? 0.5f : 1f);
    }

    @Override
    protected void onPause() {
        setKeyVisible(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (activeSimulation != null) activeSimulation.dialog.dismiss();
        worker.shutdownNow();
        savedKey = "";
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class SimulationChat {
        private final AiProvider.Config config;
        private final String prompt;
        private final Dialog dialog = new Dialog(AiSettings.this);
        private final List<AiProvider.Turn> history = new ArrayList<>();
        private final LinearLayout messages = new LinearLayout(AiSettings.this);
        private final ScrollView transcript = new ScrollView(AiSettings.this) {
            @Override
            protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
                super.onSizeChanged(width, height, oldWidth, oldHeight);
                if (height != oldHeight) scrollToLatest();
            }
        };
        private TextView empty;
        private TextView feedback;
        private TextView retry;
        private TextView send;
        private TextView clear;
        private EditText composer;
        private View pendingBubble;
        private Future<?> request;
        private String pending;
        private int generation;
        private boolean busy;

        SimulationChat(AiProvider.Config config) {
            this.config = config;
            prompt = AiBridge.systemPrompt(config);
        }

        void show() {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setContentView(panel());
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnDismissListener(ignored -> {
                invalidateRequest();
                history.clear();
                pending = null;
                if (activeSimulation == this) activeSimulation = null;
            });
            Window window = dialog.getWindow();
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.32f);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            dialog.show();
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.94f);
            int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.83f);
            window.setLayout(Math.min(width, dp(560)), Math.min(height, dp(780)));
        }

        private LinearLayout panel() {
            LinearLayout panel = new LinearLayout(AiSettings.this);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackground(background(surface, 22));
            panel.setClipToOutline(true);
            panel.setFocusableInTouchMode(true);

            LinearLayout header = new LinearLayout(AiSettings.this);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(dp(16), dp(8), dp(10), dp(8));
            panel.addView(header, new LinearLayout.LayoutParams(MATCH, WRAP));
            TextView title = text("模拟对话", 19, ink);
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            title.setAccessibilityHeading(true);
            header.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
            clear = headerAction("清空");
            clear.setEnabled(false);
            clear.setOnClickListener(ignored -> clearChat());
            header.addView(clear, new LinearLayout.LayoutParams(WRAP, dp(44)));
            TextView close = headerAction("关闭");
            close.setOnClickListener(ignored -> dialog.dismiss());
            LinearLayout.LayoutParams closeSize = new LinearLayout.LayoutParams(WRAP, dp(44));
            closeSize.setMarginStart(dp(6));
            header.addView(close, closeSize);

            transcript.setFillViewport(true);
            transcript.setBackgroundColor(dark ? Color.rgb(23, 37, 38) : Color.rgb(244, 249, 249));
            panel.addView(transcript, new LinearLayout.LayoutParams(MATCH, 0, 1));
            messages.setOrientation(LinearLayout.VERTICAL);
            messages.setPadding(dp(14), dp(12), dp(14), dp(14));
            transcript.addView(messages, new ScrollView.LayoutParams(MATCH, WRAP));
            empty = text("输入一条对方消息，看看坐席怎么回复。", 14, muted);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(14), dp(12), dp(14));
            messages.addView(empty, new LinearLayout.LayoutParams(MATCH, WRAP));

            LinearLayout footer = new LinearLayout(AiSettings.this);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setPadding(dp(12), dp(4), dp(12), dp(12));
            panel.addView(footer, new LinearLayout.LayoutParams(MATCH, WRAP));
            LinearLayout requestStatus = new LinearLayout(AiSettings.this);
            requestStatus.setGravity(Gravity.CENTER_VERTICAL);
            footer.addView(requestStatus, new LinearLayout.LayoutParams(MATCH, WRAP));
            feedback = text("", 13, muted);
            feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            feedback.setVisibility(View.GONE);
            requestStatus.addView(feedback, new LinearLayout.LayoutParams(0, WRAP, 1));
            retry = headerAction("重试");
            retry.setVisibility(View.GONE);
            retry.setOnClickListener(ignored -> requestReply());
            requestStatus.addView(retry, new LinearLayout.LayoutParams(WRAP, dp(44)));

            LinearLayout composition = new LinearLayout(AiSettings.this);
            composition.setGravity(Gravity.BOTTOM);
            footer.addView(composition, new LinearLayout.LayoutParams(MATCH, WRAP));
            composer = input("输入对方消息", InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                    AiProvider.MAX_TURN_CHARS);
            composer.setMaxLines(3);
            composer.setBackground(background(fieldColor, 14));
            composer.setSaveEnabled(false);
            composer.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            composer.setOnEditorActionListener((view, action, event) -> {
                if (action != EditorInfo.IME_ACTION_SEND
                        || (event != null && event.getAction() != KeyEvent.ACTION_DOWN)) return false;
                sendMessage();
                return true;
            });
            composition.addView(composer, new LinearLayout.LayoutParams(0, WRAP, 1));
            send = action("发送", true);
            send.setOnClickListener(ignored -> sendMessage());
            LinearLayout.LayoutParams sendSize = new LinearLayout.LayoutParams(WRAP, dp(48));
            sendSize.setMarginStart(dp(8));
            composition.addView(send, sendSize);
            panel.requestFocus();
            return panel;
        }

        private TextView headerAction(String label) {
            TextView button = action(label, false);
            button.setMinWidth(dp(50));
            button.setTextSize(14);
            button.setPadding(dp(8), 0, dp(8), 0);
            return button;
        }

        private void sendMessage() {
            if (busy) return;
            String entered = composer.getText().toString().trim();
            if (entered.isEmpty()) {
                composer.setError("请输入测试消息");
                return;
            }
            if (pendingBubble != null) messages.removeView(pendingBubble);
            pending = turnText(redact(entered));
            pendingBubble = addBubble("对方", pending, true);
            composer.setText("");
            requestReply();
        }

        private void requestReply() {
            if (busy || pending == null) return;
            int current = ++generation;
            List<AiProvider.Turn> context = contextWith(pending);
            busy = true;
            send.setEnabled(false);
            send.setAlpha(0.55f);
            showFeedback("坐席正在回复…", false);
            request = worker.submit(() -> {
                String reply = null;
                String error = null;
                try {
                    String output = AiProvider.complete(config, prompt, context);
                    if (output == null || output.trim().isEmpty()) error = "模型没有返回回复。";
                    else reply = redact(output.trim());
                } catch (Exception e) {
                    error = redact(AiProvider.errorMessage(e));
                }
                String rendered = reply;
                String failure = error;
                runOnUiThread(() -> completeTurn(current, context, rendered, failure));
            });
        }

        private void completeTurn(int current, List<AiProvider.Turn> context, String reply, String error) {
            if (current != generation || !dialog.isShowing() || isFinishing() || isDestroyed()) return;
            request = null;
            busy = false;
            send.setEnabled(true);
            send.setAlpha(1f);
            if (error != null) {
                showFeedback(error, true);
                if (composer.length() == 0) {
                    composer.setText(pending);
                    composer.setSelection(composer.length());
                }
                return;
            }
            history.clear();
            history.addAll(context);
            history.add(new AiProvider.Turn("assistant", turnText(reply)));
            if (pending.contentEquals(composer.getText())) composer.setText("");
            pending = null;
            pendingBubble = null;
            addBubble("AI 坐席", reply, false);
            showFeedback("", false);
        }

        private List<AiProvider.Turn> contextWith(String next) {
            int first = history.size();
            int chars = next.length();
            while (first >= 2 && history.size() - first + 3 <= AiProvider.MAX_HISTORY_TURNS) {
                int pair = history.get(first - 2).text.length() + history.get(first - 1).text.length();
                if (chars + pair > AiProvider.MAX_HISTORY_CHARS) break;
                chars += pair;
                first -= 2;
            }
            List<AiProvider.Turn> context = new ArrayList<>(history.subList(first, history.size()));
            context.add(new AiProvider.Turn("user", next));
            return context;
        }

        private String redact(String value) {
            return value.replace(config.apiKey, "[已遮盖]");
        }

        private String turnText(String value) {
            int limit = AiProvider.MAX_TURN_CHARS;
            if (value.length() <= limit) return value;
            if (Character.isHighSurrogate(value.charAt(limit - 1))) limit--;
            return value.substring(0, limit).trim();
        }

        private View addBubble(String speaker, String message, boolean contact) {
            empty.setVisibility(View.GONE);
            clear.setEnabled(true);
            LinearLayout group = new LinearLayout(AiSettings.this);
            group.setOrientation(LinearLayout.VERTICAL);
            group.setGravity(contact ? Gravity.END : Gravity.START);
            LinearLayout.LayoutParams groupSize = new LinearLayout.LayoutParams(MATCH, WRAP);
            groupSize.topMargin = dp(7);
            groupSize.bottomMargin = dp(7);
            messages.addView(group, groupSize);
            TextView label = text(speaker, 12, muted);
            group.addView(label, new LinearLayout.LayoutParams(WRAP, WRAP));
            TextView bubble = text(message, 15, ink);
            bubble.setTextIsSelectable(true);
            bubble.setPadding(dp(13), dp(10), dp(13), dp(10));
            int available = transcript.getWidth() > 0 ? transcript.getWidth()
                    : Math.min(getResources().getDisplayMetrics().widthPixels, dp(560));
            bubble.setMaxWidth(Math.max(dp(120), (int) (available * 0.82f)));
            int tint = contact
                    ? (dark ? Color.rgb(26, 71, 70) : Color.rgb(209, 246, 241)) : surface;
            bubble.setBackground(background(tint, 14));
            LinearLayout.LayoutParams bubbleSize = new LinearLayout.LayoutParams(WRAP, WRAP);
            bubbleSize.topMargin = dp(4);
            group.addView(bubble, bubbleSize);
            scrollToLatest();
            return group;
        }

        private void scrollToLatest() {
            transcript.post(() -> transcript.scrollTo(0, messages.getBottom()));
        }

        private void showFeedback(String message, boolean retryable) {
            feedback.setText(message);
            feedback.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            retry.setVisibility(retryable ? View.VISIBLE : View.GONE);
        }

        private void clearChat() {
            invalidateRequest();
            history.clear();
            pending = null;
            pendingBubble = null;
            messages.removeViews(1, messages.getChildCount() - 1);
            empty.setVisibility(View.VISIBLE);
            clear.setEnabled(false);
            composer.setText("");
            send.setEnabled(true);
            send.setAlpha(1f);
            showFeedback("", false);
        }

        private void invalidateRequest() {
            generation++;
            busy = false;
            if (request != null) request.cancel(true);
            request = null;
        }
    }

    private static final class EyeIcon extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outline = new Path();
        private final boolean hidden;

        EyeIcon(int color, boolean hidden) {
            paint.setColor(color);
            paint.setStrokeWidth(1.7f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            outline.moveTo(2, 12);
            outline.cubicTo(7, 5, 17, 5, 22, 12);
            outline.cubicTo(17, 19, 7, 19, 2, 12);
            outline.close();
            this.hidden = hidden;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect area = getBounds();
            canvas.save();
            canvas.translate(area.left, area.top);
            canvas.scale(area.width() / 24f, area.height() / 24f);
            canvas.drawPath(outline, paint);
            canvas.drawCircle(12, 12, 3, paint);
            if (hidden) canvas.drawLine(4, 4, 20, 20, paint);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
