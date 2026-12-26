package com.mangaglass.app;

import java.util.Random;

final class ShatterMesh {
    static final int SPOKE_COUNT = 9;
    static final int SHARD_COUNT = SPOKE_COUNT * 2;
    static final int SPLINTER_COUNT = 14;

    static final class Shard {
        final float[] xs;
        final float[] ys;
        final float centroidX;
        final float centroidY;
        final float velX;
        final float velY;
        final float angularVelDeg;
        final float tumbleSpeed;
        final float tumblePhase;
        final float glintStrength;

        Shard(float[] xs, float[] ys, float centroidX, float centroidY,
              float velX, float velY, float angularVelDeg,
              float tumbleSpeed, float tumblePhase, float glintStrength) {
            this.xs = xs;
            this.ys = ys;
            this.centroidX = centroidX;
            this.centroidY = centroidY;
            this.velX = velX;
            this.velY = velY;
            this.angularVelDeg = angularVelDeg;
            this.tumbleSpeed = tumbleSpeed;
            this.tumblePhase = tumblePhase;
            this.glintStrength = glintStrength;
        }
    }

    static final class Splinter {
        final float startX;
        final float startY;
        final float velX;
        final float velY;
        final float size;
        final float angleDeg;
        final float angularVelDeg;
        final float twinklePhase;

        Splinter(float startX, float startY, float velX, float velY,
                 float size, float angleDeg, float angularVelDeg, float twinklePhase) {
            this.startX = startX;
            this.startY = startY;
            this.velX = velX;
            this.velY = velY;
            this.size = size;
            this.angleDeg = angleDeg;
            this.angularVelDeg = angularVelDeg;
            this.twinklePhase = twinklePhase;
        }
    }

    static final class CrackLine {
        final float x0, y0, x1, y1;

        CrackLine(float x0, float y0, float x1, float y1) {
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
        }
    }

    final float impactX;
    final float impactY;
    final Shard[] shards;
    final Splinter[] splinters;
    final CrackLine[] cracks;

    private ShatterMesh(float impactX, float impactY, Shard[] shards, Splinter[] splinters, CrackLine[] cracks) {
        this.impactX = impactX;
        this.impactY = impactY;
        this.shards = shards;
        this.splinters = splinters;
        this.cracks = cracks;
    }

