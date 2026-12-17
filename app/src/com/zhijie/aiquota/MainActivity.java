package com.zhijie.aiquota;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private Ui.RingView ring;
    private TextView statusText;
    private LinearLayout windowsBox;
    private Button loginBtn;
    private Button floatBtn;
    private Button logoutBtn;
    private LinearLayout loginCard;
    private TextView codeText;
    private TextView loginStatus;
    private String currentUserCode = "";
    private volatile boolean loginCancelled = false;
    private volatile Api.BrowserLogin browserLogin;
    private String pendingAuthUrl = "";
    private boolean pendingFloatStart = false;

    private EditText manual5hPct, manual5hHours, manualWeekPct, manualWeekDays;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (windowsBox != null) Ui.tickCountdowns(windowsBox);
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        refreshUi();
        handler.post(ticker);
        if (Store.isLoggedIn(this)) refreshUsage(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
        if (pendingFloatStart && FloatService.canOverlay(this)) {
            pendingFloatStart = false;
            startFloat();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        loginCancelled = true;
        executor.shutdownNow();
        super.onDestroy();
    }

    // ---------- UI ----------
    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 20), Ui.dp(this, 28), Ui.dp(this, 20), Ui.dp(this, 36));
        scroll.addView(root);

        root.addView(Ui.text(this, "AI 额度悬浮助手", 26, Ui.TEXT, true));
        TextView sub = Ui.text(this, "像手机电池百分比一样，一眼看 ChatGPT 还剩多少、多久恢复。",
                14, Ui.MUTED, false);
        sub.setPadding(0, Ui.dp(this, 6), 0, 0);
        root.addView(sub);

        LinearLayout hero = Ui.card(this);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        ring = new Ui.RingView(this);
        int ringSize = Ui.dp(this, 156);
        ring.setLayoutParams(new LinearLayout.LayoutParams(ringSize, ringSize));
        hero.addView(ring);
        statusText = Ui.text(this, "", 14, Ui.MUTED, false);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, Ui.dp(this, 12), 0, 0);
        hero.addView(statusText);
        windowsBox = new LinearLayout(this);
        windowsBox.setOrientation(LinearLayout.VERTICAL);
        windowsBox.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        hero.addView(windowsBox);
        root.addView(hero);

        loginBtn = Ui.button(this, "登录 ChatGPT", true);
        loginBtn.setOnClickListener(v -> startBrowserLogin());
        root.addView(loginBtn);

        Button deviceLoginBtn = Ui.button(this, "设备代码登录（备用）", false);
        deviceLoginBtn.setOnClickListener(v -> startLogin());
        root.addView(deviceLoginBtn);

        Button refreshBtn = Ui.button(this, "刷新额度", false);
        refreshBtn.setOnClickListener(v -> refreshUsage(true));
        root.addView(refreshBtn);

        floatBtn = Ui.button(this, "开启悬浮球", false);
        floatBtn.setOnClickListener(v -> toggleFloat());
        root.addView(floatBtn);

        loginCard = Ui.card(this);
        loginCard.setVisibility(View.GONE);
        loginCard.addView(Ui.text(this, "在浏览器里输入这个验证码", 16, Ui.TEXT, true));
        codeText = Ui.text(this, "", 34, Ui.GREEN, true);
        codeText.setTypeface(Typeface.MONOSPACE);
        codeText.setGravity(Gravity.CENTER);
        codeText.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        loginCard.addView(codeText);
        loginStatus = Ui.text(this,
                "1. 点下方按钮打开验证页并登录 ChatGPT\n2. 输入上面的验证码并确认\n3. 回到这里，等它自动完成（15分钟内有效）",
                14, Ui.MUTED, false);
        loginCard.addView(loginStatus);
        Button openVerify = Ui.button(this, "打开验证页", true);
        openVerify.setOnClickListener(v -> openUrl(pendingAuthUrl.isEmpty()
                ? "https://auth.openai.com/codex/device" : pendingAuthUrl));
        loginCard.addView(openVerify);
        Button openSecurity = Ui.button(this, "打开 ChatGPT 安全设置（开设备代码登录）", false);
        openSecurity.setOnClickListener(v -> openUrl("https://chatgpt.com/settings/security"));
        loginCard.addView(openSecurity);
        Button copyCode = Ui.button(this, "复制验证码", false);
        copyCode.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("code", currentUserCode));
            Toast.makeText(this, "验证码已复制", Toast.LENGTH_SHORT).show();
        });
        loginCard.addView(copyCode);
        Button cancelLogin = Ui.button(this, "取消登录", false);
        cancelLogin.setOnClickListener(v -> {
            loginCancelled = true;
            if (browserLogin != null) browserLogin.cancel();
            loginCard.setVisibility(View.GONE);
            loginBtn.setEnabled(true);
        });
        loginCard.addView(cancelLogin);
        root.addView(loginCard);

        // Manual fallback
        LinearLayout manual = Ui.card(this);
        manual.addView(Ui.text(this, "手动同步（登录不了时用）", 16, Ui.TEXT, true));
        TextView manualHint = Ui.text(this,
                "在 ChatGPT 设置 → Usage 里看两个剩余百分比和恢复时间，填进来即可。悬浮球照样显示，倒计时本地走。",
                13, Ui.MUTED, false);
        manualHint.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        manual.addView(manualHint);
        manual5hPct = input("5小时剩余 %（如 72）");
        manual5hHours = input("5小时几小时后恢复（如 2.5）");
        manualWeekPct = input("每周剩余 %（如 41）");
        manualWeekDays = input("每周几天后恢复（如 3.5）");
        manual.addView(manual5hPct);
        manual.addView(manual5hHours);
        manual.addView(manualWeekPct);
        manual.addView(manualWeekDays);
        Button saveManual = Ui.button(this, "保存手动额度", false);
        saveManual.setOnClickListener(v -> saveManual());
        manual.addView(saveManual);
        Button openUsage = Ui.button(this, "打开官方用量页", false);
        openUsage.setOnClickListener(v -> openUrl("https://chatgpt.com/settings/usage"));
        manual.addView(openUsage);
        root.addView(manual);

        logoutBtn = Ui.button(this, "退出登录并清除本机令牌", false);
        logoutBtn.setOnClickListener(v -> {
            loginCancelled = true;
            Store.clearTokens(this);
            Store.clearSnapshot(this);
            if (FloatService.instance != null) FloatService.instance.reload();
            refreshUi();
            Toast.makeText(this, "已退出，令牌已清除", Toast.LENGTH_SHORT).show();
        });
        root.addView(logoutBtn);

        TextView note = Ui.text(this,
                "说明：额度数据走 Codex 同款的只读用量接口（非公开接口，可能随官方改版失效）。"
                        + "登录令牌只加密保存在这台手机上，本 App 只读剩余额度和恢复时间，不发消息、不消耗额度。"
                        + "Plus 同时受 5 小时和每周两个窗口限制，悬浮球显示的是两者中更低的那个百分比。"
                        + "普通 Instant 文字聊天不扣额度，所以聊再多百分比也不会掉；会话里用了更高推理、进阶模型、语音、生图等，才会扣这份额度并反映到这里。"
                        + "如果刷新失败，先确认手机当前网络能打开 chatgpt.com。",
                12, Ui.MUTED, false);
        note.setPadding(0, Ui.dp(this, 18), 0, 0);
        root.addView(note);

        setContentView(scroll);
    }

    private EditText input(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Ui.MUTED);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(15);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setBackground(Ui.rounded(Ui.CARD2, 12, this));
        e.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        e.setLayoutParams(lp);
        return e;
    }

    private void refreshUi() {
        JSONObject snap = Store.snapshot(this);
        int left = Store.bottleneckLeft(snap);
        ring.setLeft(left, "AI额度");
        boolean loggedIn = Store.isLoggedIn(this);
        String plan = snap == null ? Store.plan(this) : snap.optString("plan", Store.plan(this));
        StringBuilder status = new StringBuilder();
        if (loggedIn) {
            status.append(Ui.planLabel(plan));
            String email = Store.email(this);
            if (!email.isEmpty()) status.append(" · ").append(email);
        } else if (snap != null) {
            status.append("手动同步模式（未登录）");
        } else {
            status.append("还没登录，先登录或手动同步一次");
        }
        if (snap != null) {
            status.append("\n").append(Ui.updatedLabel(snap.optLong("updatedAt", 0)));
            if (snap.optBoolean("limitReached", false)) status.append(" · 当前已达上限");
        }
        statusText.setText(status.toString());
        loginBtn.setText(loggedIn ? "重新登录 ChatGPT" : "登录 ChatGPT");
        logoutBtn.setVisibility(loggedIn ? View.VISIBLE : View.GONE);
        floatBtn.setText(FloatService.isRunning() ? "关闭悬浮球" : "开启悬浮球");

        windowsBox.removeAllViews();
        if (snap != null) {
            JSONArray windows = snap.optJSONArray("windows");
            if (windows != null) {
                for (int i = 0; i < windows.length(); i++) {
                    JSONObject w = windows.optJSONObject(i);
                    if (w == null) continue;
                    windowsBox.addView(Ui.windowRow(this, w.optString("label", "额度"),
                            w.optInt("left", 0), w.optLong("resetAt", 0)));
                }
            }
            JSONArray extraWindows = snap.optJSONArray("extraWindows");
            if (extraWindows != null) {
                for (int i = 0; i < extraWindows.length(); i++) {
                    JSONObject w = extraWindows.optJSONObject(i);
                    if (w == null) continue;
                    windowsBox.addView(Ui.windowRow(this, w.optString("label", "额度"),
                            w.optInt("left", 0), w.optLong("resetAt", 0)));
                }
            }
            int resetCredits = snap.optInt("resetCredits", 0);
            if (resetCredits > 0) {
                TextView t = Ui.text(this, "可用重置次数 " + resetCredits + " 次", 13, Ui.AMBER, false);
                t.setPadding(0, Ui.dp(this, 10), 0, 0);
                windowsBox.addView(t);
            }
        }
    }

    // ---------- actions ----------
    private void startBrowserLogin() {
        loginCancelled = false;
        pendingAuthUrl = "";
        loginBtn.setEnabled(false);
        loginCard.setVisibility(View.VISIBLE);
        codeText.setTextSize(20);
        codeText.setText("浏览器登录");
        loginStatus.setText("正在打开浏览器登录页…在浏览器里登录 ChatGPT 并确认，完成后会自动回到本 App。");
        executor.execute(() -> {
            try {
                Api.BrowserLogin login = Api.startBrowserLogin();
                browserLogin = login;
                handler.post(() -> {
                    pendingAuthUrl = login.url;
                    loginStatus.setText("已打开浏览器：在里面登录你的 ChatGPT Plus 账号并确认授权。\n"
                            + "完成后页面会提示登录成功，切回本 App 即可，不用输验证码。\n\n等待浏览器确认…");
                    openUrl(login.url);
                });
                Api.completeBrowserLogin(this, login);
                JSONObject snap = null;
                String fetchError = null;
                try { snap = Api.fetchUsage(this); }
                catch (Exception e) { fetchError = e.getMessage(); }
                if (snap != null) Store.saveSnapshot(this, snap);
                final String err = fetchError;
                handler.post(() -> {
                    loginCard.setVisibility(View.GONE);
                    loginBtn.setEnabled(true);
                    if (FloatService.instance != null) FloatService.instance.reload();
                    refreshUi();
                    Toast.makeText(this, err == null
                                    ? "登录成功，额度已更新"
                                    : "登录成功，但额度拉取失败：" + err,
                            Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                if (loginCancelled) return;
                handler.post(() -> {
                    loginBtn.setEnabled(true);
                    loginStatus.setText("浏览器登录失败：" + e.getMessage()
                            + "\n\n可以再试一次，或用下方备用方式：设备代码登录（需先在安全设置里开启）、手动同步。");
                    Toast.makeText(this, "登录失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            } finally {
                browserLogin = null;
            }
        });
    }

    private void startLogin() {
        loginCancelled = false;
        pendingAuthUrl = "";
        codeText.setTextSize(34);
        loginBtn.setEnabled(false);
        loginCard.setVisibility(View.VISIBLE);
        codeText.setText("获取中…");
        loginStatus.setText("正在向 OpenAI 申请设备验证码…");
        executor.execute(() -> {
            try {
                JSONObject dc = Api.requestDeviceCode();
                String deviceAuthId = dc.optString("device_auth_id", "");
                String userCode = dc.optString("user_code", dc.optString("usercode", ""));
                long intervalSec = 5;
                try { intervalSec = Long.parseLong(dc.optString("interval", "5")); }
                catch (Exception ignored) {}
                if (intervalSec < 2) intervalSec = 2;
                if (deviceAuthId.isEmpty() || userCode.isEmpty())
                    throw new Exception("申请验证码失败：返回内容不完整。");
                handler.post(() -> {
                    currentUserCode = userCode;
                    codeText.setText(userCode);
                    loginStatus.setText("1. 点下方按钮打开验证页并登录 ChatGPT\n"
                            + "2. 输入上面的验证码并确认\n"
                            + "3. 回到这里，等它自动完成（15分钟内有效）\n\n等待你在浏览器确认…");
                });
                long deadline = System.currentTimeMillis() + 15 * 60 * 1000L;
                while (!loginCancelled && System.currentTimeMillis() < deadline) {
                    Thread.sleep(intervalSec * 1000L);
                    if (loginCancelled) return;
                    JSONObject tok = Api.pollDeviceToken(deviceAuthId, userCode);
                    if (tok == null) continue;
                    String authCode = tok.optString("authorization_code", "");
                    String verifier = tok.optString("code_verifier", "");
                    if (authCode.isEmpty()) throw new Exception("授权返回不完整，请重新登录。");
                    Api.exchangeAndSave(this, authCode, verifier);
                    JSONObject snap = null;
                    String fetchError = null;
                    try { snap = Api.fetchUsage(this); }
                    catch (Exception e) { fetchError = e.getMessage(); }
                    if (snap != null) Store.saveSnapshot(this, snap);
                    final String err = fetchError;
                    handler.post(() -> {
                        loginCard.setVisibility(View.GONE);
                        loginBtn.setEnabled(true);
                        if (FloatService.instance != null) FloatService.instance.reload();
                        refreshUi();
                        Toast.makeText(this, err == null
                                        ? "登录成功，额度已更新"
                                        : "登录成功，但额度拉取失败：" + err,
                                Toast.LENGTH_LONG).show();
                    });
                    return;
                }
                if (!loginCancelled) throw new Exception("验证码已过期（15分钟），请重新登录。");
            } catch (Exception e) {
                if (loginCancelled) return;
                handler.post(() -> {
                    loginBtn.setEnabled(true);
                    loginStatus.setText("登录失败：" + e.getMessage()
                            + "\n\n如果提示没开启设备代码登录：点下方「打开 ChatGPT 安全设置」，"
                            + "在「账户安全与登录」页滑到底部「应用安全」，打开「为 Codex、Excel、PowerPoint 和 Word 启用设备代码登录」，"
                            + "然后回 App 取消这次登录，重新点登录拿新验证码。");
                    Toast.makeText(this, "登录失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void refreshUsage(boolean toastResult) {
        if (!Store.isLoggedIn(this)) {
            if (toastResult) Toast.makeText(this, "还没登录。登录后才能自动刷新，或用手动同步。",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        executor.execute(() -> {
            try {
                JSONObject snap = Api.fetchUsage(this);
                Store.saveSnapshot(this, snap);
                handler.post(() -> {
                    if (FloatService.instance != null) FloatService.instance.reload();
                    refreshUi();
                    if (toastResult) Toast.makeText(this, "额度已更新", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                handler.post(() -> {
                    if (toastResult) Toast.makeText(this, "刷新失败：" + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void saveManual() {
        int pct5 = Ui.parseIntSafe(manual5hPct.getText().toString(), -1);
        int pctW = Ui.parseIntSafe(manualWeekPct.getText().toString(), -1);
        if (pct5 < 0 && pctW < 0) {
            Toast.makeText(this, "至少填一个剩余百分比", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject snap = new JSONObject();
            snap.put("plan", Store.plan(this));
            snap.put("email", Store.email(this));
            snap.put("source", "manual");
            snap.put("updatedAt", System.currentTimeMillis());
            JSONArray windows = new JSONArray();
            long now = System.currentTimeMillis();
            if (pct5 >= 0) {
                double hours = Ui.parseDoubleSafe(manual5hHours.getText().toString(), 5);
                JSONObject w = new JSONObject();
                w.put("label", "5小时额度");
                w.put("left", Ui.clampPct(pct5));
                w.put("resetAt", now + (long) (hours * 3600 * 1000));
                w.put("windowSeconds", 18000);
                windows.put(w);
            }
            if (pctW >= 0) {
                double days = Ui.parseDoubleSafe(manualWeekDays.getText().toString(), 7);
                JSONObject w = new JSONObject();
                w.put("label", "每周额度");
                w.put("left", Ui.clampPct(pctW));
                w.put("resetAt", now + (long) (days * 24 * 3600 * 1000));
                w.put("windowSeconds", 604800);
                windows.put(w);
            }
            snap.put("windows", windows);
            Store.saveSnapshot(this, snap);
            if (FloatService.instance != null) FloatService.instance.reload();
            refreshUi();
            Toast.makeText(this, "手动额度已保存", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleFloat() {
        if (FloatService.isRunning()) {
            FloatService.stop(this);
            handler.postDelayed(this::refreshUi, 300);
            return;
        }
        if (!FloatService.canOverlay(this)) {
            pendingFloatStart = true;
            Toast.makeText(this, "先允许「显示在其他应用上层」，回来会自动开启悬浮球",
                    Toast.LENGTH_LONG).show();
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
            return;
        }
        startFloat();
    }

    private void startFloat() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
        Intent i = new Intent(this, FloatService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
        else startService(i);
        handler.postDelayed(this::refreshUi, 400);
        Toast.makeText(this, "悬浮球已开启，拖动可移动，点开看详情", Toast.LENGTH_SHORT).show();
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, "打不开浏览器：" + url, Toast.LENGTH_LONG).show();
        }
    }
}
