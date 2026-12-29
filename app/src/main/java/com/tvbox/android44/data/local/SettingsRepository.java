package com.tvbox.android44.data.local;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.tvbox.android44.BuildConfig;
import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.domain.model.AiProvider;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.data.repository.VideoSourceCatalogRepository;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 设置仓库：每个 key 有安全默认值；未知枚举回退默认；
 * 内置来源只读，自定义来源单独保存、可删除。
 */
public class SettingsRepository {

    /** AI 提供方（可配置数据，不在页面写分支）。 */
    public static final List<AiProvider> AI_PROVIDERS = java.util.Collections.unmodifiableList(
            java.util.Arrays.asList(
                    new AiProvider("deepseek", "DeepSeek", "https://api.deepseek.com", "deepseek-flash"),
                    new AiProvider("qwen", "Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
                    new AiProvider("glm", "GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-5.3"),
                    new AiProvider("kimi", "KIMI", "https://api.moonshot.cn/v1", "kimi-k2.5"),
                    new AiProvider("mimo", "MIMO", "https://api.xiaomimimo.com/v1", "mimo-v2.5")));

    private static final List<AiProvider> LEGACY_AI_PROVIDERS = java.util.Arrays.asList(
            new AiProvider("agnes", "Agnes", "https://apihub.agnes-ai.com/v1/chat/completions", "agnes-2.5-flash"),
            new AiProvider("siliconflow", "SiliconFlow", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct"));

    public static AiProvider findAiProvider(String id) {
        for (AiProvider p : AI_PROVIDERS) if (p.id.equals(id)) return p;
        for (AiProvider p : LEGACY_AI_PROVIDERS) if (p.id.equals(id)) return p;
        return null;
    }

    public static final String FONT_NORMAL = "normal";
    public static final String FONT_LARGE = "large";
    public static final String FONT_XLARGE = "xlarge";
    /** 用户可调字号范围（sp）；16sp 即原有正常字号。 */
    public static final int FONT_SIZE_MIN_SP = 8;
    public static final int FONT_SIZE_MAX_SP = 40;
    public static final int FONT_SIZE_STEP_SP = 1;
    public static final int FONT_SIZE_DEFAULT_SP = 16;

    private static final String PREFS = "settings";
    private static final String KEY_CURRENT_API = "current_api_id";
    private static final String KEY_USE_DEFAULT_APIS = "use_default_apis";
    private static final String KEY_HOME_SOURCE_PROMPT_HANDLED = "home_source_prompt_handled";
    private static final String KEY_CUSTOM_APIS = "custom_apis";
    private static final String KEY_LEGACY_THEME = "theme";
    private static final String KEY_FONT = "font";
    private static final String KEY_FONT_SIZE_SP = "font_size_sp";
    private static final String KEY_LEGACY_FONT_SCALE_PERCENT = "font_scale_percent";
    private static final String KEY_AI_PROVIDER = "ai_provider";
    private static final String KEY_CUSTOM_AI_BASE = "ai_custom_base";
    private static final String KEY_AI_MODEL = "ai_model";
    private static final String KEY_AI_KEY = "ai_key";
    private static final String KEY_AI_MIGRATED = "ai_profiles_migrated";
    private static final String MODEL_PREFIX = "ai_profile_model_";
    private static final String KEY_PREFIX = "ai_profile_key_";
    private static final String KEY_AUTO_LINE = "auto_line_switch";
    private static final String KEY_VOD_STARTUP_WAIT = "vod_startup_wait_seconds";
    private static final String KEY_VOD_BUFFER_WAIT = "vod_buffer_wait_seconds";
    private static final String KEY_VOD_AD_SKIP = "vod_ad_skip";
    private static final String KEY_PICTURE_MODE = "picture_mode";
    private static final String KEY_INTRO_DEFAULT = "intro_skip_seconds";
    private static final String INTRO_OVERRIDE_PREFIX = "intro_skip_";
    public static final int MAX_INTRO_SKIP_SECONDS = 600;
    private static final String KEY_CHECK_UPDATE = "check_update_on_start";
    private static final String KEY_IPTV_URL = "iptv_url";

    private final SharedPreferences prefs;
    private final VideoSourceCatalogRepository catalog;
    private final Gson gson = new Gson();
    private final Type apiListType = new TypeToken<List<ApiLine>>() {
    }.getType();

    public SettingsRepository(Context context) {
        this(context, null);
    }

    public SettingsRepository(Context context, VideoSourceCatalogRepository catalog) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.catalog = catalog;
        if (prefs.contains(KEY_LEGACY_THEME)) prefs.edit().remove(KEY_LEGACY_THEME).apply();
        migrateAiProfile();
    }

    private synchronized void migrateAiProfile() {
        if (prefs.getBoolean(KEY_AI_MIGRATED, false)) return;
        String id = prefs.getString(KEY_AI_PROVIDER, "");
        SharedPreferences.Editor edit = prefs.edit();
        if (findAiProvider(id) != null) {
            if (!prefs.contains(MODEL_PREFIX + id)) edit.putString(MODEL_PREFIX + id, prefs.getString(KEY_AI_MODEL, ""));
            if (!prefs.contains(KEY_PREFIX + id)) edit.putString(KEY_PREFIX + id, prefs.getString(KEY_AI_KEY, ""));
        }
        edit.putBoolean(KEY_AI_MIGRATED, true).commit();
    }

    // ===== 视频来源 =====

    public boolean useDefaultApis() {
        return prefs.getBoolean(KEY_USE_DEFAULT_APIS, true);
    }

    public synchronized void setUseDefaultApis(boolean enabled) {
        SharedPreferences.Editor edit = prefs.edit().putBoolean(KEY_USE_DEFAULT_APIS, enabled);
        saveResolvedApi(edit, enabledApis(enabled, customApis()));
        edit.apply();
    }

    /** The shared set of enabled VOD sources, in selection order. */
    public List<ApiLine> allApis() {
        return enabledApis(useDefaultApis(), customApis());
    }

    private List<ApiLine> enabledApis(boolean useDefaults, List<ApiLine> customs) {
        List<ApiLine> all = new ArrayList<>();
        if (useDefaults) all.addAll(catalog == null ? BuiltInSources.all() : catalog.defaults());
        all.addAll(customs);
        return all;
    }

    public List<ApiLine> customApis() {
        String json = prefs.getString(KEY_CUSTOM_APIS, "[]");
        try {
            List<ApiLine> list = gson.fromJson(json, apiListType);
            if (list != null) {
                return list;
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<ApiLine>();
    }

    /** The first enabled source is the fallback; null means no source is enabled. */
    public ApiLine currentApi() {
        return resolveApi(allApis());
    }

    private ApiLine resolveApi(List<ApiLine> sources) {
        ApiLine chosen = findApi(sources, prefs.getString(KEY_CURRENT_API, "liangzi"));
        return chosen != null ? chosen : sources.isEmpty() ? null : sources.get(0);
    }

    public ApiLine findEnabledApi(String id) {
        return findApi(allApis(), id);
    }

    private static ApiLine findApi(List<ApiLine> sources, String id) {
        for (ApiLine source : sources) if (source.id.equals(id)) return source;
        return null;
    }

    private void saveResolvedApi(SharedPreferences.Editor edit, List<ApiLine> sources) {
        ApiLine chosen = resolveApi(sources);
        if (chosen == null) edit.remove(KEY_CURRENT_API);
        else edit.putString(KEY_CURRENT_API, chosen.id);
    }

    public boolean isPreferredApi(String id) {
        return id.equals(prefs.getString(KEY_CURRENT_API, "liangzi"));
    }

    public boolean isHomeSourcePromptHandled() {
        return prefs.getBoolean(KEY_HOME_SOURCE_PROMPT_HANDLED, false);
    }

    public void markHomeSourcePromptHandled() {
        prefs.edit().putBoolean(KEY_HOME_SOURCE_PROMPT_HANDLED, true).apply();
    }

    public synchronized void setCurrentApi(String id) {
        if (findEnabledApi(id) != null) prefs.edit().putString(KEY_CURRENT_API, id).apply();
    }

    /** 新增自定义来源：随机稳定 ID；URL 规范化；名称去重靠 ID 不靠名称。 */
    public synchronized ApiLine addCustomApi(String name, String baseUrl) {
        String normalUrl = normalizeBaseUrl(baseUrl);
        ApiLine line = new ApiLine("custom-" + UUID.randomUUID().toString().substring(0, 8),
                name.trim(), normalUrl, false);
        List<ApiLine> customs = customApis();
        customs.add(line);
        SharedPreferences.Editor edit = prefs.edit().putString(KEY_CUSTOM_APIS, gson.toJson(customs));
        if (!useDefaultApis()) saveResolvedApi(edit, customs);
        edit.apply();
        return line;
    }

    public synchronized void removeCustomApi(String id) {
        List<ApiLine> customs = customApis();
        List<ApiLine> next = new ArrayList<ApiLine>();
        for (ApiLine l : customs) {
            if (!l.id.equals(id)) {
                next.add(l);
            }
        }
        SharedPreferences.Editor edit = prefs.edit().putString(KEY_CUSTOM_APIS, gson.toJson(next));
        saveResolvedApi(edit, enabledApis(useDefaultApis(), next));
        edit.apply();
    }

    /** URL 规范化：trim、补全末尾 /、限制 http/https。 */
    public static String normalizeBaseUrl(String raw) {
        if (raw == null) {
            return "";
        }
        okhttp3.HttpUrl url = okhttp3.HttpUrl.parse(raw.trim());
        if (url == null) return "";
        String path = url.encodedPath();
        if (!path.endsWith("/")) path += "/";
        return url.newBuilder().encodedPath(path).fragment(null).build().toString();
    }

    /** URL 基本合法性（保存前校验用）。 */
    public static boolean isValidBaseUrl(String raw) {
        return !normalizeBaseUrl(raw).isEmpty();
    }

    // ===== 字体 =====

    public String fontScale() {
        if (!prefs.contains(KEY_FONT_SIZE_SP) && !prefs.contains(KEY_LEGACY_FONT_SCALE_PERCENT)) {
            String f = prefs.getString(KEY_FONT, FONT_NORMAL);
            if (FONT_LARGE.equals(f) || FONT_XLARGE.equals(f)) return f;
        }
        return String.valueOf(fontSizeSp());
    }

    /** 当前实际字号（sp），默认 16；同时兼容旧版三档字号和百分比配置。 */
    public int fontSizeSp() {
        int size;
        if (prefs.contains(KEY_FONT_SIZE_SP)) {
            size = prefs.getInt(KEY_FONT_SIZE_SP, FONT_SIZE_DEFAULT_SP);
        } else if (prefs.contains(KEY_LEGACY_FONT_SCALE_PERCENT)) {
            size = Math.round(FONT_SIZE_DEFAULT_SP
                    * prefs.getInt(KEY_LEGACY_FONT_SCALE_PERCENT, 100) / 100f);
        } else {
            String legacy = prefs.getString(KEY_FONT, FONT_NORMAL);
            size = FONT_LARGE.equals(legacy) ? 19
                    : (FONT_XLARGE.equals(legacy) ? 22 : FONT_SIZE_DEFAULT_SP);
        }
        return clampFontSizeSp(size);
    }

    public float fontScaleValue() {
        if (!prefs.contains(KEY_FONT_SIZE_SP)) {
            if (prefs.contains(KEY_LEGACY_FONT_SCALE_PERCENT)) {
                return prefs.getInt(KEY_LEGACY_FONT_SCALE_PERCENT, 100) / 100f;
            }
            String legacy = prefs.getString(KEY_FONT, FONT_NORMAL);
            if (FONT_LARGE.equals(legacy)) return 1.18f;
            if (FONT_XLARGE.equals(legacy)) return 1.36f;
        }
        return fontSizeSp() / (float) FONT_SIZE_DEFAULT_SP;
    }

    /** 按实际字号设置，超出范围时自动限制在可用范围内。 */
    public void setFontSizeSp(int sizeSp) {
        prefs.edit().remove(KEY_FONT).remove(KEY_LEGACY_FONT_SCALE_PERCENT)
                .putInt(KEY_FONT_SIZE_SP, clampFontSizeSp(sizeSp))
                .apply();
    }

    /** 供设置页 +/- 调用，返回调整后的实际字号（sp）。 */
    public int adjustFontSize(int deltaSp) {
        int current = fontSizeSp();
        int next = clampFontSizeSp(current + deltaSp);
        if (next != current) setFontSizeSp(next);
        return next;
    }

    public void setFontScale(String font) {
        if (FONT_LARGE.equals(font) || FONT_XLARGE.equals(font) || FONT_NORMAL.equals(font)) {
            // 保留旧版档位的精确缩放，便于旧配置升级后保持原字号。
            prefs.edit().remove(KEY_FONT_SIZE_SP).remove(KEY_LEGACY_FONT_SCALE_PERCENT)
                    .putString(KEY_FONT, font).apply();
        } else {
            setFontSizeSp(
                    Math.round(FONT_SIZE_DEFAULT_SP * parseLegacyFontScalePercent(font) / 100f));
        }
    }

    private static int parseLegacyFontScalePercent(String value) {
        if (value == null || value.trim().isEmpty()) return 100;
        try {
            float raw = Float.parseFloat(value.trim());
            if (raw <= 0f) return 100;
            // 兼容 "1.25" 和 "125" 两种数字写法。
            int percent = raw <= 3f ? Math.round(raw * 100f) : Math.round(raw);
            return Math.max(50, Math.min(250, percent));
        } catch (NumberFormatException ignored) {
            return 100;
        }
    }

    private static int clampFontSizeSp(int sizeSp) {
        return Math.max(FONT_SIZE_MIN_SP, Math.min(FONT_SIZE_MAX_SP, sizeSp));
    }

    public int pictureMode() {
        return Math.max(0, Math.min(2, prefs.getInt(KEY_PICTURE_MODE, 0)));
    }

    public void setPictureMode(int mode) {
        if (mode >= 0 && mode <= 2) prefs.edit().putInt(KEY_PICTURE_MODE, mode).apply();
    }

    public int defaultIntroSeconds() {
        return boundedIntroSeconds(prefs.getInt(KEY_INTRO_DEFAULT, 0));
    }

    public void setDefaultIntroSeconds(int seconds) {
        prefs.edit().putInt(KEY_INTRO_DEFAULT, boundedIntroSeconds(seconds)).apply();
    }

    public int introSeconds(String apiId, String movieId) {
        if (apiId == null || movieId == null) return defaultIntroSeconds();
        return boundedIntroSeconds(prefs.getInt(introOverrideKey(apiId, movieId), defaultIntroSeconds()));
    }

    public void setIntroSeconds(String apiId, String movieId, int seconds) {
        if (apiId != null && movieId != null) {
            prefs.edit().putInt(introOverrideKey(apiId, movieId), boundedIntroSeconds(seconds)).apply();
        }
    }

    private static String introOverrideKey(String apiId, String movieId) {
        return INTRO_OVERRIDE_PREFIX + apiId.length() + ":" + apiId + movieId;
    }

    private static int boundedIntroSeconds(int seconds) {
        return Math.max(0, Math.min(MAX_INTRO_SKIP_SECONDS, seconds));
    }

    public int defaultOutroSeconds() {
        return boundedIntroSeconds(prefs.getInt("outro_default_seconds", 0));
    }

    public void setDefaultOutroSeconds(int seconds) {
        prefs.edit().putInt("outro_default_seconds", boundedIntroSeconds(seconds)).apply();
    }

    public int playbackSkipSeconds(boolean outro, String apiId, String movieId, String title, String year) {
        String shared = sharedSkipKey(outro, title, year);
        if (shared != null && prefs.contains(shared)) {
            int value = prefs.getInt(shared, -1);
            return value < 0 ? (outro ? defaultOutroSeconds() : defaultIntroSeconds()) : boundedIntroSeconds(value);
        }
        if (!outro) return introSeconds(apiId, movieId); // Keep existing per-source settings.
        return apiId == null || movieId == null ? defaultOutroSeconds()
                : boundedIntroSeconds(prefs.getInt("outro:" + introOverrideKey(apiId, movieId), defaultOutroSeconds()));
    }

    public void setPlaybackSkipSeconds(boolean outro, String apiId, String movieId, String title, String year, int seconds) {
        SharedPreferences.Editor edit = prefs.edit();
        int bounded = seconds < 0 ? -1 : boundedIntroSeconds(seconds);
        String shared = sharedSkipKey(outro, title, year);
        if (shared != null) edit.putInt(shared, bounded);
        if (apiId != null && movieId != null) {
            String local = (outro ? "outro:" : "") + introOverrideKey(apiId, movieId);
            if (bounded < 0) edit.remove(local);
            else edit.putInt(local, bounded);
        }
        edit.apply();
    }

    public synchronized void migrateIntroSkip(String apiId, String movieId, String title, String year) {
        if (apiId == null || movieId == null) return;
        String shared = sharedSkipKey(false, title, year);
        String legacy = introOverrideKey(apiId, movieId);
        if (shared != null && !prefs.contains(shared) && prefs.contains(legacy)) {
            prefs.edit().putInt(shared, boundedIntroSeconds(prefs.getInt(legacy, 0))).apply();
        }
    }

    private static final java.util.regex.Pattern RELEASE_YEAR = java.util.regex.Pattern.compile("^(\\d{4})(?!\\d)");

    public static String normalizeSkipTitle(String title) {
        return title == null ? "" : java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC)
                .trim().replaceAll("[\\s\\p{Z}]+", " ").toLowerCase(java.util.Locale.ROOT);
    }

    public static String normalizeSkipYear(String year) {
        if (year == null) return "";
        java.util.regex.Matcher match = RELEASE_YEAR.matcher(year.trim());
        if (!match.find()) return "";
        int value = Integer.parseInt(match.group(1));
        return value >= 1800 && value <= 2199 ? match.group(1) : "";
    }

    private static String sharedSkipKey(boolean outro, String title, String year) {
        String release = normalizeSkipYear(year);
        String name = normalizeSkipTitle(title);
        if (release.isEmpty() || name.isEmpty()) return null;
        return "title_skip:" + (outro ? "outro:" : "intro:") + release + ":" + name;
    }

    // ===== AI =====

    public synchronized String aiProviderId() {
        String id = prefs.getString(KEY_AI_PROVIDER, "");
        return (AiProvider.CUSTOM_ID.equals(id) ? customAiProvider() : findAiProvider(id)) == null ? "" : id;
    }

    public synchronized void setAiProvider(String id) {
        AiProvider selected = AiProvider.CUSTOM_ID.equals(id) ? customAiProvider() : findAiProvider(id);
        prefs.edit().putString(KEY_AI_PROVIDER, selected == null ? "" : id).apply();
    }

    public synchronized AiProvider aiProvider() {
        String id = aiProviderId();
        return AiProvider.CUSTOM_ID.equals(id) ? customAiProvider() : findAiProvider(id);
    }

    public synchronized AiProvider customAiProvider() {
        return AiProvider.custom(prefs.getString(KEY_CUSTOM_AI_BASE, ""));
    }

    public synchronized String aiModel() {
        return prefs.getString(MODEL_PREFIX + aiProviderId(), "");
    }

    public synchronized void setAiModel(String model) {
        if (!aiProviderId().isEmpty()) prefs.edit().putString(MODEL_PREFIX + aiProviderId(),
                model == null ? "" : model.trim()).apply();
    }

    public synchronized String aiApiKey() {
        return prefs.getString(KEY_PREFIX + aiProviderId(), "");
    }

    public synchronized void setAiApiKey(String key) {
        if (!aiProviderId().isEmpty()) prefs.edit().putString(KEY_PREFIX + aiProviderId(),
                key == null ? "" : key.trim()).apply();
    }

    /** Save the complete configuration once; a model-list request never invokes this. */
    public synchronized boolean saveAiConfiguration(String id, String model, String key) {
        return saveAiConfiguration(id, "", model, key);
    }

    public synchronized boolean saveAiConfiguration(String id, String address, String model, String key) {
        boolean custom = AiProvider.CUSTOM_ID.equals(id);
        AiProvider provider = custom ? AiProvider.custom(address) : findAiProvider(id);
        if (provider == null || model == null || model.trim().isEmpty()
                || !AiProvider.validApiKey(key)) return false;
        SharedPreferences.Editor edit = prefs.edit();
        if (custom) edit.putString(KEY_CUSTOM_AI_BASE, provider.apiBase);
        return edit.putString(KEY_AI_PROVIDER, id)
                .putString(MODEL_PREFIX + id, model.trim())
                .putString(KEY_PREFIX + id, key.trim()).commit();
    }

    public static final class AiConfiguration {
        public final AiProvider provider;
        public final String model;
        public final String key;
        AiConfiguration(AiProvider provider, String model, String key) {
            this.provider = provider; this.model = model; this.key = key;
        }

        public boolean isReady() {
            return provider != null && model != null && !model.trim().isEmpty() && AiProvider.validApiKey(key);
        }
    }

    public synchronized AiConfiguration aiConfiguration() {
        // Use the public accessors to retain compatibility with injected test settings.
        return new AiConfiguration(aiProvider(), aiModel(), aiApiKey());
    }

    /** 掩码展示。 */
    public static String maskKey(String key) {
        if (key == null || key.isEmpty()) {
            return "未配置";
        }
        if (key.length() <= 8) {
            return "****";
        }
        return key.substring(0, 4) + "****" + key.substring(key.length() - 4);
    }

    // ===== 播放管家 / 更新 =====

    public boolean autoLineSwitch() {
        return prefs.getBoolean(KEY_AUTO_LINE, true);
    }

    public void setAutoLineSwitch(boolean value) {
        prefs.edit().putBoolean(KEY_AUTO_LINE, value).apply();
    }

    public int vodStartupWaitSeconds() {
        return boundVodWait(prefs.getInt(KEY_VOD_STARTUP_WAIT, AppConstants.VOD_STARTUP_WAIT_SECONDS),
                AppConstants.VOD_STARTUP_WAIT_MIN_SECONDS);
    }

    public int vodBufferWaitSeconds() {
        return boundVodWait(prefs.getInt(KEY_VOD_BUFFER_WAIT, AppConstants.VOD_BUFFER_WAIT_SECONDS),
                AppConstants.VOD_BUFFER_WAIT_MIN_SECONDS);
    }

    public void setVodWaitSeconds(int startup, int buffer) {
        prefs.edit()
                .putInt(KEY_VOD_STARTUP_WAIT, boundVodWait(startup, AppConstants.VOD_STARTUP_WAIT_MIN_SECONDS))
                .putInt(KEY_VOD_BUFFER_WAIT, boundVodWait(buffer, AppConstants.VOD_BUFFER_WAIT_MIN_SECONDS))
                .apply();
    }

    private static int boundVodWait(int seconds, int minimum) {
        return Math.max(minimum, Math.min(seconds, AppConstants.VOD_WAIT_MAX_SECONDS));
    }

    public boolean vodAdSkip() {
        return prefs.getBoolean(KEY_VOD_AD_SKIP, false);
    }

    public void setVodAdSkip(boolean value) {
        prefs.edit().putBoolean(KEY_VOD_AD_SKIP, value).apply();
    }

    public boolean checkUpdateOnStart() {
        return prefs.getBoolean(KEY_CHECK_UPDATE, true);
    }

    public String videoDecoderPreference() {
        return prefs.getString("video_decoder_preference", "AUTO");
    }

    public void setVideoDecoderPreference(String value) {
        prefs.edit().putString("video_decoder_preference", value).apply();
    }

    public boolean showPlaybackClock() {
        return prefs.getBoolean("show_playback_clock", true);
    }

    public void setShowPlaybackClock(boolean value) {
        prefs.edit().putBoolean("show_playback_clock", value).apply();
    }

    public boolean showPlaybackProgress() {
        return prefs.getBoolean("show_playback_progress", true);
    }

    public void setShowPlaybackProgress(boolean value) {
        prefs.edit().putBoolean("show_playback_progress", value).apply();
    }

    public boolean showShortcutHints() {
        return prefs.getBoolean("show_shortcut_hints", true);
    }

    public void setShowShortcutHints(boolean value) {
        prefs.edit().putBoolean("show_shortcut_hints", value).apply();
    }

    public boolean showDoubanHot() {
        return prefs.getBoolean("show_douban_hot", true);
    }

    public void setShowDoubanHot(boolean value) {
        prefs.edit().putBoolean("show_douban_hot", value).apply();
    }

    public void setCheckUpdateOnStart(boolean value) {
        prefs.edit().putBoolean(KEY_CHECK_UPDATE, value).apply();
    }

    // ===== 扩展地址 =====

    public String iptvUrl() {
        String saved = prefs.getString(KEY_IPTV_URL, "");
        return isDefaultIptvAddress(saved) ? BuildConfig.IPTV_SOURCE_URL : saved;
    }

    public boolean hasCustomIptvUrl() {
        return !isDefaultIptvAddress(prefs.getString(KEY_IPTV_URL, ""));
    }

    private static boolean isDefaultIptvAddress(String url) {
        return url.isEmpty() || BuildConfig.IPTV_SOURCE_URL.equals(url) || BuildConfig.IPTV_FALLBACK_URL.equals(url);
    }

    /** Keep existing per-channel preferences when the built-in list moves hosts. */
    public static String iptvLineHistoryKey(String url) {
        return BuildConfig.IPTV_SOURCE_URL.equals(url) ? BuildConfig.IPTV_FALLBACK_URL : url;
    }

    public void setIptvUrl(String url) {
        String value = url == null ? "" : url.trim();
        SharedPreferences.Editor edit = prefs.edit();
        if (isDefaultIptvAddress(value)) edit.remove(KEY_IPTV_URL);
        else edit.putString(KEY_IPTV_URL, value);
        edit.apply();
    }

}
