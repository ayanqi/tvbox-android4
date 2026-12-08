#!/usr/bin/env python3
# 为 TVBox4.1+ 源码加入本地 CMS JSON 导入；不修改布局、签名或播放逻辑。
import argparse
from pathlib import Path

FRAGMENT = 'app/src/main/java/com/tvbox/android44/feature/settings/SettingsFragment.java'
REPOSITORY = 'app/src/main/java/com/tvbox/android44/data/local/SettingsRepository.java'
MARK = '// LOCAL_CMS_JSON_IMPORT'

UI = r'''
    // LOCAL_CMS_JSON_IMPORT: 复用现有遥控器可达的管理入口，不修改焦点布局。
    private static final int REQUEST_IMPORT_CMS = 4108;
    private static final int MAX_CMS_BYTES = 2 * 1024 * 1024;

    private void showApiManagement() {
        TvDialogs.singleChoice(getActivity(), "管理自定义接口",
                listOf("导入本地 JSON", "删除自定义接口"), 0,
                new TvDialogs.ChoiceListener() {
                    @Override public void onChoice(int index) {
                        if (index == 0) pickLocalCmsJson();
                        else if (index == 1) manageCustomApis();
                    }
                });
    }

    private void pickLocalCmsJson() {
        // 使用文件选择器授予单文件读取权限，不申请整个存储空间权限。
        String[] actions = Build.VERSION.SDK_INT >= 19
                ? new String[]{Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT}
                : new String[]{Intent.ACTION_GET_CONTENT};
        for (String action : actions) {
            Intent intent = new Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivityForResult(intent, REQUEST_IMPORT_CMS);
                return;
            } catch (ActivityNotFoundException ignored) {
                // 部分老盒子没有 DocumentsUI，尝试普通文件管理器。
            } catch (SecurityException ignored) {
                // 此选择器不可用时继续尝试备用入口。
            }
        }
        toast("盒子没有可用的文件选择器，请安装支持文件选择的文件管理器");
    }

    @Override public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMPORT_CMS || resultCode != Activity.RESULT_OK
                || data == null || data.getData() == null || !isAdded()) return;
        final android.net.Uri uri = data.getData();
        if (!"content".equals(uri.getScheme()) && !"file".equals(uri.getScheme())) {
            toast("请选择本地文件");
            return;
        }
        final Context context = getActivity().getApplicationContext();
        final int generation = viewGeneration;
        TvBoxApp.get().executors().disk().execute(() -> {
            try {
                byte[] bytes;
                try (java.io.InputStream in = context.getContentResolver().openInputStream(uri);
                     java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                    if (in == null) throw new java.io.IOException("不能打开文件");
                    byte[] buffer = new byte[8192];
                    for (int n; (n = in.read(buffer)) != -1;) {
                        if (n > MAX_CMS_BYTES - out.size()) throw new java.io.IOException("文件超过 2 MB");
                        out.write(buffer, 0, n);
                    }
                    bytes = out.toByteArray();
                }
                String text = new String(bytes, "UTF-8");
                if (text.startsWith("\ufeff")) text = text.substring(1);
                final org.json.JSONArray sites = new org.json.JSONObject(text).getJSONArray("sites");
                TvBoxApp.get().executors().main(() -> {
                    if (canShowCmsImport(generation)) previewLocalCms(sites, generation);
                });
            } catch (org.json.JSONException e) {
                reportCmsImport(generation, "格式不正确：需要带 sites 数组的 UTF-8 JSON");
            } catch (java.io.IOException | SecurityException e) {
                reportCmsImport(generation, "无法读取本地文件，或文件超过 2 MB");
            }
        });
    }

    private boolean canShowCmsImport(int generation) {
        return isAdded() && getView() != null && !isHidden() && generation == viewGeneration;
    }

    private void reportCmsImport(int generation, String message) {
        TvBoxApp.get().executors().main(() -> {
            if (canShowCmsImport(generation)) toast(message);
        });
    }

    private void previewLocalCms(org.json.JSONArray sites, int generation) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        SettingsRepository settings = TvBoxApp.get().settings();
        for (ApiLine line : settings.allApis()) {
            seen.add(SettingsRepository.normalizeBaseUrl(line.baseUrl));
        }
        java.util.Map<String, String> candidates = new java.util.LinkedHashMap<>();
        int unsupported = 0, invalid = 0, duplicates = 0;
        for (int i = 0; i < sites.length(); i++) {
            org.json.JSONObject site = sites.optJSONObject(i);
            if (site == null) { invalid++; continue; }
            // 不加载 CSP、JS、JAR 或 XML；只提取 type:1 的名称和 CMS API。
            if (!"1".equals(site.optString("type"))) { unsupported++; continue; }
            Object nameValue = site.opt("name"), apiValue = site.opt("api");
            String name = nameValue instanceof String ? ((String) nameValue).trim() : "";
            String api = apiValue instanceof String ? ((String) apiValue).trim() : "";
            String url = SettingsRepository.localCmsImportUrl(api);
            if (name.isEmpty() || url.isEmpty()) { invalid++; continue; }
            if (!seen.add(url)) { duplicates++; continue; }
            candidates.put(url, name);
        }
        String summary = "可添加 " + candidates.size() + " 个，重复 " + duplicates
                + " 个，不支持的类型 " + unsupported + " 个，无效或不兼容地址 " + invalid + " 个。";
        if (candidates.isEmpty()) {
            new AlertDialog.Builder(getActivity(), R.style.TvDialog).setTitle("没有可导入的 CMS 源")
                    .setMessage(summary).setPositiveButton("知道了", null).show();
            return;
        }
        StringBuilder preview = new StringBuilder(summary).append("\n\n");
        int shown = 0;
        for (String name : candidates.values()) {
            if (shown++ == 8) { preview.append("其余站点未展开。\n"); break; }
            preview.append("· ").append(name.substring(0, Math.min(80, name.length()))).append('\n');
        }
        preview.append("\n不覆盖、不切换当前站点。这里只检查格式，不连接资源站。");
        // V2: 限制预览区高度，按钮放在滚动区外，避免横屏时被裁切。
        Activity activity = getActivity();
        if (activity == null) return;
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        int pad = Math.round(20 * metrics.density);
        TextView body = new TextView(activity);
        body.setText(preview.toString());
        body.setTextSize(16);
        body.setPadding(pad, 0, pad, pad / 2);
        ScrollView scroll = new ScrollView(activity);
        scroll.setFocusable(true);
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.FrameLayout content = new android.widget.FrameLayout(activity);
        int previewHeight = Math.max(1, Math.min(Math.round(132 * metrics.density),
                metrics.heightPixels / 5));
        content.addView(scroll, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, previewHeight));
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.TvDialog)
                .setTitle("导入本地 CMS 源")
                .setView(content)
                .setNegativeButton("取消", null)
                .setPositiveButton("确认导入", (d, which) -> {
                    if (!canShowCmsImport(generation)) return;
                    int added = settings.importLocalCmsApis(candidates);
                    refresh();
                    toast("本次添加 " + added + " 个源，可从「选择视频源」切换");
                }).create();
        dialog.show();
        // 默认焦点放在取消，避免误导入；右键切到确认。
        View cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        View confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (cancel != null && confirm != null) {
            scroll.setId(View.generateViewId());
            cancel.setNextFocusRightId(confirm.getId());
            confirm.setNextFocusLeftId(cancel.getId());
            cancel.setNextFocusUpId(scroll.getId());
            confirm.setNextFocusUpId(scroll.getId());
            scroll.setNextFocusDownId(cancel.getId());
            cancel.requestFocus();
        }
    }

'''

