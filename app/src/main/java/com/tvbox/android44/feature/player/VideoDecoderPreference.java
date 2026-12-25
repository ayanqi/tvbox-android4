package com.tvbox.android44.feature.player;

import android.content.Context;

import com.google.android.exoplayer2.DefaultRenderersFactory;
import com.google.android.exoplayer2.mediacodec.MediaCodecInfo;
import com.google.android.exoplayer2.mediacodec.MediaCodecSelector;

import java.util.ArrayList;
import java.util.List;

public enum VideoDecoderPreference {
    AUTO, HARDWARE, SOFTWARE;

    public static VideoDecoderPreference fromStorage(String value) {
        for (VideoDecoderPreference mode : values()) {
            if (mode.name().equals(value)) return mode;
        }
        return AUTO;
    }

    public DefaultRenderersFactory renderers(Context context) {
        DefaultRenderersFactory factory = new DefaultRenderersFactory(context);
        if (this == AUTO) return factory;
        return factory.setEnableDecoderFallback(true).setMediaCodecSelector((mime, secure, tunneling) -> {
            List<MediaCodecInfo> candidates = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling);
            if (secure || tunneling || mime == null || !mime.startsWith("video/")) return candidates;
            return prioritize(candidates);
        });
    }

    List<MediaCodecInfo> prioritize(List<MediaCodecInfo> candidates) {
        if (this == AUTO || candidates.size() < 2) return candidates;
        List<MediaCodecInfo> preferred = new ArrayList<>(candidates.size());
        List<MediaCodecInfo> fallback = new ArrayList<>(candidates.size());
        for (MediaCodecInfo candidate : candidates) {
            boolean matches = this == SOFTWARE ? candidate.softwareOnly
                    : candidate.hardwareAccelerated && !candidate.softwareOnly;
            (matches ? preferred : fallback).add(candidate);
        }
        preferred.addAll(fallback);
        return preferred;
    }
}
