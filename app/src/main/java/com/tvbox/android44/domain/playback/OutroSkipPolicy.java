package com.tvbox.android44.domain.playback;

/** A configured tail must not cover all of a short item or overlap its opening skip. */
public final class OutroSkipPolicy {
    private OutroSkipPolicy() {}

    public static boolean reached(long position, long duration, int outroSeconds, int introSeconds) {
        if (outroSeconds <= 0 || duration <= 0 || position < 0 || position >= duration) return false;
        long boundary = duration - outroSeconds * 1000L;
        return boundary > Math.max(0, introSeconds) * 1000L && position >= boundary;
    }
}
