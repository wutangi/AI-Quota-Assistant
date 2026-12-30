package com.zhijie.aiquota;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** Shared look + formatting. Battery-style: green plenty, amber low, red nearly empty. */
final class Ui {
    static final int BG = 0xFF0B1220;
    static final int CARD = 0xFF162032;
    static final int CARD2 = 0xFF1E293B;
    static final int TEXT = 0xFFF1F5F9;
    static final int MUTED = 0xFF94A3B8;
    static final int GREEN = 0xFF34D399;
    static final int AMBER = 0xFFFBBF24;
    static final int RED = 0xFFF87171;
    static final int TRACK = 0xFF334155;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static int colorForLeft(int left) {
        if (left < 0) return MUTED;
        if (left <= 15) return RED;
        if (left <= 40) return AMBER;
        return GREEN;
    }

    static GradientDrawable rounded(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static TextView text(Context c, String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    static Button button(Context c, String s, boolean primary) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setTextColor(primary ? 0xFF06281C : TEXT);
        b.setBackground(rounded(primary ? GREEN : CARD2, 14, c));
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 10);
        b.setLayoutParams(lp);
        return b;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rounded(CARD, 20, c));
        l.setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 14);
        l.setLayoutParams(lp);
        return l;
    }

    static String planLabel(String plan) {
        if (plan == null || plan.isEmpty()) return "ChatGPT";
        String p = plan.toLowerCase(Locale.US);
        if (p.contains("plus")) return "ChatGPT Plus";
        if (p.contains("pro")) return "ChatGPT Pro";
        if (p.contains("team")) return "ChatGPT Team";
        if (p.contains("business")) return "ChatGPT Business";
        if (p.contains("free")) return "ChatGPT Free";
        return "ChatGPT " + plan;
    }

    /** "1小时23分后恢复" / "2天3小时后恢复" / "已到恢复时间，点刷新" */
    static String countdown(long resetAtMs) {
        if (resetAtMs <= 0) return "恢复时间未知";
        long diff = resetAtMs - System.currentTimeMillis();
        if (diff <= 0) return "已到恢复时间，点刷新";
        long sec = diff / 1000;
        long d = sec / 86400;
        long h = (sec % 86400) / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (d > 0) return d + "天" + h + "小时后恢复";
        if (h > 0) return h + "小时" + m + "分后恢复";
        if (m > 0) return m + "分" + s + "秒后恢复";
        return s + "秒后恢复";
    }

    /** "今天 15:30" / "明天 09:00" / "周四 14:20" */
    static String clock(long ms) {
        if (ms <= 0) return "";
        Calendar target = Calendar.getInstance();
        target.setTimeInMillis(ms);
        Calendar now = Calendar.getInstance();
        String time = new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(ms));
        if (sameDay(target, now)) return "今天 " + time;
        Calendar tomorrow = (Calendar) now.clone();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        if (sameDay(target, tomorrow)) return "明天 " + time;
        String[] week = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        return week[target.get(Calendar.DAY_OF_WEEK) - 1] + " " + time;
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    static String updatedLabel(long updatedAt) {
        if (updatedAt <= 0) return "";
        long diffMin = (System.currentTimeMillis() - updatedAt) / 60000;
        if (diffMin < 1) return "刚刚更新";
        if (diffMin < 60) return diffMin + "分钟前更新";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(updatedAt)) + " 更新";
    }

    /** Circular battery ring with percentage in the middle. */
    static final class RingView extends View {
        private int left = -1;
        private String caption = "AI额度";
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pctPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint capPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        RingView(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeCap(Paint.Cap.ROUND);
            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setColor(TRACK);
            pctPaint.setColor(TEXT);
            pctPaint.setTypeface(Typeface.DEFAULT_BOLD);
            pctPaint.setTextAlign(Paint.Align.CENTER);
            capPaint.setColor(MUTED);
            capPaint.setTextAlign(Paint.Align.CENTER);
            bgPaint.setColor(0xE6162032);
            setElevation(dp(c, 6));
        }

        void setLeft(int left, String caption) {
            this.left = left;
            if (caption != null) this.caption = caption;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float radius = Math.min(w, h) / 2f - dp(getContext(), 3);
            canvas.drawCircle(cx, cy, radius, bgPaint);
            float stroke = Math.max(dp(getContext(), 4), radius * 0.14f);
            ring.setStrokeWidth(stroke);
            trackPaint.setStrokeWidth(stroke);
            float r = radius - stroke / 2f - dp(getContext(), 2);
            RectF oval = new RectF(cx - r, cy - r, cx + r, cy + r);
            canvas.drawArc(oval, 0, 360, false, trackPaint);
            if (left >= 0) {
                ring.setColor(colorForLeft(left));
                canvas.drawArc(oval, -90, 360f * left / 100f, false, ring);
            }
            String pct = left >= 0 ? left + "%" : "--%";
            pctPaint.setTextSize(radius * (left >= 100 ? 0.52f : 0.62f));
            Paint.FontMetrics fm = pctPaint.getFontMetrics();
            float baseline = cy - (fm.ascent + fm.descent) / 2f - radius * 0.10f;
            canvas.drawText(pct, cx, baseline, pctPaint);
            capPaint.setTextSize(Math.max(dp(getContext(), 9), radius * 0.26f));
            canvas.drawText(caption, cx, cy + radius * 0.52f, capPaint);
        }
    }


    /** Edge-docked vertical slider bar: fill height = remaining percent. */
    static final class SliderView extends View {
        private int left = -1;
        private boolean dockLeft = false;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SliderView(Context c) { super(c); setElevation(dp(c, 6)); }

        void setLeft(int left, boolean dockLeft) {
            this.left = left;
            this.dockLeft = dockLeft;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            float barW = dp(getContext(), 14);
            float x = dockLeft ? 0 : w - barW;
            boolean low = left >= 0 && left <= 15;
            paint.setColor(low ? 0xF2162032 : 0xB3162032);
            canvas.drawRoundRect(new RectF(x, 0, x + barW, h), barW / 2, barW / 2, paint);
            float inset = dp(getContext(), 3);
            float innerH = h - inset * 2;
            paint.setColor(0x66334155);
            canvas.drawRoundRect(new RectF(x + inset, inset, x + barW - inset, h - inset),
                    barW / 2, barW / 2, paint);
            if (left > 0) {
                paint.setColor(colorForLeft(left));
                float fillH = Math.max(barW - inset * 2, innerH * left / 100f);
                canvas.drawRoundRect(new RectF(x + inset, h - inset - fillH,
                        x + barW - inset, h - inset), barW / 2, barW / 2, paint);
            }
        }
    }

    /** Horizontal battery bar. */
    static final class BarView extends View {
        private int left = 0;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BarView(Context c) { super(c); }

        void setPercent(int left) {
            this.left = Math.max(0, Math.min(100, left));
            invalidate();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), dp(getContext(), 10));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float h = getHeight();
            paint.setColor(TRACK);
            canvas.drawRoundRect(new RectF(0, 0, getWidth(), h), h / 2, h / 2, paint);
            if (left > 0) {
                paint.setColor(colorForLeft(left));
                float w = Math.max(h, getWidth() * left / 100f);
                canvas.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, paint);
            }
        }
    }

    /** One window row: label + left%, bar, countdown line. Countdown view tagged with resetAt. */
    static LinearLayout windowRow(Context c, String label, int left, long resetAt) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 12);
        row.setLayoutParams(lp);

        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(c, label, 15, TEXT, false);
        name.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView pct = text(c, "剩余 " + left + "%", 16, colorForLeft(left), true);
        head.addView(name);
        head.addView(pct);
        row.addView(head);

        BarView bar = new BarView(c);
        bar.setPercent(left);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(c, 6);
        bar.setLayoutParams(blp);
        row.addView(bar);

        TextView cd = text(c, countdownText(resetAt), 13, MUTED, false);
        cd.setTag(resetAt);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(c, 5);
        cd.setLayoutParams(clp);
        row.addView(cd);
        return row;
    }

    static String countdownText(long resetAt) {
        if (resetAt <= 0) return countdown(resetAt);
        return countdown(resetAt) + " · " + clock(resetAt);
    }

    /** Refresh every countdown TextView (tagged with resetAt) under root. */
    static void tickCountdowns(View root) {
        if (root instanceof TextView && root.getTag() instanceof Long) {
            long resetAt = (Long) root.getTag();
            ((TextView) root).setText(countdownText(resetAt));
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) tickCountdowns(g.getChildAt(i));
        }
    }

    static int parseIntSafe(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    static double parseDoubleSafe(String s, double fallback) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return fallback; }
    }

    static int clampPct(int v) { return Math.max(0, Math.min(100, v)); }

    static int unusedColor() { return Color.TRANSPARENT; }
}
