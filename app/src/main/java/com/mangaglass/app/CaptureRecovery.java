package com.mangaglass.app;

final class CaptureRecovery {
    static final long SURFACE_DETACH_MS = 50L;
    static final long RECOVERY_WATCHDOG_MS = 1200L;
    static final long CAPTURE_TIMEOUT_MS = 4000L;
    static final long INTERNAL_SWAP_IGNORE_MS = 500L;

    private boolean surfaceNeedsRefresh;
    private boolean displayPaused;
    private boolean contentVisible = true;
    private long lastInternalSwapAt = Long.MIN_VALUE;
    private long recoveredAttemptToken = -1L;

    void onInternalSurfaceSwap(long nowMs) {
        lastInternalSwapAt = nowMs;
    }

    boolean isInternalSwapWindow(long nowMs) {
        return lastInternalSwapAt != Long.MIN_VALUE
                && nowMs >= lastInternalSwapAt
                && (nowMs - lastInternalSwapAt) < INTERNAL_SWAP_IGNORE_MS;
    }

    void onDisplayPaused(long nowMs) {
        if (isInternalSwapWindow(nowMs)) return;
        displayPaused = true;
        surfaceNeedsRefresh = true;
    }

    boolean onDisplayResumed(long nowMs) {
        if (isInternalSwapWindow(nowMs)) return false;
        displayPaused = false;
        surfaceNeedsRefresh = true;
        return true;
    }

    boolean onCapturedContentVisibilityChanged(boolean visible) {
        boolean becameVisible = !contentVisible && visible;
        contentVisible = visible;
        if (!visible || becameVisible) {
            surfaceNeedsRefresh = true;
        }
        return becameVisible;
    }

    void onCaptureTimeout() {
        surfaceNeedsRefresh = true;
    }

    void onSurfaceRefreshed(long token) {
        surfaceNeedsRefresh = false;
        if (token >= 0) {
            recoveredAttemptToken = token;
        }
    }

    void onFrameCaptured() {
        surfaceNeedsRefresh = false;
        displayPaused = false;
        recoveredAttemptToken = -1L;
    }

    boolean shouldRefreshBeforeCapture() {
        return surfaceNeedsRefresh;
    }

    boolean shouldRecoverStalledCapture(long token) {
        return token >= 0 && recoveredAttemptToken != token;
    }

    boolean isSurfaceNeedsRefresh() {
        return surfaceNeedsRefresh;
    }

    boolean isDisplayPaused() {
        return displayPaused;
    }

    boolean isContentVisible() {
        return contentVisible;
    }
}
