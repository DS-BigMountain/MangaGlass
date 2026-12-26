package com.mangaglass.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

final class BallEffectView extends View {
    private static final int WAVE_SEGMENTS = 72;
    private static final float FRACTURE_FLASH_RATIO = 0.09f;

    private static final class Wave {
        final float screenX;
        final float screenY;
        final float startRadius;
        final int accentColor;
        final int crestColor;
        final long startMs;
        final float phaseOffset;

        Wave(float screenX, float screenY, float startRadius, int accentColor,
             int crestColor, long startMs, float phaseOffset) {
            this.screenX = screenX;
            this.screenY = screenY;
            this.startRadius = startRadius;
            this.accentColor = accentColor;
            this.crestColor = crestColor;
            this.startMs = startMs;
            this.phaseOffset = phaseOffset;
        }
    }

    private static final class Shatter {
        final float screenX;
        final float screenY;
        final float ballRadius;
        final int accentColor;
        final long startMs;
        final Bitmap snapshot;
        final ShatterMesh mesh;
        final Path[] localPaths;
        final Runnable onComplete;
        boolean finished;

        Shatter(float screenX, float screenY, float ballRadius, int accentColor,
                long startMs, Bitmap snapshot, ShatterMesh mesh, Path[] localPaths, Runnable onComplete) {
            this.screenX = screenX;
            this.screenY = screenY;
            this.ballRadius = ballRadius;
            this.accentColor = accentColor;
            this.startMs = startMs;
            this.snapshot = snapshot;
            this.mesh = mesh;
            this.localPaths = localPaths;
            this.onComplete = onComplete;
        }

        void release() {
            if (snapshot != null && !snapshot.isRecycled()) {
                snapshot.recycle();
            }
        }
    }

    private final List<Wave> waves = new ArrayList<>();
    private final int[] windowLocation = new int[2];
    private final Path wavePath = new Path();
    private final Path secondaryWavePath = new Path();
    private final Path clipCirclePath = new Path();
    private final Path splinterPath = new Path();
    private final Paint waveFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint waveStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shardGlintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shardEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint splinterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable onIdle;

