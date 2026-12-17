package com.zhijie.aiquota;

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
                case MotionEvent.ACTION_UP:
                    if (!moved && System.currentTimeMillis() - downAt < 400) {
                        if (panelShown) hidePanel(); else showPanel();
                    }
                    return true;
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
        }));
        btns.addView(smallButton("收起", false, v -> hidePanel()));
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
