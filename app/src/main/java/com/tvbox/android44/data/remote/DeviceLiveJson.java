package com.tvbox.android44.data.remote;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads bounded public bootstrap data as JSON; never evaluates a page script. */
final class DeviceLiveJson {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Pattern PACE = Pattern.compile("self\\.__pace_f\\.push\\(\\[\\s*1\\s*,\\s*");
    private static final Pattern TEXT_RECORD = Pattern.compile("([0-9a-fA-F]{1,8}):T([0-9a-fA-F]{1,8}),");

    static JsonElement parse(String text) {
        if (text == null || text.isEmpty() || text.length() > 4 * 1024 * 1024) return null;
        try { return JsonParser.parseString(text); }
        catch (RuntimeException | StackOverflowError ignored) { return null; }
    }

    static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    static JsonObject obj(JsonObject root, String key) { return object(value(root, key)); }
    static JsonElement value(JsonObject root, String key) { return root == null ? null : root.get(key); }

    static String text(JsonObject root, String... keys) {
        for (String key : keys) {
            String value = text(value(root, key));
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    static String text(JsonElement value) {
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    static boolean on(JsonObject value, String key) {
        String text = text(value, key);
        return "1".equals(text) || "true".equalsIgnoreCase(text);
    }

    static JsonArray array(JsonObject root, String key) {
        JsonElement value = value(root, key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    static List<JsonObject> rows(JsonObject root, String key) {
        return objects(array(root, key));
    }

    static List<JsonObject> objects(JsonArray array) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement entry : array) {
            if (entry.isJsonObject()) out.add(entry.getAsJsonObject());
            if (out.size() == 1024) break;
        }
        return out;
    }

    static int number(String text, int fallback) {
        try { return Integer.parseInt(text); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    static JsonObject api(String body) throws IOException {
        JsonObject root = object(parse(body));
        if (root == null) throw DeviceLiveHttp.unavailable();
        String code = text(root, "code");
        if (code.startsWith("-")) code = code.substring(1);
        if ("101".equals(code) || "352".equals(code) || "401".equals(code)
                || "403".equals(code) || "412".equals(code)) throw DeviceLiveHttp.restricted();
        if ("429".equals(code)) throw new DeviceLiveHttp.PublicFailure("平台请求过于频繁，请稍后重试");
        if (!code.isEmpty() && !"0".equals(code)) throw DeviceLiveHttp.unavailable();
        return root;
    }

    static List<JsonElement> staticValues(String body, String marker, char opening, boolean allowUndefined) {
        List<JsonElement> out = new ArrayList<>();
        Matcher matches = Pattern.compile(marker).matcher(body);
        for (int i = 0; i < 24 && matches.find(); i++) {
            int start = matches.end();
            if (start >= body.length() || body.charAt(start) != opening) continue;
            int end = valueEnd(body, start);
            if (end < 0) continue;
            String raw = body.substring(start, end);
            if (allowUndefined) raw = replaceUndefined(raw);
            JsonElement item = parse(raw);
            if (item != null) out.add(item);
        }
        return out;
    }

    static JsonObject first(String body, String marker, boolean allowUndefined) {
        List<JsonElement> entries = staticValues(body, marker, '{', allowUndefined);
        return entries.isEmpty() ? null : object(entries.get(0));
    }

    private static int quotedEnd(String text, int start) {
        if (start >= text.length() || text.charAt(start) != '"') return -1;
        for (int i = start + 1; i < text.length(); i++) {
            if (text.charAt(i) == '\\') i++;
            else if (text.charAt(i) == '"') return i + 1;
        }
        return -1;
    }

    private static int valueEnd(String text, int start) {
        int depth = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                int end = quotedEnd(text, i);
                if (end < 0) return -1;
                i = end - 1;
            } else if (c == '[' || c == '{') {
                if (++depth > 100) return -1;
            } else if ((c == ']' || c == '}') && --depth == 0) return i + 1;
        }
        return -1;
    }

    private static String replaceUndefined(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length();) {
            if (raw.charAt(i) == '"') {
                int end = quotedEnd(raw, i);
                if (end < 0) return raw;
                out.append(raw, i, end);
                i = end;
            } else if (raw.startsWith("undefined", i)
                    && (i == 0 || !wordCharacter(raw.charAt(i - 1)))
                    && (i + 9 == raw.length() || !wordCharacter(raw.charAt(i + 9)))) {
                out.append("null");
                i += 9;
            } else out.append(raw.charAt(i++));
        }
        return out.toString();
    }

    private static boolean wordCharacter(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    static String bootstrap(String page) {
        StringBuilder joined = new StringBuilder();
        Matcher matches = PACE.matcher(page);
        for (int i = 0; matches.find(); i++) {
            int end = quotedEnd(page, matches.end());
            if (i == 128 || end < 0) return page;
            int bracket = skipSpace(page, end);
            int paren = skipSpace(page, bracket + 1);
            if (paren >= page.length() || page.charAt(bracket) != ']' || page.charAt(paren) != ')') return page;
            JsonElement item = parse(page.substring(matches.end(), end));
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) return page;
            joined.append(item.getAsString());
        }
        return joined.length() == 0 ? page : joined.toString();
    }

    private static int skipSpace(String text, int start) {
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        return start;
    }

    static String referencedText(String bootstrap, String reference) {
        if (!reference.matches("\\$[0-9a-fA-F]{1,8}")) return "";
        byte[] bytes = bootstrap.getBytes(UTF8);
        for (int offset = 0; offset < bytes.length;) {
            String prefix = new String(bytes, offset, Math.min(20, bytes.length - offset), UTF8);
            Matcher record = TEXT_RECORD.matcher(prefix);
            if (record.lookingAt()) {
                long count = Long.parseLong(record.group(2), 16);
                int start = offset + record.end();
                if (count > 524288 || start + count > bytes.length) return "";
                if (reference.substring(1).equals(record.group(1))) return new String(bytes, start, (int) count, UTF8);
                offset = start + (int) count;
            } else {
                while (offset < bytes.length && bytes[offset] != '\n') offset++;
                offset++;
            }
        }
        return "";
    }

    static boolean restricted(JsonObject object) {
        for (String key : new String[]{"isPayRoom", "isSecret", "isRedirectHuya", "is_paid", "pay_status",
                "is_secret", "privateRoom", "pass" + "word_required", "pwd", "is_pass" + "word", "is_locked", "is_hidden",
                "encrypted", "is_encrypted", "login_required", "need_login", "needLogin", "need_sign",
                "mosaic_status", "drm", "is_drm", "drm_type", "verify_center_decision_conf",
                "verification_required", "isLocked", "isPrivate", "privateLive", "needLoginToWatchHD"}) {
            JsonElement elem = value(object, key);
            String flag = text(elem);
            if (elem != null && !elem.isJsonNull() && (!elem.isJsonPrimitive()
                    || (!flag.isEmpty() && !"0".equals(flag) && !"false".equalsIgnoreCase(flag)))) return true;
        }
        return false;
    }

    static void check(JsonObject... values) throws IOException {
        for (JsonObject value : values) if (restricted(value)) throw DeviceLiveHttp.restricted();
    }

    private DeviceLiveJson() {}
}
