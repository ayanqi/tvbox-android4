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

    private static final String PREFS = "settings";
    private static final String KEY_CURRENT_API = "current_api_id";
    private static final String KEY_HOME_SOURCE_PROMPT_HANDLED = "home_source_prompt_handled";
    private static final String KEY_CUSTOM_APIS = "custom_apis";
    private static final String KEY_LEGACY_THEME = "theme";
    private static final String KEY_FONT = "font";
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
    private static final String KEY_PLATFORM_URL = "platform_live_url";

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

    /** 全部可用来源：内置在前 + 自定义在后。 */
    public List<ApiLine> allApis() {
        List<ApiLine> all = catalog == null ? BuiltInSources.all() : new ArrayList<>(catalog.defaults());
        all.addAll(customApis());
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

    /** 当前主来源；未知 ID 回退第一个内置来源。 */
    public ApiLine currentApi() {
        String id = prefs.getString(KEY_CURRENT_API, "liangzi");
        List<ApiLine> sources = allApis();
        for (ApiLine l : sources) {
            if (l.id.equals(id)) {
                return l;
            }
        }
        return sources.get(0);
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

    public void setCurrentApi(String id) {
        for (ApiLine l : allApis()) {
            if (l.id.equals(id)) {
                prefs.edit().putString(KEY_CURRENT_API, id).apply();
                return;
            }
        }
    }

    /** 新增自定义来源：随机稳定 ID；URL 规范化；名称去重靠 ID 不靠名称。 */
    public ApiLine addCustomApi(String name, String baseUrl) {
        String normalUrl = normalizeBaseUrl(baseUrl);
        ApiLine line = new ApiLine("custom-" + UUID.randomUUID().toString().substring(0, 8),
                name.trim(), normalUrl, false);
        List<ApiLine> customs = customApis();
        customs.add(line);
        prefs.edit().putString(KEY_CUSTOM_APIS, gson.toJson(customs)).apply();
        return line;
    }

    public void removeCustomApi(String id) {
        List<ApiLine> customs = customApis();
        List<ApiLine> next = new ArrayList<ApiLine>();
        for (ApiLine l : customs) {
            if (!l.id.equals(id)) {
                next.add(l);
            }
        }
        prefs.edit().putString(KEY_CUSTOM_APIS, gson.toJson(next)).apply();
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
        String f = prefs.getString(KEY_FONT, FONT_NORMAL);
        if (FONT_LARGE.equals(f) || FONT_XLARGE.equals(f)) {
            return f;
        }
        return FONT_NORMAL;
    }

    public void setFontScale(String font) {
        String f = FONT_LARGE.equals(font) ? FONT_LARGE
                : (FONT_XLARGE.equals(font) ? FONT_XLARGE : FONT_NORMAL);
        prefs.edit().putString(KEY_FONT, f).apply();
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
        return prefs.getString(KEY_IPTV_URL, BuildConfig.IPTV_SOURCE_URL);
    }

    public void setIptvUrl(String url) {
        prefs.edit().putString(KEY_IPTV_URL, url == null ? "" : url.trim()).apply();
    }

    public String platformLiveUrl() {
        return prefs.getString(KEY_PLATFORM_URL, BuildConfig.PLATFORM_LIVE_URL);
    }

    public void setPlatformLiveUrl(String url) {
        prefs.edit().putString(KEY_PLATFORM_URL, url == null ? "" : url.trim()).apply();
    }
}