STORE = r'''
    // LOCAL_CMS_JSON_IMPORT: 只接收当前 Retrofit 接法能安全处理的目录式地址。
    public static String localCmsImportUrl(String raw) {
        if (raw == null) return "";
        okhttp3.HttpUrl url = okhttp3.HttpUrl.parse(raw.trim());
        if (url == null || url.encodedQuery() != null || url.encodedFragment() != null
                || !url.encodedUsername().isEmpty() || !url.encodedPassword().isEmpty()) return "";
        String path = url.encodedPath();
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        int lastSlash = path.lastIndexOf('/');
        // api.php/provide/vod 可导入；文件型末段如 api.php 或 json.php 不自动补斜杠。
        if (path.substring(lastSlash + 1).matches("(?i).*(?:\\.|%2e).+")) return "";
        return normalizeBaseUrl(raw);
    }

    /** 批量追加并按规范化 URL 去重；内置来源和当前选择不写入。 */
    public synchronized int importLocalCmsApis(java.util.Map<String, String> candidates) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ApiLine existing : allApis()) seen.add(normalizeBaseUrl(existing.baseUrl));
        List<ApiLine> customs = new ArrayList<>(customApis());
        int added = 0;
        for (java.util.Map.Entry<String, String> entry : candidates.entrySet()) {
            String url = localCmsImportUrl(entry.getKey());
            String name = entry.getValue();
            if (url.isEmpty() || name == null || name.trim().isEmpty() || !seen.add(url)) continue;
            customs.add(new ApiLine("custom-" + UUID.randomUUID().toString().substring(0, 8),
                    name.trim(), url, false));
            added++;
        }
        if (added > 0) prefs.edit().putString(KEY_CUSTOM_APIS, gson.toJson(customs)).apply();
        return added;
    }

'''


def replace_one(text, before, after):
    if text.count(before) != 1:
        raise ValueError('源码与基线不符：' + before.strip())
    return text.replace(before, after, 1)