    static ShatterMesh generate(float radius, long seed) {
        float r = Math.max(1f, radius);
        Random rng = new Random(seed);

        float impactAngle = rng.nextFloat() * (float) (Math.PI * 2.0);
        float impactDist = r * (0.04f + rng.nextFloat() * 0.10f);
        float ix = (float) Math.cos(impactAngle) * impactDist;
        float iy = (float) Math.sin(impactAngle) * impactDist;

        float baseAngle = rng.nextFloat() * (float) (Math.PI * 2.0);
        float step = (float) (Math.PI * 2.0 / SPOKE_COUNT);
        float[] angles = new float[SPOKE_COUNT];
        float[] midX = new float[SPOKE_COUNT];
        float[] midY = new float[SPOKE_COUNT];
        float[] outerX = new float[SPOKE_COUNT];
        float[] outerY = new float[SPOKE_COUNT];

        for (int i = 0; i < SPOKE_COUNT; i++) {
            float jitter = (rng.nextFloat() - 0.5f) * step * 0.38f;
            float a = baseAngle + i * step + jitter;
            angles[i] = a;
            float cos = (float) Math.cos(a);
            float sin = (float) Math.sin(a);
            float midFrac = 0.40f + rng.nextFloat() * 0.22f;
            midX[i] = ix + (cos * r - ix) * midFrac;
            midY[i] = iy + (sin * r - iy) * midFrac;
            outerX[i] = cos * r;
            outerY[i] = sin * r;
        }

        Shard[] shards = new Shard[SHARD_COUNT];
        CrackLine[] cracks = new CrackLine[SPOKE_COUNT * 3];
        int shardIdx = 0;
        int crackIdx = 0;

        for (int i = 0; i < SPOKE_COUNT; i++) {
            int next = (i + 1) % SPOKE_COUNT;

            cracks[crackIdx++] = new CrackLine(ix, iy, midX[i], midY[i]);
            cracks[crackIdx++] = new CrackLine(midX[i], midY[i], outerX[i], outerY[i]);
            cracks[crackIdx++] = new CrackLine(midX[i], midY[i], midX[next], midY[next]);

            float[] inXs = {ix, midX[i], midX[next]};
            float[] inYs = {iy, midY[i], midY[next]};
            shards[shardIdx++] = buildShard(inXs, inYs, ix, iy, r, false, rng);

            float a0 = angles[i];
            float a1 = angles[next];
            if (a1 < a0) a1 += (float) (Math.PI * 2.0);
            float aMid = (a0 + a1) * 0.5f;
            float arcX = (float) Math.cos(aMid) * r;
            float arcY = (float) Math.sin(aMid) * r;

            float[] outXs = {midX[i], outerX[i], arcX, outerX[next], midX[next]};
            float[] outYs = {midY[i], outerY[i], arcY, outerY[next], midY[next]};
            shards[shardIdx++] = buildShard(outXs, outYs, ix, iy, r, true, rng);
        }

        Splinter[] splinters = new Splinter[SPLINTER_COUNT];
        for (int i = 0; i < SPLINTER_COUNT; i++) {
            float a = rng.nextFloat() * (float) (Math.PI * 2.0);
            float startFrac = 0.25f + rng.nextFloat() * 0.72f;
            float sx = (float) Math.cos(a) * r * startFrac;
            float sy = (float) Math.sin(a) * r * startFrac;
            float speed = r * (7.5f + rng.nextFloat() * 7.5f);
            float vx = (float) Math.cos(a) * speed;
            float vy = (float) Math.sin(a) * speed - r * (1.2f + rng.nextFloat() * 2.2f);
            float size = r * (0.09f + rng.nextFloat() * 0.12f);
            float angleDeg = rng.nextFloat() * 360f;
            float angularVel = (rng.nextBoolean() ? 1f : -1f) * (240f + rng.nextFloat() * 480f);
            float twinkle = rng.nextFloat() * (float) (Math.PI * 2.0);
            splinters[i] = new Splinter(sx, sy, vx, vy, size, angleDeg, angularVel, twinkle);
        }

        return new ShatterMesh(ix, iy, shards, splinters, cracks);
    }

    private static Shard buildShard(float[] xs, float[] ys, float ix, float iy, float radius,
                                    boolean outer, Random rng) {
        float cx = 0f, cy = 0f;
        for (int i = 0; i < xs.length; i++) {
            cx += xs[i];
            cy += ys[i];
        }
        cx /= xs.length;
        cy /= ys.length;

        float dx = cx - ix;
        float dy = cy - iy;
        float dist = (float) Math.hypot(dx, dy);
        float dirX = dist > 0.001f ? dx / dist : 1f;
        float dirY = dist > 0.001f ? dy / dist : 0f;

        float tangentJitter = (rng.nextFloat() - 0.5f) * 0.34f;
        float launchX = dirX - dirY * tangentJitter;
        float launchY = dirY + dirX * tangentJitter;
        float norm = (float) Math.hypot(launchX, launchY);
        if (norm > 0.001f) {
            launchX /= norm;
            launchY /= norm;
        }

        float baseSpeed = outer
                ? radius * (6.2f + rng.nextFloat() * 4.8f)
                : radius * (3.4f + rng.nextFloat() * 3.4f);
        float vx = launchX * baseSpeed;
        float vy = launchY * baseSpeed - radius * (outer ? 1.8f : 1.1f);
        float angularVel = (rng.nextBoolean() ? 1f : -1f) * (150f + rng.nextFloat() * 360f);
        float tumbleSpeed = 5.5f + rng.nextFloat() * 6.5f;
        float tumblePhase = rng.nextFloat() * (float) (Math.PI * 2.0);
        float glintStrength = 0.32f + rng.nextFloat() * 0.40f;

        return new Shard(xs, ys, cx, cy, vx, vy, angularVel, tumbleSpeed, tumblePhase, glintStrength);
    }

    static float polygonArea(float[] xs, float[] ys) {
        float sum = 0f;
        for (int i = 0; i < xs.length; i++) {
            int j = (i + 1) % xs.length;
            sum += xs[i] * ys[j] - xs[j] * ys[i];
        }
        return Math.abs(sum) * 0.5f;
    }
}
