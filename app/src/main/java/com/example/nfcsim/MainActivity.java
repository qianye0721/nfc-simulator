package com.example.nfcsim;

import android.animation.Animator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.nfc.FormatException;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.nfc.tech.NdefFormatable;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewAnimationUtils;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NFC 读取 / 模拟跳转 / 写入标签，简约单文件实现，无第三方依赖。
 *
 * - 读取：前台贴标签，读出应用包名（AAR）和跳转链接（URI），自动填入。
 * - 模拟：填包名和链接点按钮，模拟贴标签跳转。https 链接（如“碰一下”类标签）发 NDEF_DISCOVERED 意图，自定义 scheme 按深链打开。
 * - 常用：保存多条要模拟的 NFC，一键模拟；可导出/导入备份、分享。
 * - 写入：把当前包名+链接写进一张空白 NFC 标签。
 *
 * 注意：安卓不允许普通应用把手机变成任意内容的 NFC 标签让别的手机读，
 * 那需要 HCE 且只能模拟特定 AID 的卡片。这里的“模拟”是本机模拟跳转。
 */
public class MainActivity extends Activity {

    // 配色（可手动切换浅色/深色，也可跟随系统）
    private int colorBg, colorCard, colorText, colorSub, colorBorder;
    private boolean isNight;
    private boolean systemNight;
    private String themeMode; // system / light / dark
    private static final int COLOR_ACCENT = 0xFF1677FF;
    private static final int COLOR_DANGER = 0xFFE5484D;

    private NfcAdapter nfcAdapter;
    private boolean writeMode = false;
    private long lastSimulateAt = 0;
    private long lastWriteAt = 0;

    private ScrollView scrollView;
    private TextView statusText;
    private TextView resultText;
    private EditText nameInput;
    private EditText packageInput;
    private EditText linkInput;
    private LinearLayout savedListLayout;
    private TextView savedTitle;
    private Button writeButton;
    private Button themeButton;
    private boolean themeSwitching = false;
    private PopupWindow currentPopup;
    private View currentPopupAnchor;

    private List<Profiles.Profile> profiles = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        initColors();
        loadProfiles();
        buildUi();

        nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        updateNfcStatus();

        SharedPreferences prefs = getSharedPreferences("nfc_sim", MODE_PRIVATE);
        nameInput.setText(prefs.getString("name", ""));
        packageInput.setText(prefs.getString("package", ""));
        linkInput.setText(prefs.getString("link", ""));
        migrateAndSeed(prefs);
        rebuildSavedList();
        if (textOf(nameInput).isEmpty()
                && (!textOf(packageInput).isEmpty()
                || !textOf(linkInput).isEmpty())) {
            nameInput.setText(deriveName(
                    textOf(packageInput), textOf(linkInput)));
        }