OLD_CONFIRM = '        TvDialogs.confirm(getActivity(), "导入本地 CMS 源", preview.toString(),\n                new TvDialogs.ConfirmListener() {\n                    @Override public void onConfirm() {\n                        if (!canShowCmsImport(generation)) return;\n                        int added = settings.importLocalCmsApis(candidates);\n                        refresh();\n                        toast("本次添加 " + added + " 个源，可从「选择视频源」切换");\n                    }\n                });'
NEW_CONFIRM = '        // V2: 限制预览区高度，按钮放在滚动区外，避免横屏时被裁切。\n        Activity activity = getActivity();\n        if (activity == null) return;\n        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();\n        int pad = Math.round(20 * metrics.density);\n        TextView body = new TextView(activity);\n        body.setText(preview.toString());\n        body.setTextSize(16);\n        body.setPadding(pad, 0, pad, pad / 2);\n        ScrollView scroll = new ScrollView(activity);\n        scroll.setFocusable(true);\n        scroll.addView(body, new ScrollView.LayoutParams(\n                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));\n        android.widget.FrameLayout content = new android.widget.FrameLayout(activity);\n        int previewHeight = Math.max(1, Math.min(Math.round(132 * metrics.density),\n                metrics.heightPixels / 5));\n        content.addView(scroll, new android.widget.FrameLayout.LayoutParams(\n                ViewGroup.LayoutParams.MATCH_PARENT, previewHeight));\n        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.TvDialog)\n                .setTitle("导入本地 CMS 源")\n                .setView(content)\n                .setNegativeButton("取消", null)\n                .setPositiveButton("确认导入", (d, which) -> {\n                    if (!canShowCmsImport(generation)) return;\n                    int added = settings.importLocalCmsApis(candidates);\n                    refresh();\n                    toast("本次添加 " + added + " 个源，可从「选择视频源」切换");\n                }).create();\n        dialog.show();\n        // 默认焦点放在取消，避免误导入；右键切到确认。\n        View cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);\n        View confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);\n        if (cancel != null && confirm != null) {\n            scroll.setId(View.generateViewId());\n            cancel.setNextFocusRightId(confirm.getId());\n            confirm.setNextFocusLeftId(cancel.getId());\n            cancel.setNextFocusUpId(scroll.getId());\n            confirm.setNextFocusUpId(scroll.getId());\n            scroll.setNextFocusDownId(cancel.getId());\n            cancel.requestFocus();\n        }'

def transform(fragment, repo):
    if MARK in fragment and MARK in repo:
        if NEW_CONFIRM in fragment:
            return fragment, repo
        return replace_one(fragment, OLD_CONFIRM, NEW_CONFIRM), repo
    if MARK in fragment or MARK in repo:
        raise ValueError('检测到部分补丁，请先恢复原始文件')
    if 'void onActivityResult(' in fragment or ' = 4108;' in fragment:
        raise ValueError('文件选择回调或请求编号已存在，需手动合并')
    fragment = replace_one(fragment, 'manageCustomApis();', 'showApiManagement();')
    fragment = replace_one(fragment, 'private void manageCustomApis() {', UI.strip('\n') + '\n\n    private void manageCustomApis() {')
    fragment = fragment.replace('暂无自定义接口，请先扫码添加接口', '暂无自定义接口，可扫码添加或导入本地 JSON')
    repo = replace_one(repo, 'public ApiLine addCustomApi(', 'public synchronized ApiLine addCustomApi(')
    repo = replace_one(repo, 'public void removeCustomApi(', 'public synchronized void removeCustomApi(')
    repo = replace_one(repo, '    /** URL 规范化：trim、补全末尾 /、限制 http/https。 */'.strip(),
                       STORE.strip('\n') + '\n\n    /** URL 规范化：trim、补全末尾 /、限制 http/https。 */')
    return fragment, repo


def main():
    parser = argparse.ArgumentParser(description='给 TVBox4.1+ 加本地 CMS JSON 导入入口。')
    parser.add_argument('project', type=Path, help='Android 工程根目录（包含 app 目录）')
    parser.add_argument('--apply', action='store_true', help='写入改动；默认只检查')
    args = parser.parse_args()
    paths = [args.project / FRAGMENT, args.project / REPOSITORY]
    try:
        original = [p.read_text(encoding='utf-8-sig') for p in paths]
        updated = transform(*original)
        if tuple(original) == updated:
            print('源码已包含补丁。')
            return
        if not args.apply:
            print('两份源码的插入位置检查通过；加 --apply 才会写入。')
            return
        backups = [p.with_name(p.name + '.local-json-v2.bak') for p in paths]
        if any(p.exists() for p in backups):
            raise ValueError('备份已存在，为避免覆盖请先移开 .local-json-v2.bak')
        for p, backup in zip(paths, backups):
            backup.write_bytes(p.read_bytes())
        for p, text in zip(paths, updated):
            p.write_text(text, encoding='utf-8')
        print('已修改两份源码并保存备份；请通过原工程重新构建 APK。')
    except (OSError, ValueError) as e:
        parser.exit(1, '未完成：' + str(e) + '\n')


if __name__ == '__main__':
    main()