    private Shatter shatter;
    private boolean ticking;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            ticking = false;
            invalidate();
            scheduleTickIfNeeded();
        }
    };

    BallEffectView(Context context) {
        this(context, null);
    }

    BallEffectView(Context context, Runnable onIdle) {
        super(context);
        this.onIdle = onIdle == null ? () -> {} : onIdle;
        waveFillPaint.setStyle(Paint.Style.FILL);
        waveStrokePaint.setStyle(Paint.Style.STROKE);
        waveStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        shardGlintPaint.setStyle(Paint.Style.FILL);
        shardEdgePaint.setStyle(Paint.Style.STROKE);
        shardEdgePaint.setStrokeJoin(Paint.Join.MITER);
        crackPaint.setStyle(Paint.Style.STROKE);
        crackPaint.setStrokeCap(Paint.Cap.ROUND);
        splinterPaint.setStyle(Paint.Style.FILL);
    }

    void launchWave(float screenX, float screenY, float startRadius, int accentColor, int crestColor) {
        long now = SystemClock.uptimeMillis();
        float phase = (now % 3600L) * 0.001745f;
        waves.add(new Wave(screenX, screenY, startRadius, accentColor, crestColor, now, phase));
        invalidate();
        scheduleTickIfNeeded();
    }

    void launchShatter(float screenX, float screenY, float ballRadius, Bitmap snapshot,
                       int accentColor, Runnable onComplete) {
        if (shatter != null) {
            shatter.release();
            shatter = null;
        }
        float radius = snapshot != null && snapshot.getWidth() > 0
                ? snapshot.getWidth() * 0.5f
                : Math.max(1f, ballRadius);
        long now = SystemClock.uptimeMillis();
        ShatterMesh mesh = ShatterMesh.generate(radius, now ^ Double.doubleToLongBits(screenX + screenY));
        Path[] localPaths = new Path[mesh.shards.length];
        for (int i = 0; i < mesh.shards.length; i++) {
            ShatterMesh.Shard shard = mesh.shards[i];
            Path path = new Path();
            for (int v = 0; v < shard.xs.length; v++) {
                float lx = shard.xs[v] - shard.centroidX;
                float ly = shard.ys[v] - shard.centroidY;
                if (v == 0) path.moveTo(lx, ly);
                else path.lineTo(lx, ly);
            }
            path.close();
            localPaths[i] = path;
        }
        shatter = new Shatter(screenX, screenY, radius, accentColor, now, snapshot, mesh, localPaths, onComplete);
        invalidate();
        scheduleTickIfNeeded();
    }

    boolean hasActiveShatter() {
        return shatter != null && !shatter.finished;
    }

    boolean isIdle() {
        return waves.isEmpty() && !hasActiveShatter();
    }

    void clearWaves() {
        waves.clear();
        invalidate();
        notifyIdleIfEmpty();
    }

    void release() {
        waves.clear();
        if (shatter != null) {
            shatter.release();
            shatter = null;
        }
        ticking = false;
        removeCallbacks(ticker);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        scheduleTickIfNeeded();
    }

    @Override protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    private void scheduleTickIfNeeded() {
        if (ticking || !isAttachedToWindow()) return;
        if (!waves.isEmpty() || shatter != null) {
            ticking = true;
            postOnAnimation(ticker);
        }
    }

    private void notifyIdleIfEmpty() {
        if (waves.isEmpty() && shatter == null) {
            post(onIdle);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (waves.isEmpty() && shatter == null) return;

        getLocationOnScreen(windowLocation);
        long now = SystemClock.uptimeMillis();

        drawWaves(canvas, now);
        drawShatter(canvas, now);

        if (waves.isEmpty() && shatter == null) {
            notifyIdleIfEmpty();
        } else {
            scheduleTickIfNeeded();
        }
    }

    private void drawWaves(Canvas canvas, long now) {
        Iterator<Wave> it = waves.iterator();
        while (it.hasNext()) {
            Wave wave = it.next();
            long elapsed = Math.max(0L, now - wave.startMs);
            if (elapsed >= FloatingBallTiming.WAVE_DURATION_MS) {
                it.remove();
                continue;
            }
            float t = elapsed / (float) FloatingBallTiming.WAVE_DURATION_MS;
            float cx = wave.screenX - windowLocation[0];
            float cy = wave.screenY - windowLocation[1];
            drawSingleWave(canvas, wave, cx, cy, t);
        }
    }

    private void drawSingleWave(Canvas canvas, Wave wave, float cx, float cy, float t) {
        float w = Math.max(1f, getWidth());
        float h = Math.max(1f, getHeight());
        float farX = Math.max(cx, w - cx);
        float farY = Math.max(cy, h - cy);
        float cornerDist = (float) Math.hypot(farX, farY);
        float maxRadius = Math.max(dp(260f), Math.min(cornerDist * 0.92f, Math.max(w, h) * 0.74f));

        float eased = FloatingBallTiming.easeOutCubic(t);
        float radius = wave.startRadius + (maxRadius - wave.startRadius) * eased;
        float fade = (float) Math.pow(1f - t, 1.42);
        float amp = dp(4.0f) * (1f - t) * Math.min(1f, t * 5.5f);
        float phase = wave.phaseOffset + t * 5.2f;

        canvas.save();
        if (t < 0.30f) {
            clipCirclePath.reset();
            clipCirclePath.addCircle(cx, cy, wave.startRadius * 0.96f, Path.Direction.CW);
            canvas.clipOutPath(clipCirclePath);
        }

        buildWavyContour(wavePath, cx, cy, radius, amp, phase, 5, 9);

        float bandWidth = dp(20f) + dp(72f) * eased;
        float innerR = Math.max(0f, radius - bandWidth);
        float innerStop = radius > 1f ? Math.min(0.95f, innerR / radius) : 0f;
        float midStop = innerStop + (1f - innerStop) * 0.56f;
        float crestStop = innerStop + (1f - innerStop) * 0.90f;

        int midColor = withAlpha(wave.accentColor, Math.round(88f * fade));
        int nearCrest = withAlpha(blendColor(wave.accentColor, wave.crestColor, 0.52f), Math.round(156f * fade));
        int edgeCrest = withAlpha(wave.crestColor, Math.round(192f * fade));

        waveFillPaint.setShader(new RadialGradient(
                cx, cy, Math.max(1f, radius + amp),
                new int[]{withAlpha(wave.accentColor, 0), midColor, nearCrest, edgeCrest},
                new float[]{innerStop, midStop, crestStop, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawPath(wavePath, waveFillPaint);
        waveFillPaint.setShader(null);

        waveStrokePaint.setColor(withAlpha(wave.accentColor, Math.round(190f * fade)));
        waveStrokePaint.setStrokeWidth(dp(4.2f) * (1f - 0.55f * t));
        canvas.drawPath(wavePath, waveStrokePaint);

        waveStrokePaint.setColor(withAlpha(wave.crestColor, Math.round(238f * fade)));
        waveStrokePaint.setStrokeWidth(dp(2.0f) * (1f - 0.48f * t));
        canvas.drawPath(wavePath, waveStrokePaint);

        if (t > 0.08f) {
            float t2 = (t - 0.08f) / 0.92f;
            float eased2 = FloatingBallTiming.easeOutCubic(t2);
            float r2 = wave.startRadius + (maxRadius * 0.78f - wave.startRadius) * eased2;
            float fade2 = (float) Math.pow(1f - t2, 1.55);
            float amp2 = dp(2.6f) * (1f - t2) * Math.min(1f, t2 * 5f);
            buildWavyContour(secondaryWavePath, cx, cy, r2, amp2, -phase * 0.85f + 1.1f, 6, 10);

            waveStrokePaint.setColor(withAlpha(wave.accentColor, Math.round(132f * fade2)));
            waveStrokePaint.setStrokeWidth(dp(2.4f) * (1f - 0.45f * t2));
            canvas.drawPath(secondaryWavePath, waveStrokePaint);

            waveStrokePaint.setColor(withAlpha(wave.crestColor, Math.round(156f * fade2)));
            waveStrokePaint.setStrokeWidth(dp(1.1f) * (1f - 0.45f * t2));
            canvas.drawPath(secondaryWavePath, waveStrokePaint);
        }

        if (t < 0.24f) {
            float ht = t / 0.24f;
            float haloR = wave.startRadius + dp(16f) * FloatingBallTiming.easeOutCubic(ht);
            float haloFade = (1f - ht) * (1f - ht);
            waveStrokePaint.setColor(withAlpha(wave.crestColor, Math.round(210f * haloFade)));
            waveStrokePaint.setStrokeWidth(dp(2.6f) * (1f - 0.5f * ht));
            canvas.drawCircle(cx, cy, haloR, waveStrokePaint);
        }

        canvas.restore();
    }

    private void buildWavyContour(Path out, float cx, float cy, float baseRadius,
                                  float amp, float phase, int harmonicA, int harmonicB) {
        out.reset();
        for (int i = 0; i <= WAVE_SEGMENTS; i++) {
            float angle = (float) (i * (Math.PI * 2.0 / WAVE_SEGMENTS));
            float ripple = amp * (0.65f * (float) Math.sin(harmonicA * angle + phase)
                    + 0.35f * (float) Math.sin(harmonicB * angle - 1.3f * phase));
            float r = Math.max(1f, baseRadius + ripple);
            float px = cx + (float) Math.cos(angle) * r;
            float py = cy + (float) Math.sin(angle) * r;
            if (i == 0) out.moveTo(px, py);
            else out.lineTo(px, py);
        }
        out.close();
    }

    private void drawShatter(Canvas canvas, long now) {
        if (shatter == null) return;
        Shatter active = shatter;
        long elapsed = Math.max(0L, now - active.startMs);
        if (elapsed >= FloatingBallTiming.SHATTER_DURATION_MS) {
            shatter = null;
            active.finished = true;
            active.release();
            if (active.onComplete != null) active.onComplete.run();
            return;
        }

        float p = elapsed / (float) FloatingBallTiming.SHATTER_DURATION_MS;
        float cx = active.screenX - windowLocation[0];
        float cy = active.screenY - windowLocation[1];

        if (p < FRACTURE_FLASH_RATIO) {
            float f = p / FRACTURE_FLASH_RATIO;
            float swell = 1f + 0.055f * FloatingBallTiming.easeOutCubic(f);
            canvas.save();
            canvas.translate(cx, cy);
            canvas.scale(swell, swell);
            if (active.snapshot != null && !active.snapshot.isRecycled()) {
                bitmapPaint.setAlpha(255);
                canvas.drawBitmap(active.snapshot, -active.ballRadius, -active.ballRadius, bitmapPaint);
            }
            crackPaint.setStrokeWidth(dp(2.6f));
            crackPaint.setColor(withAlpha(Ui.APPLE_RED, Math.round(160f * f)));
            drawMeshCracks(canvas, active.mesh);
            crackPaint.setStrokeWidth(dp(1.3f) + dp(0.9f) * f);
            crackPaint.setColor(withAlpha(Color.WHITE, Math.round(255f * Math.min(1f, 0.35f + f * 0.9f))));
            drawMeshCracks(canvas, active.mesh);

            float flashR = active.ballRadius * (0.28f + 0.52f * f);
            waveFillPaint.setShader(new RadialGradient(
                    active.mesh.impactX, active.mesh.impactY, Math.max(1f, flashR),
                    new int[]{withAlpha(Color.WHITE, Math.round(215f * f)), withAlpha(Color.WHITE, 0)},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(active.mesh.impactX, active.mesh.impactY, flashR, waveFillPaint);
            waveFillPaint.setShader(null);
            canvas.restore();
            return;
        }

        float burstP = (p - FRACTURE_FLASH_RATIO) / (1f - FRACTURE_FLASH_RATIO);
        float tSec = (elapsed - FloatingBallTiming.SHATTER_DURATION_MS * FRACTURE_FLASH_RATIO) / 1000f;
        float drag = 2.6f;
        float damping = (1f - (float) Math.exp(-drag * tSec)) / drag;
        float gravity = dp(1380f);
        float fade = 1f - FloatingBallTiming.smoothstep(0.45f, 1f, burstP);
        int shardAlpha = Math.round(255f * fade);

        if (burstP < 0.30f) {
            float rt = burstP / 0.30f;
            float ringR = active.ballRadius * (1.02f + 1.48f * FloatingBallTiming.easeOutCubic(rt));
            float ringFade = (1f - rt) * (1f - rt);
            waveStrokePaint.setColor(withAlpha(Ui.APPLE_RED, Math.round(150f * ringFade)));
            waveStrokePaint.setStrokeWidth(dp(3.4f) * (1f - 0.55f * rt));
            canvas.drawCircle(cx, cy, ringR, waveStrokePaint);

            waveStrokePaint.setColor(withAlpha(Color.WHITE, Math.round(235f * ringFade)));
            waveStrokePaint.setStrokeWidth(dp(1.6f) * (1f - 0.5f * rt));
            canvas.drawCircle(cx, cy, ringR, waveStrokePaint);
        }

        if (shardAlpha > 0 && active.snapshot != null && !active.snapshot.isRecycled()) {
            bitmapPaint.setAlpha(shardAlpha);
            for (int i = 0; i < active.mesh.shards.length; i++) {
                ShatterMesh.Shard shard = active.mesh.shards[i];
                Path localPath = active.localPaths[i];

                float sx = cx + shard.centroidX + shard.velX * damping;
                float sy = cy + shard.centroidY + shard.velY * damping + 0.5f * gravity * tSec * tSec;
                float rot = shard.angularVelDeg * tSec;
                float cosTumble = (float) Math.cos(shard.tumblePhase + shard.tumbleSpeed * tSec);
                float scaleX = 0.30f + 0.70f * Math.abs(cosTumble);
                float scaleY = 1f - 0.14f * burstP;

                canvas.save();
                canvas.translate(sx, sy);
                canvas.rotate(rot);
                canvas.scale(scaleX, scaleY);

                canvas.save();
                canvas.clipPath(localPath);
                canvas.drawBitmap(active.snapshot,
                        -(active.ballRadius + shard.centroidX),
                        -(active.ballRadius + shard.centroidY),
                        bitmapPaint);

                float glint = Math.max(0f, 1f - Math.abs(cosTumble) * 1.35f) * shard.glintStrength * fade;
                if (glint > 0.02f) {
                    shardGlintPaint.setColor(withAlpha(Color.WHITE, Math.round(210f * glint)));
                    canvas.drawPath(localPath, shardGlintPaint);
                }
                canvas.restore();

                shardEdgePaint.setStrokeWidth(dp(1.5f));
                shardEdgePaint.setColor(withAlpha(0xff000000, Math.round(92f * fade)));
                canvas.drawPath(localPath, shardEdgePaint);

                shardEdgePaint.setStrokeWidth(dp(0.95f));
                shardEdgePaint.setColor(withAlpha(0xfff4f9ff, Math.round(225f * fade)));
                canvas.drawPath(localPath, shardEdgePaint);
                canvas.restore();
            }
        }

        float splinterFade = 1f - FloatingBallTiming.smoothstep(0.35f, 0.96f, burstP);
        if (splinterFade > 0.01f) {
            float splinterGravity = gravity * 0.65f;
            for (ShatterMesh.Splinter sp : active.mesh.splinters) {
                float sx = cx + sp.startX + sp.velX * damping;
                float sy = cy + sp.startY + sp.velY * damping + 0.5f * splinterGravity * tSec * tSec;
                float rot = sp.angleDeg + sp.angularVelDeg * tSec;
                float twinkle = 0.55f + 0.45f * (float) Math.sin(sp.twinklePhase + tSec * 22f);
                float alpha = splinterFade * twinkle;

                splinterPath.reset();
                splinterPath.moveTo(0f, -sp.size * 1.35f);
                splinterPath.lineTo(sp.size * 0.62f, 0f);
                splinterPath.lineTo(0f, sp.size * 1.15f);
                splinterPath.lineTo(-sp.size * 0.55f, 0f);
                splinterPath.close();

                canvas.save();
                canvas.translate(sx, sy);
                canvas.rotate(rot);

                splinterPaint.setColor(withAlpha(active.accentColor, Math.round(145f * alpha)));
                canvas.drawPath(splinterPath, splinterPaint);

                shardEdgePaint.setStrokeWidth(dp(0.9f));
                shardEdgePaint.setColor(withAlpha(Color.WHITE, Math.round(235f * alpha)));
                canvas.drawPath(splinterPath, shardEdgePaint);
                canvas.restore();
            }
        }
    }

    private void drawMeshCracks(Canvas canvas, ShatterMesh mesh) {
        for (ShatterMesh.CrackLine line : mesh.cracks) {
            canvas.drawLine(line.x0, line.y0, line.x1, line.y1, crackPaint);
        }
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (color & 0x00ffffff) | (clamped << 24);
    }

    private static int blendColor(int a, int b, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(a) * inv + Color.red(b) * ratio);
        int g = Math.round(Color.green(a) * inv + Color.green(b) * ratio);
        int bl = Math.round(Color.blue(a) * inv + Color.blue(b) * ratio);
        return Color.rgb(r, g, bl);
    }
}