        // 旋转屏幕重建时不要重复解析启动意图，免得覆盖正在编辑的内容
        if (savedInstanceState == null) {
            handleNfcIntent(getIntent());
        }
    }

    private void initColors() {
        themeMode = getSharedPreferences("nfc_sim", MODE_PRIVATE)
                .getString("theme_mode", "system");
        systemNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        isNight = "dark".equals(themeMode)
                || ("system".equals(themeMode) && systemNight);
        if (isNight) {
            colorBg = 0xFF121417; colorCard = 0xFF1E2126;
            colorText = 0xFFF2F3F5; colorSub = 0xFF9AA0A6;
            colorBorder = 0xFF2C3036;
        } else {
            colorBg = 0xFFF7F8FA; colorCard = Color.WHITE;
            colorText = 0xFF1A1D21; colorSub = 0xFF6B7280;
            colorBorder = 0xFFE5E7EB;
        }
        // 状态栏颜色跟界面一致；主题扩散动画期间先保持旧颜色，
        // 动画结束再切，避免状态栏先闪一下
        if (themeSwitching) {
            // 切换动画中：状态栏由颜色渐变动画接管，这里不硬切
        } else {
            applyStatusBar(isNight, colorBg);
            getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(colorBg));
        }
    }

    private void applyStatusBar(boolean night, int bg) {
        getWindow().setStatusBarColor(bg);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (night) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private String themeModeLabel() {
        if ("light".equals(themeMode)) return "浅色";
        if ("dark".equals(themeMode)) return "深色";
        return "跟随系统";
    }

    /** 点主题按钮，在下方弹出小菜单选模式。 */
    private void showThemeMenu(View anchor) {
        showAnchoredMenu(anchor, 168,
                new MenuItem("◐", "跟随系统",
                        () -> setThemeMode("system"))
                        .checked("system".equals(themeMode)),
                new MenuItem("☀", "浅色",
                        () -> setThemeMode("light"))
                        .checked("light".equals(themeMode)),
                new MenuItem("🌙", "深色",
                        () -> setThemeMode("dark"))
                        .checked("dark".equals(themeMode)));
    }

    private void setThemeMode(String mode) {
        if (mode.equals(themeMode) || themeSwitching) return;
        getSharedPreferences("nfc_sim", MODE_PRIVATE).edit()
                .putString("theme_mode", mode).apply();
        boolean targetNight = "dark".equals(mode)
                || ("system".equals(mode) && systemNight);
        if (targetNight == isNight) {
            // 实际深浅没变（如系统浅色时选浅色），只记模式，不动画
            themeMode = mode;
            themeButton.setText("system".equals(mode) ? "◐"
                    : ("dark".equals(mode) ? "🌙" : "☀"));
            return;
        }
        themeSwitching = true;
        saveInputs();
        final int oldBg = colorBg;
        // 等菜单退出动画播完再切换，免得菜单残影
        themeButton.postDelayed(() -> {
            // 保存当前界面状态
            String name = textOf(nameInput);
            String pkg = textOf(packageInput);
            String link = textOf(linkInput);
            String result = resultText.getText().toString();
            final int scrollY = scrollView.getScrollY();

            // 截旧界面内容区
            Bitmap snapshot = null;
            int contentTop = 0;
            int contentHeight = 0;
            try {
                View decor = getWindow().getDecorView();
                Bitmap full = Bitmap.createBitmap(decor.getWidth(),
                        decor.getHeight(), Bitmap.Config.ARGB_8888);
                decor.draw(new Canvas(full));
                View content = decor.findViewById(android.R.id.content);
                int[] loc = new int[2];
                content.getLocationOnScreen(loc);
                contentTop = loc[1];
                contentHeight = content.getHeight();
                int cropY = Math.max(0, Math.min(contentTop,
                        full.getHeight() - contentHeight));
                snapshot = Bitmap.createBitmap(full, 0, cropY,
                        full.getWidth(), contentHeight);
                full.recycle();
            } catch (Exception ignored) {
            }

            int[] btnLoc = new int[2];
            themeButton.getLocationOnScreen(btnLoc);
            final int revealX = btnLoc[0] + themeButton.getWidth() / 2;
            final int revealY = btnLoc[1] + themeButton.getHeight() / 2;

            // 原地重建新主题界面（不 recreate，窗口不闪）
            themeMode = mode;
            initColors();
            buildUi();
            nameInput.setText(name);
            packageInput.setText(pkg);
            linkInput.setText(link);
            resultText.setText(result);
            rebuildSavedList();
            updateNfcStatus();
            updateWriteButton();
            scrollView.post(() -> scrollView.scrollTo(0, scrollY));

            // 状态栏颜色同步渐变，不再慢半拍
            ValueAnimator statusAnim = ValueAnimator.ofArgb(oldBg, colorBg);
            statusAnim.setDuration(400);
            statusAnim.addUpdateListener(a ->
                    getWindow().setStatusBarColor(
                            (Integer) a.getAnimatedValue()));
            statusAnim.start();
            themeButton.postDelayed(
                    () -> applyStatusBar(isNight, colorBg), 200);

            if (snapshot != null
                    && Build.VERSION.SDK_INT
                            >= Build.VERSION_CODES.LOLLIPOP) {
                // 从主题按钮向周围圆形扩散：新界面先被裁成按钮处
                // 的小圆，半径逐帧变大，旧界面图垫在下面
                final Bitmap snap = snapshot;
                FrameLayout contentFrame = (FrameLayout) getWindow()
                        .getDecorView().findViewById(android.R.id.content);
                contentFrame.removeView(scrollView);
                FrameLayout wrapper = new FrameLayout(this);
                final ImageView oldImage = new ImageView(this);
                oldImage.setScaleType(ImageView.ScaleType.FIT_XY);
                oldImage.setImageBitmap(snap);
                wrapper.addView(oldImage, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));

                final int cx = revealX;
                final int cy = revealY - contentTop;
                final float[] radius = {dp(18)};
                scrollView.setOutlineProvider(
                        new android.view.ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view,
                                           android.graphics.Outline outline) {
                        int r = (int) radius[0];
                        outline.setOval(cx - r, cy - r, cx + r, cy + r);
                    }
                });
                scrollView.setClipToOutline(true);
                wrapper.addView(scrollView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                contentFrame.addView(wrapper, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));

                float endRadius = (float) Math.hypot(
                        Math.max(cx, contentFrame.getWidth() - cx),
                        Math.max(cy, contentHeight - cy));
                ValueAnimator reveal = ValueAnimator.ofFloat(
                        dp(18), endRadius);
                reveal.setDuration(400);
                reveal.setInterpolator(new android.view.animation
                        .AccelerateDecelerateInterpolator());
                reveal.addUpdateListener(a -> {
                    radius[0] = (Float) a.getAnimatedValue();
                    scrollView.invalidateOutline();
                });
                reveal.addListener(new Animator.AnimatorListener() {
                    @Override public void onAnimationStart(Animator a) { }
                    @Override public void onAnimationEnd(Animator a) {
                        scrollView.setClipToOutline(false);
                        scrollView.setOutlineProvider(null);
                        wrapper.removeView(oldImage);
                        snap.recycle();
                        themeSwitching = false;
                    }
                    @Override public void onAnimationCancel(Animator a) {
                        scrollView.setClipToOutline(false);
                        wrapper.removeView(oldImage);
                        themeSwitching = false;
                    }
                    @Override public void onAnimationRepeat(Animator a) { }
                });
                reveal.start();
            } else {
                themeSwitching = false;
            }
        }, 140);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(32));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("NFC 模拟跳转");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(colorText);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        themeButton = secondaryButton("system".equals(themeMode) ? "◐"
                : ("dark".equals(themeMode) ? "🌙" : "☀"));
        themeButton.setTextSize(15);
        themeButton.setMinWidth(dp(36));
        themeButton.setMinHeight(dp(36));
        themeButton.setMinimumWidth(dp(36));
        themeButton.setMinimumHeight(dp(36));
        themeButton.setPadding(0, 0, 0, 0);
        themeButton.setBackground(rounded(colorCard, colorBorder, 18));
        themeButton.setOnClickListener(v -> showThemeMenu(v));
        header.addView(themeButton, new LinearLayout.LayoutParams(
                dp(36), dp(36)));
        root.addView(header);

        statusText = new TextView(this);
        statusText.setTextSize(13);
        statusText.setTextColor(colorSub);
        statusText.setPadding(0, dp(6), 0, 0);
        root.addView(statusText);

        // ---- 卡片：模拟跳转
        LinearLayout simCard = card();
        simCard.addView(sectionTitle("模拟跳转"));

        simCard.addView(label("名称（保存到常用时用，可空）"));
        nameInput = input("例如：我的常用 NFC", InputType.TYPE_CLASS_TEXT);
        simCard.addView(nameInput);

        simCard.addView(label("应用包名"));
        packageInput = input("com.example.app",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        simCard.addView(packageInput);

        simCard.addView(label("跳转链接"));
        linkInput = input("https://… 或 weixin://",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        simCard.addView(linkInput);

        Button simulateButton = primaryButton("模拟 NFC");
        simulateButton.setOnClickListener(v -> simulateNfc(
                textOf(packageInput), textOf(linkInput)));
        simCard.addView(simulateButton, topMargin(16));

        LinearLayout row1 = buttonRow();
        Button saveButton = textButton("保存到常用", COLOR_ACCENT);
        saveButton.setTypeface(Typeface.DEFAULT_BOLD);
        saveButton.setOnClickListener(v -> saveCurrentProfile());
        saveButton.setTextSize(13);
        row1.addView(saveButton, weightParams());
        Button pasteButton = textButton("剪贴板粘贴", colorSub);
        pasteButton.setOnClickListener(v -> pasteFromClipboard());
        pasteButton.setTextSize(13);
        row1.addView(pasteButton, weightParams());
        Button clearButton = textButton("清空", colorSub);
        clearButton.setOnClickListener(v -> {
            nameInput.setText("");
            packageInput.setText("");
            linkInput.setText("");
            saveInputs();
        });
        clearButton.setTextSize(13);
        row1.addView(clearButton, weightParams());
        simCard.addView(row1, topMargin(6));
        root.addView(simCard, topMargin(20));

        // ---- 卡片：已保存
        LinearLayout savedCard = card();
        LinearLayout savedHeader = new LinearLayout(this);
        savedHeader.setOrientation(LinearLayout.HORIZONTAL);
        savedHeader.setGravity(Gravity.CENTER_VERTICAL);
        savedTitle = sectionTitle("已保存的 NFC");
        savedHeader.addView(savedTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button savedMenuButton = textButton("⋮", colorSub);
        savedMenuButton.setTextSize(20);
        savedMenuButton.setMinHeight(dp(36));
        savedMenuButton.setOnClickListener(v -> showAnchoredMenu(v, 190,
                new MenuItem("📤", "导出备份", () -> exportProfiles()),
                new MenuItem("📥", "导入备份", () -> importProfiles()),
                new MenuItem("↗", "分享当前", () -> shareCurrent())));
        savedHeader.addView(savedMenuButton, new LinearLayout.LayoutParams(
                dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        savedCard.addView(savedHeader);

        TextView savedHint = new TextView(this);
        savedHint.setText("点条目填入 · 长按或点 ⋮ 更多操作");
        savedHint.setTextSize(12);
        savedHint.setTextColor(colorSub);
        savedCard.addView(savedHint);

        savedListLayout = new LinearLayout(this);
        savedListLayout.setOrientation(LinearLayout.VERTICAL);
        savedCard.addView(savedListLayout);
        root.addView(savedCard, topMargin(16));

        // ---- 卡片：读取 / 写入
        LinearLayout rwCard = card();
        rwCard.addView(sectionTitle("读取 / 写入标签"));
        resultText = new TextView(this);
        resultText.setText("保持本页面在前台，把 NFC 标签贴到手机背面，这里会显示读取结果，包名和链接会自动填到上面。");
        resultText.setTextSize(14);
        resultText.setTextColor(colorSub);
        resultText.setLineSpacing(0, 1.3f);
        resultText.setTextIsSelectable(true);
        rwCard.addView(resultText);

        writeButton = secondaryButton("把当前内容写入 NFC 标签");
        writeButton.setOnClickListener(v -> toggleWriteMode());
        rwCard.addView(writeButton, topMargin(14));

        TextView hint = new TextView(this);
        hint.setText("写入会覆盖标签原有内容，请用空白标签或确认可以覆盖的标签。");
        hint.setTextSize(12);
        hint.setTextColor(colorSub);
        hint.setPadding(0, dp(8), 0, 0);
        rwCard.addView(hint);
        root.addView(rwCard, topMargin(16));

        TextView footer = new TextView(this);
        footer.setText("v1.0 · 读取 / 模拟 / 保存 / 写入");
        footer.setTextSize(12);
        footer.setTextColor(colorSub);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(20), 0, 0);
        root.addView(footer);

        scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(colorBg);
        scrollView.addView(root);

        setContentView(scrollView);
    }

    private LinearLayout card() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(16), dp(16), dp(16), dp(16));
        layout.setBackground(rounded(colorCard, colorBorder, 16));
        return layout;
    }

    private TextView sectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(16);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(colorText);
        tv.setPadding(0, 0, 0, dp(4));
        return tv;
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(colorSub);
        tv.setPadding(0, dp(12), 0, dp(6));
        return tv;
    }

    private EditText input(String hint, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(colorSub);
        et.setTextColor(colorText);
        et.setTextSize(15);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        et.setMinHeight(dp(48));
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},
                rounded(colorCard, COLOR_ACCENT, 10));
        bg.addState(new int[]{}, rounded(colorBg, colorBorder, 10));
        et.setBackground(bg);
        return et;
    }

    /** 去掉 Material 按钮自带的投影，浅色模式下不显脏。 */
    private Button flat(Button b) {
        b.setElevation(0);
        b.setStateListAnimator(null);
        return b;
    }

    private Button textButton(String text, int color) {
        Button b = flat(new Button(this));
        b.setText(text);
        b.setTextSize(14);
        b.setTextColor(color);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(42));
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setBackgroundColor(Color.TRANSPARENT);
        return b;
    }

    private Button primaryButton(String text) {
        Button b = flat(new Button(this));
        b.setText(text);
        b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);
        b.setMinHeight(dp(52));
        b.setBackground(pressedState(COLOR_ACCENT, 0xFF0F62D6, 12));
        return b;
    }

    private Button secondaryButton(String text) {
        Button b = flat(new Button(this));
        b.setText(text);
        b.setTextSize(14);
        b.setTextColor(colorText);
        b.setAllCaps(false);
        b.setMinHeight(dp(44));
        b.setBackground(pressedState(colorBg, colorBorder, 10));
        return b;
    }

    private StateListDrawable pressedState(int fill, int pressedFill,
                                           int radiusDp) {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_pressed},
                rounded(pressedFill, pressedFill, radiusDp));
        bg.addState(new int[]{}, rounded(fill,
                fill == COLOR_ACCENT ? COLOR_ACCENT : colorBorder, radiusDp));
        return bg;
    }

    private LinearLayout buttonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout.LayoutParams weightParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        return lp;
    }

    private LinearLayout.LayoutParams weightParams(float weight) {
        return new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    private LinearLayout.LayoutParams topMargin(int dpValue) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(dpValue);
        return lp;
    }

    private GradientDrawable rounded(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private String textOf(EditText et) {
        return et.getText().toString().trim();
    }

    // ------------------------------------------------------------- 常用列表

    private void loadProfiles() {
        profiles = Profiles.load(this);
    }

    private void persistProfiles() {
        Profiles.save(this, profiles);
    }

    /** 首次升级到带常用列表的版本时，把当前填的内容和微信示例存进来。 */
    private void migrateAndSeed(SharedPreferences prefs) {
        if (prefs.getBoolean("profiles_seeded", false)) return;
        String pkg = prefs.getString("package", "").trim();
        String link = prefs.getString("link", "").trim();
        if (!pkg.isEmpty() || !link.isEmpty()) {
            profiles.add(new Profiles.Profile(deriveName(pkg, link), pkg, link));
        }
        profiles.add(new Profiles.Profile("微信示例", "com.tencent.mm", "weixin://"));
        persistProfiles();
        prefs.edit().putBoolean("profiles_seeded", true).apply();
    }

    private void rebuildSavedList() {
        savedTitle.setText("已保存的 NFC（" + profiles.size() + "）");
        savedListLayout.removeAllViews();

        if (profiles.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有保存的。填好包名和链接后点“保存到常用”。");
            empty.setTextSize(14);
            empty.setTextColor(colorSub);
            empty.setPadding(0, dp(8), 0, dp(4));
            savedListLayout.addView(empty);
            return;
        }

        for (int i = 0; i < profiles.size(); i++) {
            final Profiles.Profile p = profiles.get(i);

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(0, dp(10), 0, dp(10));

            ImageView icon = new ImageView(this);
            icon.setImageDrawable(appIcon(p.pkg));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                    dp(42), dp(42));
            iconLp.rightMargin = dp(12);
            item.addView(icon, iconLp);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(this);
            name.setText((p.pinned ? "📌 " : "") + p.name);
            name.setTextSize(15);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setTextColor(colorText);
            name.setSingleLine(true);
            texts.addView(name);
            TextView sub = new TextView(this);
            String subText = p.pkg.isEmpty() ? p.link
                    : (p.link.isEmpty() ? p.pkg : p.pkg + " · " + p.link);
            if (p.useCount > 0) subText += " · 用过 " + p.useCount + " 次";
            sub.setText(subText);
            sub.setTextSize(12);
            sub.setTextColor(colorSub);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(sub);
            item.addView(texts, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            Button go = flat(new Button(this));
            go.setText("模拟");
            go.setTextSize(14);
            go.setTextColor(Color.WHITE);
            go.setAllCaps(false);
            go.setMinHeight(dp(40));
            go.setBackground(pressedState(COLOR_ACCENT, 0xFF0F62D6, 10));
            go.setOnClickListener(v -> {
                fillInputs(p);
                simulateNfc(p.pkg, p.link);
            });
            LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(
                    dp(68), ViewGroup.LayoutParams.WRAP_CONTENT);
            goLp.leftMargin = dp(8);
            item.addView(go, goLp);

            Button more = textButton("⋮", colorSub);
            more.setTextSize(20);
            more.setOnClickListener(v -> showProfileMenu(p, v));
            item.addView(more, new LinearLayout.LayoutParams(
                    dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));

            item.setOnClickListener(v -> {
                fillInputs(p);
                scrollView.smoothScrollTo(0, 0);
                Toast.makeText(this, "已填入：" + p.name,
                        Toast.LENGTH_SHORT).show();
            });
            item.setOnLongClickListener(v -> {
                showProfileMenu(p, v);
                return true;
            });
            savedListLayout.addView(item);

            if (i < profiles.size() - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(colorBorder);
                savedListLayout.addView(divider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
            }
        }
    }

    private void fillInputs(Profiles.Profile p) {
        nameInput.setText(p.name);
        packageInput.setText(p.pkg);
        linkInput.setText(p.link);
    }

    private void saveCurrentProfile() {
        String pkg = textOf(packageInput).replaceAll("\\s+", "");
        String link = normalizeLink(textOf(linkInput).replaceAll("\\s+", ""));
        if (pkg.isEmpty() && link.isEmpty()) {
            Toast.makeText(this, "先填包名或链接", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = textOf(nameInput);
        if (name.isEmpty()) name = deriveName(pkg, link);
        nameInput.setText(name);
        linkInput.setText(link);

        // 同名或同包名+链接的视为更新，不重复添加
        for (Profiles.Profile p : profiles) {
            if (p.name.equals(name)
                    || (p.pkg.equals(pkg) && p.link.equals(link))) {
                p.name = name; p.pkg = pkg; p.link = link;
                persistProfiles();
                rebuildSavedList();
                Toast.makeText(this, "已更新：" + name, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        Profiles.Profile created = new Profiles.Profile(name, pkg, link);
        created.lastUsed = System.currentTimeMillis();
        profiles.add(created);
        persistProfiles();
        rebuildSavedList();
        vibrate(40);
        Toast.makeText(this, "已保存：" + name, Toast.LENGTH_SHORT).show();
    }

    private void confirmDelete(Profiles.Profile p) {
        showPrettyDialog("删除“" + p.name + "”？",
                "删除后不能恢复（导出的备份不受影响）。",
                null, "删除", true, () -> {
                    profiles.remove(p);
                    persistProfiles();
                    rebuildSavedList();
                });
    }

    /** 和界面同色系的圆角弹窗，改名和删除共用。 */
    private void showPrettyDialog(String title, String message,
                                  EditText edit, String confirmText,
                                  boolean danger, Runnable onConfirm) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(20), dp(22), dp(14));
        box.setBackground(rounded(colorCard, colorBorder, 20));

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(colorText);
        box.addView(titleView);

        if (message != null) {
            TextView msg = new TextView(this);
            msg.setText(message);
            msg.setTextSize(14);
            msg.setTextColor(colorSub);
            msg.setPadding(0, dp(8), 0, 0);
            box.addView(msg);
        }
        if (edit != null) {
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(14);
            box.addView(edit, elp);
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, dp(16), 0, 0);
        Button cancel = textButton("取消", colorSub);
        Button confirm = textButton(confirmText,
                danger ? COLOR_DANGER : COLOR_ACCENT);
        confirm.setTypeface(Typeface.DEFAULT_BOLD);
        buttons.addView(cancel, new LinearLayout.LayoutParams(
                dp(76), ViewGroup.LayoutParams.WRAP_CONTENT));
        buttons.addView(confirm, new LinearLayout.LayoutParams(
                dp(76), ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(buttons);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(box).create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            Color.TRANSPARENT));
        }
        cancel.setOnClickListener(v -> dialog.dismiss());
        confirm.setOnClickListener(v -> {
            dialog.dismiss();
            onConfirm.run();
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels
                            * 0.86),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private String deriveName(String pkg, String link) {
        if (pkg.contains("AlipayGphone") || pkg.contains("alipay")) return "支付宝";
        if (pkg.equals("com.tencent.mm")) return "微信";
        if (!pkg.isEmpty()) return pkg;
        Uri uri = Uri.parse(link);
        return uri.getHost() != null ? uri.getHost() : "未命名 NFC";
    }

    // ------------------------------------------------------------- 剪贴板 / 分享

    private void pasteFromClipboard() {
        String text = clipboardText();
        if (text == null || text.trim().isEmpty()) {
            Toast.makeText(this, "剪贴板是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        if (looksLikeBackup(text)) {
            importFromText(text);
            return;
        }
        String link = null;
        Matcher urlMatcher = Pattern.compile(
                "([a-zA-Z][a-zA-Z0-9+.-]*://[^\\s]+)").matcher(text);
        if (urlMatcher.find()) {
            link = urlMatcher.group(1).replaceAll("[)\\]},，。]+$", "");
        }
        String rest = link != null ? text.replace(link, " ") : text;
        String pkg = null;
        // 优先认“包名：xxx”这种明确标注的
        Matcher labeled = Pattern.compile(
                "包名[:：]\\s*([a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+)")
                .matcher(rest);
        if (labeled.find()) {
            pkg = labeled.group(1);
        } else {
            Matcher pkgMatcher = Pattern.compile(
                    "\\b[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+\\b")
                    .matcher(rest);
            while (pkgMatcher.find()) {
                String candidate = pkgMatcher.group();
                // 排除文件名被误认成包名，如 nfc-simulator.apk
                if (!candidate.matches("(?i).*\\.(apk|zip|png|jpg|jpeg|mp4|json|txt)$")) {
                    pkg = candidate;
                    break;
                }
            }
        }

        Matcher nameMatcher = Pattern.compile("名称[:：]\\s*(.+)").matcher(text);
        if (nameMatcher.find()) nameInput.setText(nameMatcher.group(1).trim());
        if (pkg != null) packageInput.setText(pkg);
        if (link != null) linkInput.setText(link);

        if (pkg == null && link == null) {
            Toast.makeText(this, "剪贴板里没找到包名或链接",
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "已从剪贴板填入", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean looksLikeBackup(String text) {
        String t = text.trim();
        return (t.startsWith("[") || t.startsWith("{"))
                && (t.contains("\"link\"") || t.contains("\"pkg\""));
    }

    private void exportProfiles() {
        if (profiles.isEmpty()) {
            Toast.makeText(this, "还没有保存的 NFC", Toast.LENGTH_SHORT).show();
            return;
        }
        JSONArray array = Profiles.toJson(profiles);
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(
                ClipData.newPlainText("NFC 备份", array.toString()));
        Toast.makeText(this, "已复制 " + profiles.size()
                + " 条备份，粘贴保存好即可恢复。备份里含完整链接参数，不要公开分享",
                Toast.LENGTH_LONG).show();
    }

    private void importProfiles() {
        String text = clipboardText();
        if (text == null || !looksLikeBackup(text)) {
            Toast.makeText(this, "先把导出的备份复制到剪贴板，再点导入",
                    Toast.LENGTH_LONG).show();
            return;
        }
        importFromText(text);
    }

    private void importFromText(String text) {
        int added = 0;
        try {
            JSONArray array = text.trim().startsWith("{")
                    ? new JSONArray().put(new JSONObject(text.trim()))
                    : new JSONArray(text.trim());
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                String name = o.optString("name").trim();
                String pkg = o.optString("pkg").replaceAll("\\s+", "");
                String link = normalizeLink(
                        o.optString("link").replaceAll("\\s+", ""));
                if (pkg.isEmpty() && link.isEmpty()) continue;
                if (name.isEmpty()) name = deriveName(pkg, link);
                boolean exists = false;
                for (Profiles.Profile p : profiles) {
                    if (p.pkg.equals(pkg) && p.link.equals(link)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    Profiles.Profile imported =
                            new Profiles.Profile(name, pkg, link);
                    imported.pinned = o.optBoolean("pinned", false);
                    imported.useCount = o.optInt("useCount", 0);
                    imported.lastUsed = o.optLong("lastUsed", 0);
                    profiles.add(imported);
                    added++;
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "备份格式不对，导入失败",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        persistProfiles();
        rebuildSavedList();
        Toast.makeText(this, "导入完成，新增 " + added + " 条",
                Toast.LENGTH_SHORT).show();
    }

    private void shareCurrent() {
        String pkg = textOf(packageInput);
        String link = textOf(linkInput);
        if (pkg.isEmpty() && link.isEmpty()) {
            Toast.makeText(this, "先填包名或链接", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = textOf(nameInput);
        if (name.isEmpty()) name = deriveName(pkg, link);
        shareProfile(name, pkg, link);
    }

    private void shareProfile(String name, String pkg, String link) {
        String text = "名称：" + name + "\n包名：" + pkg + "\n链接：" + link;
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(intent, "分享 NFC"));
    }

    // ------------------------------------------------------------- 长按菜单 / 桌面快捷方式

    private int dialogTheme() {
        return isNight
                ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    private Drawable appIcon(String pkg) {
        if (!pkg.isEmpty()) {
            try {
                return getPackageManager().getApplicationIcon(pkg);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        int resId = getResources().getIdentifier(
                "ic_launcher", "mipmap", getPackageName());
        return getResources().getDrawable(resId);
    }

    private void showProfileMenu(Profiles.Profile p, View anchor) {
        showAnchoredMenu(anchor, 210,
                new MenuItem("▶", "模拟", () -> {
                    fillInputs(p);
                    simulateNfc(p.pkg, p.link);
                }),
                new MenuItem("✏️", "改名", () -> renameProfile(p)),
                new MenuItem("📌", p.pinned ? "取消置顶" : "置顶", () -> {
                    p.pinned = !p.pinned;
                    persistProfiles();
                    rebuildSavedList();
                    Toast.makeText(this, p.pinned
                            ? "已置顶：" + p.name
                            : "已取消置顶：" + p.name,
                            Toast.LENGTH_SHORT).show();
                }),
                new MenuItem("🏠", "放到桌面", () -> pinToDesktop(p)),
                new MenuItem("↗", "分享",
                        () -> shareProfile(p.name, p.pkg, p.link)),
                new MenuItem("🔗", "复制链接",
                        () -> copyToClipboard("跳转链接", p.link)),
                new MenuItem("📦", "复制包名",
                        () -> copyToClipboard("应用包名", p.pkg)),
                MenuItem.danger("🗑", "删除", () -> confirmDelete(p)));
    }

    // ------------------------------------------------------------- 弹出菜单

    private static class MenuItem {
        final String icon, label;
        final Runnable action;
        boolean checked;
        boolean danger;
        boolean dividerBefore;

        MenuItem(String icon, String label, Runnable action) {
            this.icon = icon;
            this.label = label;
            this.action = action;
        }

        static MenuItem danger(String icon, String label, Runnable action) {
            MenuItem item = new MenuItem(icon, label, action);
            item.danger = true;
            item.dividerBefore = true;
            return item;
        }

        MenuItem checked(boolean value) {
            checked = value;
            return this;
        }
    }

    /** 在按钮下方弹出的小菜单，圆角卡片样式，和界面同色系。 */
    private void showAnchoredMenu(View anchor, int widthDp,
                                  MenuItem... items) {
        // 同一时间只允许一个菜单：连点不会叠两个，
        // 再点同一个按钮就是关闭
        if (currentPopup != null && currentPopup.isShowing()) {
            boolean sameAnchor = currentPopupAnchor == anchor;
            currentPopup.dismiss();
            currentPopup = null;
            currentPopupAnchor = null;
            if (sameAnchor) return;
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(colorCard);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), colorBorder);
        content.setBackground(bg);

        PopupWindow popup = new PopupWindow(content, dp(widthDp),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        currentPopup = popup;
        currentPopupAnchor = anchor;
        popup.setOnDismissListener(() -> {
            if (currentPopup == popup) {
                currentPopup = null;
                currentPopupAnchor = null;
            }
        });
        popup.setElevation(dp(10));
        // 估算菜单高度：条目靠下放不下时改到按钮上方弹出
        int menuHeight = dp(12);
        for (MenuItem item : items) {
            menuHeight += dp(42) + (item.dividerBefore ? dp(11) : 0);
        }
        int[] anchorLoc = new int[2];
        anchor.getLocationOnScreen(anchorLoc);
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        // 规则简单明确：条目在屏幕上半部分，菜单显示在下方；
        // 在下半部分，菜单显示在上方
        boolean flipUp = anchorLoc[1] + anchor.getHeight() / 2
                > screenHeight / 2;
        int menuY = flipUp
                ? Math.max(dp(16), anchorLoc[1] - menuHeight - dp(4))
                : anchorLoc[1] + anchor.getHeight() + dp(4);
        int animStyle = getResources().getIdentifier(
                flipUp ? "MenuPopupAnimationUp" : "MenuPopupAnimation",
                "style", getPackageName());
        if (animStyle != 0) popup.setAnimationStyle(animStyle);

        int rowIndex = 0;
        for (MenuItem item : items) {
            if (item.dividerBefore) {
                View divider = new View(this);
                divider.setBackgroundColor(colorBorder);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                dlp.setMargins(dp(10), dp(5), dp(10), dp(5));
                content.addView(divider, dlp);
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            // 无边框：平时透明，按下才有底色
            android.graphics.drawable.StateListDrawable rowBg =
                    new android.graphics.drawable.StateListDrawable();
            GradientDrawable pressed = new GradientDrawable();
            pressed.setColor(colorBg);
            pressed.setCornerRadius(dp(10));
            rowBg.addState(new int[]{android.R.attr.state_pressed}, pressed);
            rowBg.addState(new int[]{},
                    new android.graphics.drawable.ColorDrawable(
                            Color.TRANSPARENT));
            row.setBackground(rowBg);

            TextView label = new TextView(this);
            label.setText(item.label);
            label.setTextSize(14);
            label.setTextColor(item.danger ? COLOR_DANGER : colorText);
            if (item.checked) label.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            if (item.checked) {
                TextView check = new TextView(this);
                check.setText("✓");
                check.setTextSize(15);
                check.setTextColor(COLOR_ACCENT);
                check.setTypeface(Typeface.DEFAULT_BOLD);
                row.addView(check);
            }

            row.setOnClickListener(v -> {
                popup.dismiss();
                item.action.run();
            });
            // 每行依次淡入上浮
            row.setAlpha(0f);
            row.setTranslationY(-dp(6));
            row.animate().alpha(1f).translationY(0)
                    .setStartDelay(rowIndex * 28L)
                    .setDuration(160)
                    .start();
            rowIndex++;
            content.addView(row);
        }
        // 右对齐、贴着按钮弹出；靠下的条目菜单在上方
        int menuX = anchorLoc[0] + anchor.getWidth() - dp(widthDp);
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, menuX, menuY);
    }

    private void renameProfile(Profiles.Profile p) {
        EditText edit = input(p.name, InputType.TYPE_CLASS_TEXT);
        edit.setText(p.name);
        edit.setSelection(p.name.length());
        showPrettyDialog("改名", null, edit, "保存", false, () -> {
            String newName = edit.getText().toString().trim();
            if (newName.isEmpty()) {
                Toast.makeText(this, "名称不能为空",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            p.name = newName;
            persistProfiles();
            rebuildSavedList();
            if (textOf(packageInput).equals(p.pkg)
                    && textOf(linkInput).equals(p.link)) {
                nameInput.setText(newName);
            }
        });
    }

    /** 把一条常用 NFC 放到桌面，点图标直接模拟跳转。 */
    private void pinToDesktop(Profiles.Profile p) {
        Intent intent = new Intent(this, ShortcutActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.putExtra(ShortcutActivity.EXTRA_NAME, p.name);
        intent.putExtra(ShortcutActivity.EXTRA_PKG, p.pkg);
        intent.putExtra(ShortcutActivity.EXTRA_LINK, p.link);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ShortcutManager manager = getSystemService(ShortcutManager.class);
            if (manager != null && manager.isRequestPinShortcutSupported()) {
                ShortcutInfo info = new ShortcutInfo.Builder(this,
                        "nfc_" + (p.pkg + "|" + p.link).hashCode())
                        .setShortLabel(p.name)
                        .setLongLabel(p.name)
                        .setIcon(Icon.createWithBitmap(
                                drawableToBitmap(appIcon(p.pkg))))
                        .setIntent(intent)
                        .build();
                if (manager.requestPinShortcut(info, null)) {
                    Toast.makeText(this,
                            "已请求放到桌面，如弹出确认请点添加",
                            Toast.LENGTH_LONG).show();
                    return;
                }
            }
            Toast.makeText(this, "当前桌面不支持添加快捷方式",
                    Toast.LENGTH_LONG).show();
            return;
        }

        // Android 8 以下的老式广播方式
        Intent shortcut = new Intent(
                "com.android.launcher.action.INSTALL_SHORTCUT");
        shortcut.putExtra(Intent.EXTRA_SHORTCUT_NAME, p.name);
        shortcut.putExtra(Intent.EXTRA_SHORTCUT_INTENT, intent);
        shortcut.putExtra(Intent.EXTRA_SHORTCUT_ICON,
                drawableToBitmap(appIcon(p.pkg)));
        shortcut.putExtra("duplicate", false);
        sendBroadcast(shortcut);
        Toast.makeText(this, "已请求放到桌面", Toast.LENGTH_SHORT).show();
    }

    private Bitmap drawableToBitmap(Drawable drawable) {
        int size = dp(72);
        Bitmap bitmap = Bitmap.createBitmap(
                size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, size, size);
        drawable.draw(canvas);
        return bitmap;
    }

    private String clipboardText() {
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null || !clipboard.hasPrimaryClip()) return null;
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        return cs != null ? cs.toString() : null;
    }

    private void copyToClipboard(String label, String text) {
        if (TextUtils.isEmpty(text)) {
            Toast.makeText(this, label + "是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
        Toast.makeText(this, "已复制" + label, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------- NFC 读取 / 写入

    private void updateNfcStatus() {
        if (nfcAdapter == null) {
            statusText.setText("这台手机不支持 NFC，只能使用模拟跳转功能。");
        } else if (!nfcAdapter.isEnabled()) {
            statusText.setText("NFC 已关闭，点这里去设置里打开。");
            statusText.setOnClickListener(v ->
                    startActivity(new Intent(Settings.ACTION_NFC_SETTINGS)));
        } else {
            statusText.setText("NFC 已开启 · 读取、模拟、保存、写入都在这一个页面");
            statusText.setOnClickListener(null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateNfcStatus();
        if (nfcAdapter == null) return;

        Intent intent = new Intent(this, getClass())
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent pendingIntent =
                PendingIntent.getActivity(this, 0, intent, flags);

        IntentFilter[] filters = new IntentFilter[]{
                new IntentFilter(NfcAdapter.ACTION_NDEF_DISCOVERED),
                new IntentFilter(NfcAdapter.ACTION_TECH_DISCOVERED),
                new IntentFilter(NfcAdapter.ACTION_TAG_DISCOVERED)
        };
        try {
            filters[0].addDataType("*/*");
        } catch (IntentFilter.MalformedMimeTypeException ignored) {
        }
        nfcAdapter.enableForegroundDispatch(this, pendingIntent, filters, null);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (currentPopup != null && currentPopup.isShowing()) {
            currentPopup.dismiss();
        }
        if (nfcAdapter != null) {
            nfcAdapter.disableForegroundDispatch(this);
        }
        // 离开页面就取消写入模式，避免回来贴标签时误写入覆盖
        if (writeMode) {
            writeMode = false;
            if (writeButton != null) updateWriteButton();
        }
        saveInputs();
    }

    private void saveInputs() {
        getSharedPreferences("nfc_sim", MODE_PRIVATE).edit()
                .putString("name", textOf(nameInput))
                .putString("package", textOf(packageInput))
                .putString("link", textOf(linkInput))
                .apply();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleNfcIntent(intent);
    }

    private void handleNfcIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!NfcAdapter.ACTION_NDEF_DISCOVERED.equals(action)
                && !NfcAdapter.ACTION_TECH_DISCOVERED.equals(action)
                && !NfcAdapter.ACTION_TAG_DISCOVERED.equals(action)) {
            return;
        }

        Tag tag = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG);

        // 刚写入成功时标签还贴着，系统可能立刻再分发一次读取意图，
        // 短时间内忽略，免得“写入成功”提示被读取结果覆盖。
        if (!writeMode
                && System.currentTimeMillis() - lastWriteAt < 3000) {
            return;
        }

        if (writeMode && tag != null) {
            writeMode = false;
            updateWriteButton();
            writeTag(tag);
            return;
        }

        StringBuilder sb = new StringBuilder();
        String foundPackage = null;
        String foundLink = null;

        if (tag != null && tag.getId() != null) {
            sb.append("标签 ID：").append(toHex(tag.getId())).append("\n");
            sb.append("支持的技术：")
                    .append(Arrays.toString(tag.getTechList())).append("\n\n");
        }

        Parcelable[] rawMessages =
                intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES);
        if (rawMessages == null || rawMessages.length == 0) {
            sb.append("这张标签里没有 NDEF 数据（可能是空白卡或门禁卡）。");
            resultText.setText(sb.toString());
            vibrate(60);
            return;
        }

        for (Parcelable raw : rawMessages) {
            NdefMessage message = (NdefMessage) raw;
            for (NdefRecord record : message.getRecords()) {
                String type = new String(record.getType(),
                        Charset.forName("US-ASCII"));

                if (record.getTnf() == NdefRecord.TNF_EXTERNAL_TYPE
                        && "android.com:pkg".equals(type)) {
                    String pkgRecord = new String(record.getPayload(),
                            Charset.forName("UTF-8")).trim();
                    if (foundPackage == null) foundPackage = pkgRecord;
                    sb.append("应用包名（AAR）：").append(pkgRecord).append("\n");
                } else if (record.toUri() != null) {
                    if (foundLink == null) {
                        foundLink = record.toUri().toString();
                    }
                    sb.append("跳转链接（URI）：")
                            .append(record.toUri()).append("\n");
                } else if (record.getTnf() == NdefRecord.TNF_WELL_KNOWN
                        && Arrays.equals(record.getType(), NdefRecord.RTD_TEXT)) {
                    String text = decodeText(record);
                    sb.append("文本：").append(text).append("\n");
                    if (foundLink == null && (text.startsWith("http://")
                            || text.startsWith("https://"))) {
                        foundLink = text.trim();
                    }
                } else {
                    sb.append("其他记录：TNF=").append(record.getTnf())
                            .append("，类型=").append(type)
                            .append("，内容=").append(new String(
                                    record.getPayload(), Charset.forName("UTF-8")))
                            .append("\n");
                }
            }
        }

        if (foundPackage != null) packageInput.setText(foundPackage);
        if (foundLink != null) linkInput.setText(foundLink);
        if (foundPackage != null || foundLink != null) {
            // 内容换了，名称也跟着换，避免留着上一条的名字
            nameInput.setText(deriveName(
                    foundPackage != null ? foundPackage : "",
                    foundLink != null ? foundLink : ""));
            sb.append("\n已自动填入上面，点“模拟 NFC”跳转，或“保存到常用”存起来。");
            scrollView.smoothScrollTo(0, 0);
        }
        resultText.setText(sb.toString());
        vibrate(60);
    }

    private String decodeText(NdefRecord record) {
        byte[] payload = record.getPayload();
        if (payload.length == 0) return "";
        int languageLength = payload[0] & 0x3F;
        if (payload.length <= 1 + languageLength) return "";
        boolean utf16 = (payload[0] & 0x80) != 0;
        Charset charset = Charset.forName(utf16 ? "UTF-16" : "UTF-8");
        return new String(payload, 1 + languageLength,
                payload.length - 1 - languageLength, charset);
    }

    private String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02X", b));
        return sb.toString();
    }

    // ---- 写入标签

    private void toggleWriteMode() {
        if (nfcAdapter == null) {
            Toast.makeText(this, "这台手机不支持 NFC", Toast.LENGTH_SHORT).show();
            return;
        }
        String pkg = textOf(packageInput).replaceAll("\\s+", "");
        String link = normalizeLink(textOf(linkInput).replaceAll("\\s+", ""));
        if (!writeMode && pkg.isEmpty() && link.isEmpty()) {
            Toast.makeText(this, "先填要写入的包名或链接",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        writeMode = !writeMode;
        updateWriteButton();
        if (writeMode) {
            resultText.setText("写入模式已开启：把空白 NFC 标签贴到手机背面，不要移动，直到提示完成。");
        }
    }

    private void updateWriteButton() {
        writeButton.setText(writeMode
                ? "等待贴标签…（点这里取消）"
                : "把当前内容写入 NFC 标签");
        writeButton.setTextColor(writeMode ? Color.WHITE : colorText);
        writeButton.setBackground(writeMode
                ? rounded(COLOR_DANGER, COLOR_DANGER, 10)
                : rounded(colorBg, colorBorder, 10));
    }

    private void writeTag(Tag tag) {
        String pkg = textOf(packageInput).replaceAll("\\s+", "");
        String link = normalizeLink(textOf(linkInput).replaceAll("\\s+", ""));

        List<NdefRecord> records = new ArrayList<>();
        try {
            if (!link.isEmpty()) {
                records.add(NdefRecord.createUri(Uri.parse(link)));
            }
            if (!pkg.isEmpty()) {
                records.add(NdefRecord.createApplicationRecord(pkg));
            }
        } catch (IllegalArgumentException e) {
            resultText.setText("写入失败：链接格式不合法。");
            return;
        }
        if (records.isEmpty()) {
            resultText.setText("写入失败：包名和链接都是空的。");
            return;
        }
        NdefMessage message = new NdefMessage(
                records.toArray(new NdefRecord[0]));
        int size = message.toByteArray().length;

        try {
            Ndef ndef = Ndef.get(tag);
            if (ndef != null) {
                ndef.connect();
                try {
                    if (!ndef.isWritable()) {
                        resultText.setText("写入失败：这张标签是只读的。");
                        return;
                    }
                    if (ndef.getMaxSize() < size) {
                        resultText.setText("写入失败：标签容量不够，需要 "
                                + size + " 字节，标签只有 "
                                + ndef.getMaxSize() + " 字节。");
                        return;
                    }
                    ndef.writeNdefMessage(message);
                } finally {
                    try { ndef.close(); } catch (IOException ignored) { }
                }
            } else {
                NdefFormatable formatable = NdefFormatable.get(tag);
                if (formatable == null) {
                    resultText.setText("写入失败：这张标签不支持 NDEF 写入。");
                    return;
                }
                formatable.connect();
                try {
                    formatable.format(message);
                } finally {
                    try { formatable.close(); } catch (IOException ignored) { }
                }
            }
            resultText.setText("写入成功 ✓\n包名：" + pkg + "\n链接：" + link
                    + "\n以后贴这张标签就会跳到对应应用。");
            lastWriteAt = System.currentTimeMillis();
            vibrate(120);
        } catch (IOException | FormatException e) {
            resultText.setText("写入失败：" + e.getMessage()
                    + "\n贴标签时不要移动，再试一次。");
        }
    }

    // ------------------------------------------------------------- 模拟跳转

    private String normalizeLink(String link) {
        return NfcJump.normalizeLink(link);
    }

    /** 模拟贴了一张 NFC 标签，核心逻辑在 NfcJump 里。 */
    private void simulateNfc(String pkgRaw, String linkRaw) {
        // 防连点：短时间内重复点击只跳一次
        long now = System.currentTimeMillis();
        if (now - lastSimulateAt < 800) return;
        lastSimulateAt = now;

        String pkg = pkgRaw.replaceAll("\\s+", "");
        String link = normalizeLink(linkRaw.replaceAll("\\s+", ""));
        if (pkg.isEmpty() && link.isEmpty()) {
            Toast.makeText(this, "先填包名或跳转链接", Toast.LENGTH_SHORT).show();
            return;
        }

        StringBuilder log = new StringBuilder("模拟跳转尝试：\n");
        int result = NfcJump.simulate(this, pkg, link, log);
        resultText.setText(log.toString());

        if (result == NfcJump.RESULT_OK) {
            // 记录使用次数并按常用程度重新排序
            Profiles.recordUse(this, pkg, link);
            profiles = Profiles.load(this);
            rebuildSavedList();
        } else if (result == NfcJump.RESULT_MARKET) {
            Toast.makeText(this, "该应用未安装，已打开应用商店",
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "打不开：应用未安装，或链接不被任何应用支持",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void vibrate(long ms) {
        try {
            Vibrator vibrator =
                    (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(
                        ms, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(ms);
            }
        } catch (Exception ignored) {
        }
    }
}
