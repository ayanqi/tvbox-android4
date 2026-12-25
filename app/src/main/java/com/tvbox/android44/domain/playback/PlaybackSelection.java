package com.tvbox.android44.domain.playback;

import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.domain.model.Movie;
import com.tvbox.android44.domain.model.PlayEpisode;
import com.tvbox.android44.domain.model.PlaySource;
import com.tvbox.android44.domain.model.WatchHistoryItem;

import java.util.List;
import java.util.regex.Pattern;

/** Shared selection rules for detail, resume and changed playlists. */
public final class PlaybackSelection {
    public final PlaySource source;
    public final int episodeIndex;
    public final long position;

    private PlaybackSelection(PlaySource source, int episodeIndex, long position) {
        this.source = source;
        this.episodeIndex = episodeIndex;
        this.position = position;
    }

    private static final Pattern EPISODE_NUMBER =
            Pattern.compile("^(?:第\\s*|EP(?:ISODE)?\\s*)?0*([0-9]+)(?:\\s*[集话期])?$",
                    Pattern.CASE_INSENSITIVE);

    public static PlaybackSelection resume(Movie movie, WatchHistoryItem saved,
                                            List<String> triedLines, boolean applyEndPolicy) {
        return resume(movie, saved, triedLines, applyEndPolicy, true);
    }

    public static PlaybackSelection resume(Movie movie, WatchHistoryItem saved, List<String> triedLines,
                                            boolean applyEndPolicy, boolean allowOtherLines) {
        PlaySource selected = null;
        int index = -1;
        boolean matchesLineName = false;
        for (PlaySource source : movie.playSources) {
            if (triedLines.contains(source.lineId)) continue;
            boolean original = source.lineId.equals(saved.lineId);
            if (!allowOtherLines && !original) continue;
            int candidate = matchingResumeEpisode(source, saved);
            // Some old records only identify an episode by its index on the original line.
            if (candidate < 0 && original && blank(saved.episodeTitle)
                    && blank(saved.episodeUrl) && saved.episodeIndex >= 0
                    && saved.episodeIndex < source.episodes.size()
                    && !blank(source.episodes.get(saved.episodeIndex).url)) {
                candidate = saved.episodeIndex;
            }
            if (candidate < 0) continue;
            boolean sameName = !blank(saved.lineName) && saved.lineName.equals(source.lineName);
            if (selected == null || original || (sameName && !matchesLineName)) {
                selected = source;
                index = candidate;
                matchesLineName = sameName;
            }
            if (original) break;
        }
        return selected == null ? null : withPosition(selected, index, saved, applyEndPolicy);
    }

    public static int matchingResumeEpisode(PlaySource source, WatchHistoryItem saved) {
        String title = episodeLabel(saved.episodeTitle);
        String number = episodeNumber(saved.episodeTitle);
        int exact = -1;
        int numbered = -1;
        boolean ambiguousTitle = false;
        boolean ambiguousNumber = false;
        for (int i = 0; i < source.episodes.size(); i++) {
            PlayEpisode episode = source.episodes.get(i);
            if (blank(episode.url)) continue;
            if (episode.url.equals(saved.episodeUrl)) return i;
            if (!title.isEmpty() && title.equals(episodeLabel(episode.title))) {
                if (exact < 0) exact = i;
                else ambiguousTitle |= !episode.url.equals(source.episodes.get(exact).url);
            }
            if (number != null && number.equals(episodeNumber(episode.title))) {
                if (numbered < 0) numbered = i;
                else ambiguousNumber |= !episode.url.equals(source.episodes.get(numbered).url);
            }
        }
        if (exact >= 0) return ambiguousTitle ? -1 : exact;
        return ambiguousNumber ? -1 : numbered;
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String episodeLabel(String title) {
        if (title == null) return "";
        StringBuilder label = new StringBuilder();
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (Character.isLetterOrDigit(c)) label.append(Character.toLowerCase(c));
        }
        return label.toString();
    }

    private static String episodeNumber(String title) {
        if (title == null) return null;
        java.util.regex.Matcher matcher = EPISODE_NUMBER.matcher(title.trim());
        return matcher.matches() ? matcher.group(1) : null;
    }

    public static PlaybackSelection resolve(Movie movie, WatchHistoryItem saved, boolean applyEndPolicy) {
        PlaySource selected = null;
        if (saved != null) {
            for (PlaySource source : movie.playSources) {
                if (!source.episodes.isEmpty() && source.lineId.equals(saved.lineId)) { selected = source; break; }
            }
            if (selected == null && saved.lineName != null && !saved.lineName.trim().isEmpty()) {
                for (PlaySource source : movie.playSources) {
                    if (!source.episodes.isEmpty() && saved.lineName.trim().equals(source.lineName)) {
                        selected = source; break;
                    }
                }
            }
        }
        if (selected == null) {
            for (PlaySource source : movie.playSources) {
                if (!source.episodes.isEmpty() && source.lineName != null
                        && source.lineName.toLowerCase(java.util.Locale.ROOT).contains("m3u8")) {
                    selected = source; break;
                }
            }
        }
        if (selected == null) {
            for (PlaySource source : movie.playSources) {
                if (!source.episodes.isEmpty()) { selected = source; break; }
            }
        }
        if (selected == null) return null;
        int index = saved == null ? 0 : Math.max(0, Math.min(saved.episodeIndex, selected.episodes.size() - 1));
        if (saved != null && saved.episodeTitle != null && !saved.episodeTitle.trim().isEmpty()) {
            for (int i = 0; i < selected.episodes.size(); i++) {
                if (saved.episodeTitle.trim().equals(selected.episodes.get(i).title)) { index = i; break; }
            }
        }
        return withPosition(selected, index, saved, applyEndPolicy);
    }

    private static PlaybackSelection withPosition(PlaySource selected, int index,
                                                   WatchHistoryItem saved, boolean applyEndPolicy) {
        long position = saved == null ? 0 : Math.max(0, saved.position);
        if (applyEndPolicy && saved != null && saved.duration > 0
                && position >= saved.duration * AppConstants.HISTORY_END_RESTART_RATIO) {
            if (index + 1 < selected.episodes.size()) index++;
            position = 0;
        }
        return new PlaybackSelection(selected, index, position);
    }
}
