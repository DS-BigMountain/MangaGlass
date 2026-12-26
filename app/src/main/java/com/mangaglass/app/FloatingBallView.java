package com.mangaglass.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.View;

final class FloatingBallView extends View {
    static final int VISUAL_SIZE_DP = 54;
    static final int PAD_DP = 5;
    static final int WINDOW_SIZE_DP = VISUAL_SIZE_DP + PAD_DP * 2;

    private static final float[][] PREVIEW_CRACKS = {
            {-0.06f, -0.04f, -0.68f, -0.52f},
            {-0.06f, -0.04f, 0.74f, -0.34f},
            {-0.06f, -0.04f, 0.46f, 0.74f},
            {-0.06f, -0.04f, -0.78f, 0.36f},
            {-0.06f, -0.04f, 0.08f, -0.86f},
            {0.24f, -0.15f, 0.52f, 0.18f},
            {-0.36f, -0.26f, -0.18f, 0.56f}
    };

    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crackGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();
    private final int[] screenLocation = new int[2];

    private String label = "译";
    private int fillColor = Ui.GREEN;
    private boolean bordered;
    private boolean holding;
    private long holdStartMs;
    private boolean holdTargetContinuous;
    private long popStartMs;
    private int popAccentColor = Ui.CONTINUOUS;
    private boolean ticking;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            ticking = false;
            invalidate();
            scheduleTickIfNeeded();
        }
    };

    FloatingBallView(Context context) {
        super(context);
        fillPaint.setStyle(Paint.Style.FILL);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(dp(1f));
        rimPaint.setColor(0x28ffffff);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(2f));
        borderPaint.setColor(Color.WHITE);
        textPaint.setColor(Color.WHITE);
        textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 21f, getResources().getDisplayMetrics()));
        arcTrackPaint.setStyle(Paint.Style.STROKE);
        arcTrackPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        crackGlowPaint.setStyle(Paint.Style.STROKE);
        crackGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        crackPaint.setStyle(Paint.Style.STROKE);
        crackPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    void setAppearance(int color, String text, boolean withBorder) {
        fillColor = color;
        label = text == null ? "" : text;
        bordered = withBorder;
        invalidate();
    }

    void setText(String text) {
        label = text == null ? "" : text;
        invalidate();
    }

    void startHold(boolean targetContinuous) {
        holding = true;
        holdStartMs = SystemClock.uptimeMillis();
        holdTargetContinuous = targetContinuous;
        invalidate();
        scheduleTickIfNeeded();
    }

    void cancelHold() {
        if (!holding) return;
        holding = false;
        invalidate();
    }

    void triggerModeSwitchPop(boolean nowContinuous) {
        popStartMs = SystemClock.uptimeMillis();
        popAccentColor = nowContinuous ? 0xff26d08c : 0xffeef3fa;
        invalidate();
        scheduleTickIfNeeded();
    }

    float visualRadiusPx() {
        return dp(VISUAL_SIZE_DP) * 0.5f;
    }

    void centerOnScreen(float[] out) {
        getLocationOnScreen(screenLocation);
        out[0] = screenLocation[0] + getWidth() * 0.5f;
        out[1] = screenLocation[1] + getHeight() * 0.5f;
    }

    Bitmap captureSnapshot() {
        int diameter = Math.max(2, Math.round(visualRadiusPx() * 2f));
        Bitmap bitmap = Bitmap.createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        float r = diameter * 0.5f;
        drawBallBody(canvas, r, r, r, 1f, 0f);
        return bitmap;
    }

    void release() {
        holding = false;
        popStartMs = 0L;
        ticking = false;
        removeCallbacks(ticker);
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildShadow(w, h);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        scheduleTickIfNeeded();
    }

    @Override protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    private void rebuildShadow(int w, int h) {
        float cx = w * 0.5f;
        float cy = h * 0.5f + dp(1.5f);
        float shadowRadius = Math.max(1f, visualRadiusPx() + dp(4.2f));
        shadowPaint.setShader(new RadialGradient(
                cx, cy, shadowRadius,
                new int[]{0x42000000, 0x24000000, 0x00000000},
                new float[]{0.68f, 0.85f, 1f},
                Shader.TileMode.CLAMP));
    }

    private void scheduleTickIfNeeded() {
        if (ticking || !isAttachedToWindow()) return;
        if (holding || popStartMs > 0L) {
            ticking = true;
            postOnAnimation(ticker);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) return;

        long now = SystemClock.uptimeMillis();
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float baseR = visualRadiusPx();
        float scale = 1f;
        float shakeX = 0f;
        float shakeY = 0f;
        float modeProgress = 0f;
        float closeProgress = 0f;
        float crackLevel = 0f;
        float popFlash = 0f;
        long holdElapsed = 0L;

        if (holding) {
            holdElapsed = Math.max(0L, now - holdStartMs);
            modeProgress = FloatingBallTiming.modeHoldProgress(holdElapsed);
            closeProgress = FloatingBallTiming.closeHoldProgress(holdElapsed);
            crackLevel = FloatingBallTiming.crackIntensity(holdElapsed);
            if (holdElapsed < FloatingBallTiming.MODE_SWITCH_HOLD_MS) {
                scale *= 1f - 0.065f * FloatingBallTiming.easeOutCubic(modeProgress);
            } else if (closeProgress > 0f) {
                scale *= 1f - 0.045f * closeProgress;
            }
            if (crackLevel > 0f) {
                float amp = dp(1.9f) * crackLevel * crackLevel;
                shakeX = (float) Math.sin(holdElapsed * 0.095) * amp;
                shakeY = (float) Math.cos(holdElapsed * 0.131) * amp;
            }
        }

        if (popStartMs > 0L) {
            long popElapsed = now - popStartMs;
            if (popElapsed < FloatingBallTiming.MODE_POP_DURATION_MS) {
                float p = Math.max(0f, popElapsed / (float) FloatingBallTiming.MODE_POP_DURATION_MS);
                float spring = (float) (Math.sin(p * Math.PI * 1.5) * Math.exp(-3.4 * p));
                scale *= 1f + 0.14f * spring;
                popFlash = (1f - p) * (1f - p);
            } else {
                popStartMs = 0L;
            }
        }

        float drawX = cx + shakeX;
        float drawY = cy + shakeY;
        float radius = baseR * scale;

        canvas.save();
        canvas.translate(shakeX, shakeY);
        canvas.drawCircle(cx, cy + dp(1.5f), baseR + dp(4.2f), shadowPaint);
        canvas.restore();

        drawBallBody(canvas, drawX, drawY, radius, crackLevel, popFlash);

        if (holding && holdElapsed < FloatingBallTiming.MODE_SWITCH_HOLD_MS && modeProgress > 0f) {
            int arcColor = holdTargetContinuous ? 0xff26d08c : 0xffeef3fa;
            drawHoldArc(canvas, drawX, drawY, radius + dp(2.0f), modeProgress, arcColor, dp(2.5f));
        } else if (holding && closeProgress > 0f) {
            drawHoldArc(canvas, drawX, drawY, radius + dp(2.0f), closeProgress, Ui.APPLE_RED, dp(2.7f));
        }

        scheduleTickIfNeeded();
    }

    private void drawBallBody(Canvas canvas, float cx, float cy, float radius,
                              float crackLevel, float popFlash) {
        fillPaint.setColor(fillColor);
        canvas.drawCircle(cx, cy, radius, fillPaint);

        if (popFlash > 0.01f) {
            fillPaint.setColor(withAlpha(popAccentColor, Math.round(92f * popFlash)));
            canvas.drawCircle(cx, cy, radius, fillPaint);
        }

        if (bordered) {
            canvas.drawCircle(cx, cy, radius - borderPaint.getStrokeWidth() * 0.5f, borderPaint);
        } else {
            canvas.drawCircle(cx, cy, radius - rimPaint.getStrokeWidth() * 0.5f, rimPaint);
        }

        if (!label.isEmpty()) {
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(label, cx, baseline, textPaint);
        }

        if (crackLevel > 0.01f) {
            float growth = 0.25f + 0.75f * FloatingBallTiming.easeOutCubic(crackLevel);
            crackGlowPaint.setStrokeWidth(dp(2.4f));
            crackGlowPaint.setColor(withAlpha(Ui.APPLE_RED, Math.round(115f * crackLevel)));
            crackPaint.setStrokeWidth(dp(1.15f));
            crackPaint.setColor(withAlpha(Color.WHITE, Math.round(230f * crackLevel)));
            for (float[] seg : PREVIEW_CRACKS) {
                float x0 = cx + seg[0] * radius;
                float y0 = cy + seg[1] * radius;
                float x1 = x0 + (seg[2] - seg[0]) * radius * growth;
                float y1 = y0 + (seg[3] - seg[1]) * radius * growth;
                canvas.drawLine(x0, y0, x1, y1, crackGlowPaint);
                canvas.drawLine(x0, y0, x1, y1, crackPaint);
            }
        }
    }

    private void drawHoldArc(Canvas canvas, float cx, float cy, float arcRadius,
                             float progress, int color, float strokeWidth) {
        arcBounds.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius);
        arcTrackPaint.setStrokeWidth(strokeWidth + dp(1.3f));
        arcTrackPaint.setColor(0x4a000000);
        canvas.drawArc(arcBounds, -90f, progress * 360f, false, arcTrackPaint);

        arcPaint.setStrokeWidth(strokeWidth);
        arcPaint.setColor(color);
        canvas.drawArc(arcBounds, -90f, progress * 360f, false, arcPaint);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (color & 0x00ffffff) | (clamped << 24);
    }
}
