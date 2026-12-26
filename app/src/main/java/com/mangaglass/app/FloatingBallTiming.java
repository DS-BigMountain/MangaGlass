package com.mangaglass.app;

final class FloatingBallTiming {
    static final long MODE_SWITCH_HOLD_MS = 750L;
    static final long STOP_HOLD_MS = 1500L;
    static final long HOLD_VISUAL_DELAY_MS = 130L;
    static final long CLOSE_VISUAL_DELAY_MS = 830L;
    static final long CRACK_BUILDUP_START_MS = 1120L;
    static final long MODE_POP_DURATION_MS = 260L;
    static final long WAVE_DURATION_MS = 680L;
    static final long SHATTER_DURATION_MS = 700L;

    private FloatingBallTiming() {}

    static float modeHoldProgress(long elapsedMs) {
        return clamp01((elapsedMs - HOLD_VISUAL_DELAY_MS)
                / (float) (MODE_SWITCH_HOLD_MS - HOLD_VISUAL_DELAY_MS));
    }

    static float closeHoldProgress(long elapsedMs) {
        return clamp01((elapsedMs - CLOSE_VISUAL_DELAY_MS)
                / (float) (STOP_HOLD_MS - CLOSE_VISUAL_DELAY_MS));
    }

    static float crackIntensity(long elapsedMs) {
        return clamp01((elapsedMs - CRACK_BUILDUP_START_MS)
                / (float) (STOP_HOLD_MS - CRACK_BUILDUP_START_MS));
    }

    static float easeOutCubic(float t) {
        float inv = 1f - clamp01(t);
        return 1f - inv * inv * inv;
    }

    static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) return x >= edge1 ? 1f : 0f;
        float t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3f - 2f * t);
    }

    static float clamp01(float value) {
        return value <= 0f ? 0f : Math.min(1f, value);
    }
}
