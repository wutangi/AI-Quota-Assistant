package com.zhijie.aiquota;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Draggable battery-style floating ball; tap expands the quota panel. */
public class FloatService extends Service {
    static FloatService instance;

    private WindowManager wm;
    private Ui.RingView ball;
    private WindowManager.LayoutParams ballParams;
    private Ui.SliderView slider;
    private WindowManager.LayoutParams sliderParams;
    private boolean docked = false;
    private boolean dockLeft = false;
    private ValueAnimator animator;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelParams;
    private boolean panelShown = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private boolean refreshing = false;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (panelShown && panel != null) Ui.tickCountdowns(panel);
            handler.postDelayed(this, 1000);
        }
    };

    private final Runnable dockRunnable = () -> dockToEdge(null);

    private final Runnable autoRefresh = new Runnable() {
        @Override public void run() {
            refresh(false);
            handler.postDelayed(this, 5 * 60 * 1000L);
        }
    };

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        startForeground(1, buildNotification());
        showBall();
        reload();
        handler.post(ticker);
        handler.postDelayed(autoRefresh, 5 * 60 * 1000L);
        refresh(false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        reload();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        hidePanel();
        if (animator != null) animator.cancel();
        if (slider != null) {
            try { wm.removeView(slider); } catch (Exception ignored) {}
            slider = null;
        }
        if (ball != null) {
            try { wm.removeView(ball); } catch (Exception ignored) {}
            ball = null;
        }
        if (instance == this) instance = null;
        super.onDestroy();
    }

    static boolean isRunning() { return instance != null; }

    static void stop(Context c) {
        c.stopService(new Intent(c, FloatService.class));
    }

    // ---------- ball ----------
    private void showBall() {
        ball = new Ui.RingView(this);
        int size = Ui.dp(this, 68);
        ballParams = overlayParams(size, size);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        ballParams.x = screenW - size - Ui.dp(this, 10);
        ballParams.y = Ui.dp(this, 180);
        ball.setOnTouchListener(new DragListener());
        wm.addView(ball, ballParams);
        scheduleDock();
    }

    // ---------- edge slider dock ----------
    private void scheduleDock() {
        handler.removeCallbacks(dockRunnable);
        if (!panelShown && !docked) handler.postDelayed(dockRunnable, 4000);
    }

    private void cancelDock() {
        handler.removeCallbacks(dockRunnable);
    }

    private void dockToEdge(Boolean forceLeft) {
        if (panelShown || docked || ball == null) return;
        cancelDock();
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int size = Ui.dp(this, 68);
        dockLeft = forceLeft != null ? forceLeft : ballParams.x + size / 2 < screenW / 2;
        int targetX = dockLeft ? -size + Ui.dp(this, 14) : screenW - Ui.dp(this, 14);
        animateBallX(targetX, this::showSlider);
    }

    private void showSlider() {
        if (ball == null) return;
        int centerY = ballParams.y + Ui.dp(this, 34);
        try { wm.removeView(ball); } catch (Exception ignored) {}
        ball = null;
        docked = true;
        slider = new Ui.SliderView(this);
        int w = Ui.dp(this, 28), h = Ui.dp(this, 96);
        sliderParams = overlayParams(w, h);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        sliderParams.x = dockLeft ? 0 : screenW - w;
        sliderParams.y = Math.max(Ui.dp(this, 24),
                Math.min(centerY - h / 2, screenH - h - Ui.dp(this, 24)));
        slider.setLeft(Store.bottleneckLeft(Store.snapshot(this)), dockLeft);
        slider.setOnTouchListener(new SliderListener());
        wm.addView(slider, sliderParams);
    }

    private void expandFromSlider() {
        if (!docked || slider == null) return;
        int centerY = sliderParams.y + Ui.dp(this, 48);
        try { wm.removeView(slider); } catch (Exception ignored) {}
        slider = null;
        docked = false;
        int size = Ui.dp(this, 68);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        ball = new Ui.RingView(this);
        ballParams = overlayParams(size, size);
        ballParams.x = dockLeft ? -size + Ui.dp(this, 14) : screenW - Ui.dp(this, 14);
        ballParams.y = Math.max(0, centerY - size / 2);
        ball.setLeft(Store.bottleneckLeft(Store.snapshot(this)), "AI额度");
        ball.setOnTouchListener(new DragListener());
        wm.addView(ball, ballParams);
        int targetX = dockLeft ? Ui.dp(this, 8) : screenW - size - Ui.dp(this, 8);
        animateBallX(targetX, this::scheduleDock);
    }

    private void animateBallX(int targetX, Runnable done) {
        if (animator != null) animator.cancel();
        int startX = ballParams.x;
        animator = ValueAnimator.ofInt(startX, targetX);
        animator.setDuration(260);
        animator.addUpdateListener(a -> {
            if (ball == null) return;
            ballParams.x = (Integer) a.getAnimatedValue();
            try { wm.updateViewLayout(ball, ballParams); } catch (Exception ignored) {}
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { done.run(); }
        });
        animator.start();
    }

    private final class SliderListener implements View.OnTouchListener {
        private int startY;
        private float touchX, touchY;
        private long downAt;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    startY = sliderParams.y;
                    touchX = e.getRawX();
                    touchY = e.getRawY();
                    downAt = System.currentTimeMillis();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = Math.round(e.getRawX() - touchX);
                    int dy = Math.round(e.getRawY() - touchY);
                    if (Math.abs(dx) > Ui.dp(FloatService.this, 6)
                            || Math.abs(dy) > Ui.dp(FloatService.this, 6)) moved = true;
                    if (!moved) return true;
                    boolean pullIn = dockLeft ? dx > Ui.dp(FloatService.this, 24)
                            : dx < -Ui.dp(FloatService.this, 24);
                    if (pullIn) {
                        expandFromSlider();
                        return true;
                    }
                    int screenH = getResources().getDisplayMetrics().heightPixels;
                    sliderParams.y = Math.max(Ui.dp(FloatService.this, 24),
                            Math.min(startY + dy, screenH - Ui.dp(FloatService.this, 120)));
                    try { wm.updateViewLayout(slider, sliderParams); } catch (Exception ignored) {}
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (!moved && System.currentTimeMillis() - downAt < 400) expandFromSlider();
                    return true;
                default:
                    return false;
            }
        }
    }

    private WindowManager.LayoutParams overlayParams(int w, int h) {
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                w, h, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        return p;
    }

    private final class DragListener implements View.OnTouchListener {
        private int startX, startY;
        private float touchX, touchY;
        private long downAt;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    cancelDock();
                    startX = ballParams.x;
                    startY = ballParams.y;
                    touchX = e.getRawX();
                    touchY = e.getRawY();
                    downAt = System.currentTimeMillis();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = Math.round(e.getRawX() - touchX);
                    int dy = Math.round(e.getRawY() - touchY);
                    if (Math.abs(dx) > Ui.dp(FloatService.this, 6)
                            || Math.abs(dy) > Ui.dp(FloatService.this, 6)) moved = true;
                    if (moved) {
                        ballParams.x = startX + dx;
                        ballParams.y = Math.max(0, startY + dy);
                        wm.updateViewLayout(ball, ballParams);
                        if (panelShown) positionPanel();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    long held = System.currentTimeMillis() - downAt;
                    if (!moved && held < 400) {
                        if (panelShown) { hidePanel(); scheduleDock(); } else showPanel();
                        return true;
                    }
                    // 手动往左/右滑动收起：快速横甩，或拖到贴近边缘松手，
                    // 立刻按滑动方向/所在边缘收成滑动杆，不等 3 秒。
                    int dx = Math.round(e.getRawX() - touchX);
                    int dy = Math.round(e.getRawY() - touchY);
                    int screenW = getResources().getDisplayMetrics().widthPixels;
                    int size = Ui.dp(FloatService.this, 68);
                    boolean fling = held < 500
                            && Math.abs(dx) > Ui.dp(FloatService.this, 70)
                            && Math.abs(dx) > Math.abs(dy) * 1.5f;
                    boolean atLeftEdge = ballParams.x <= Ui.dp(FloatService.this, 20);
                    boolean atRightEdge = ballParams.x + size >= screenW - Ui.dp(FloatService.this, 20);
                    if (!panelShown && fling) {
                        dockToEdge(dx < 0);
                    } else if (!panelShown && (atLeftEdge || atRightEdge)) {
                        dockToEdge(atLeftEdge);
                    } else {
                        scheduleDock();
                    }
                    return true;
                }
                default:
                    return false;
            }
        }
    }

    // ---------- panel ----------
    private void showPanel() {
        panel = buildPanel();
        int w = Ui.dp(this, 292);
        panelParams = overlayParams(w, WindowManager.LayoutParams.WRAP_CONTENT);
        wm.addView(panel, panelParams);
        panelShown = true;
        panel.post(this::positionPanel);
        refresh(false);
    }

    private void hidePanel() {
        if (panel != null) {
            try { wm.removeView(panel); } catch (Exception ignored) {}
            panel = null;
        }
        panelShown = false;
    }

    private void positionPanel() {
        if (panel == null || panelParams == null) return;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int pw = Ui.dp(this, 292);
        int ph = panel.getHeight() > 0 ? panel.getHeight() : Ui.dp(this, 320);
        int x = ballParams.x - pw - Ui.dp(this, 8);
        if (x < Ui.dp(this, 8)) x = ballParams.x + Ui.dp(this, 76);
        if (x + pw > screenW - Ui.dp(this, 8)) x = screenW - pw - Ui.dp(this, 8);
        int y = Math.max(Ui.dp(this, 24), Math.min(ballParams.y, screenH - ph - Ui.dp(this, 24)));
        panelParams.x = Math.max(Ui.dp(this, 8), x);
        panelParams.y = y;
        try { wm.updateViewLayout(panel, panelParams); } catch (Exception ignored) {}
    }

    private LinearLayout buildPanel() {
        JSONObject snap = Store.snapshot(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Ui.rounded(0xF2162032, 22, this));
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 14));
        root.setElevation(Ui.dp(this, 10));

        String plan = snap == null ? Store.plan(this) : snap.optString("plan", Store.plan(this));
        root.addView(Ui.text(this, Ui.planLabel(plan) + " 额度", 17, Ui.TEXT, true));

        if (snap == null) {
            TextView t = Ui.text(this, Store.isLoggedIn(this)
                    ? "还没拿到额度数据，点刷新试试。"
                    : "还没登录。打开 App 登录 ChatGPT，或手动同步一次额度。", 14, Ui.MUTED, false);
            t.setPadding(0, Ui.dp(this, 8), 0, 0);
            root.addView(t);
        } else {
            JSONArray windows = snap.optJSONArray("windows");
            if (windows != null) {
                for (int i = 0; i < windows.length(); i++) {
                    JSONObject w = windows.optJSONObject(i);
                    if (w == null) continue;
                    root.addView(Ui.windowRow(this, w.optString("label", "额度"),
                            w.optInt("left", 0), w.optLong("resetAt", 0)));
                }
            }
            JSONArray extraWindows = snap.optJSONArray("extraWindows");
            if (extraWindows != null) {
                for (int i = 0; i < extraWindows.length(); i++) {
                    JSONObject w = extraWindows.optJSONObject(i);
                    if (w == null) continue;
                    root.addView(Ui.windowRow(this, w.optString("label", "额度"),
                            w.optInt("left", 0), w.optLong("resetAt", 0)));
                }
            }
            StringBuilder extra = new StringBuilder();
            int resetCredits = snap.optInt("resetCredits", 0);
            if (resetCredits > 0) extra.append("可用重置次数 ").append(resetCredits).append(" 次");
            String credits = snap.optString("credits", "");
            if (!credits.isEmpty()) {
                if (extra.length() > 0) extra.append(" · ");
                extra.append("Credits ").append(credits);
            }
            if (snap.optBoolean("limitReached", false)) {
                if (extra.length() > 0) extra.append(" · ");
                extra.append("当前已达上限");
            }
            if (extra.length() > 0) {
                TextView t = Ui.text(this, extra.toString(), 13, Ui.AMBER, false);
                t.setPadding(0, Ui.dp(this, 10), 0, 0);
                root.addView(t);
            }
            String src = "manual".equals(snap.optString("source")) ? "手动同步" : "自动同步";
            TextView t = Ui.text(this, src + " · " + Ui.updatedLabel(snap.optLong("updatedAt", 0)),
                    12, Ui.MUTED, false);
            t.setPadding(0, Ui.dp(this, 8), 0, 0);
            root.addView(t);
        }

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 12);
        btns.setLayoutParams(blp);
        btns.addView(smallButton("刷新", true, v -> refresh(true)));
        btns.addView(smallButton("打开App", false, v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            hidePanel();
            scheduleDock();
        }));
        btns.addView(smallButton("收起", false, v -> { hidePanel(); scheduleDock(); }));
        btns.addView(smallButton("关闭", false, v -> stopSelf()));
        root.addView(btns);
        return root;
    }

    private Button smallButton(String s, boolean primary, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(primary ? 0xFF06281C : Ui.TEXT);
        b.setBackground(Ui.rounded(primary ? Ui.GREEN : Ui.CARD2, 12, this));
        b.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Ui.dp(this, 4);
        lp.rightMargin = Ui.dp(this, 4);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    // ---------- data ----------
    void reload() {
        JSONObject snap = Store.snapshot(this);
        int left = Store.bottleneckLeft(snap);
        if (ball != null) ball.setLeft(left, "AI额度");
        if (slider != null) slider.setLeft(left, dockLeft);
        updateNotification(left);
        if (panelShown) {
            hidePanel();
            showPanelQuiet();
        }
    }

    private void showPanelQuiet() {
        panel = buildPanel();
        panelParams = overlayParams(Ui.dp(this, 292), WindowManager.LayoutParams.WRAP_CONTENT);
        wm.addView(panel, panelParams);
        panelShown = true;
        panel.post(this::positionPanel);
    }

    private void refresh(boolean toastResult) {
        if (!Store.isLoggedIn(this) || refreshing) {
            if (toastResult && !Store.isLoggedIn(this))
                Toast.makeText(this, "还没登录，先打开 App 登录", Toast.LENGTH_SHORT).show();
            return;
        }
        refreshing = true;
        executor.execute(() -> {
            try {
                JSONObject snap = Api.fetchUsage(this);
                Store.saveSnapshot(this, snap);
                handler.post(() -> {
                    refreshing = false;
                    reload();
                    if (toastResult) Toast.makeText(this, "额度已更新", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                handler.post(() -> {
                    refreshing = false;
                    if (toastResult)
                        Toast.makeText(this, "刷新失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    // ---------- notification ----------
    private Notification buildNotification() {
        String channelId = "aiquota_float";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        channelId, "AI额度悬浮助手", NotificationManager.IMPORTANCE_LOW));
            }
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        int left = Store.bottleneckLeft(Store.snapshot(this));
        String text = left >= 0 ? "ChatGPT 额度剩余 " + left + "%，点悬浮球看恢复倒计时"
                : "点悬浮球查看 ChatGPT 剩余额度";
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, channelId)
                : new Notification.Builder(this);
        return b.setContentTitle("AI额度助手运行中")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(int left) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(1, buildNotification());
    }

    static boolean canOverlay(Context c) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(c);
    }
}
