#!/usr/bin/env python3
# 为 TVBox4.1+ 加入本地 CMS JSON 导入（v2：内置文件夹浏览，兼容安卓 4.4 电视盒子）。
import argparse
from pathlib import Path

FRAGMENT = 'app/src/main/java/com/tvbox/android44/feature/settings/SettingsFragment.java'
REPOSITORY = 'app/src/main/java/com/tvbox/android44/data/local/SettingsRepository.java'
MANIFEST = 'app/src/main/AndroidManifest.xml'
MARK = '// LOCAL_CMS_JSON_IMPORT'
READ_PERM = 'android.permission.READ_EXTERNAL_STORAGE'

UI = r'''
    // LOCAL_CMS_JSON_IMPORT: 复用「管理接口」入口；内置文件夹浏览，不依赖系统文件选择器。
    private static final int REQUEST_IMPORT_CMS = 4108;
    private static final int REQUEST_READ_STORAGE = 4109;
    private static final int MAX_CMS_BYTES = 2 * 1024 * 1024;
    private File browseDir;

    private interface CmsStreamOpener {
        java.io.InputStream open() throws java.io.IOException;
    }

    private void showApiManagement() {
        TvDialogs.singleChoice(getActivity(), "管理自定义接口",
                listOf("从本机文件夹导入 JSON", "用系统文件选择器导入", "删除自定义接口"), 0,
                new TvDialogs.ChoiceListener() {
                    @Override public void onChoice(int index) {
                        if (index == 0) startLocalJsonBrowser();
                        else if (index == 1) pickLocalCmsJson();
                        else if (index == 2) manageCustomApis();
                    }
                });
    }

    // ===== 内置文件夹浏览（遥控器、触屏都可操作） =====
    private void startLocalJsonBrowser() {
        if (!isAdded() || getContext() == null) return;
        // 安卓 6~10 需要运行时授权；安卓 4.4 安装时已授予。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && ContextCompat.checkSelfPermission(getContext(), Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_READ_STORAGE);
            return;
        }
        if (Build.VERSION.SDK_INT >= 30) toast("安卓 11 及以上可能看不到 JSON，可改用系统文件选择器");
        if (browseDir != null && browseDir.isDirectory() && browseDir.canRead()) showJsonDirectory(browseDir);
        else showStorageRoots();
    }

    private void showStorageRoots() {
        // 收集内部存储、下载目录和 U 盘/SD 卡挂载点，按真实路径去重。
        final List<File> roots = new ArrayList<File>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        File internal = android.os.Environment.getExternalStorageDirectory();
        addStorageRoot(roots, seen, internal);
        addStorageRoot(roots, seen, new File(internal, "Download"));
        for (String base : new String[]{"/storage", "/mnt", "/mnt/usb_storage", "/mnt/media_rw"}) {
            File[] children = new File(base).listFiles();
            if (children == null) continue;
            for (File child : children) {
                String name = child.getName();
                if ("self".equals(name) || "emulated".equals(name) || "secure".equals(name)
                        || "asec".equals(name) || "obb".equals(name)) continue;
                addStorageRoot(roots, seen, child);
            }
        }
        if (roots.isEmpty()) {
            toast("没有找到可读取的存储位置，请改用系统文件选择器");
            return;
        }
        List<String> labels = new ArrayList<String>();
        for (File f : roots) labels.add(f.getAbsolutePath());
        new AlertDialog.Builder(getActivity(), R.style.TvDialog)
                .setTitle("选择存储位置")
                .setItems(labels.toArray(new String[0]), (d, which) -> showJsonDirectory(roots.get(which)))
                .setNegativeButton("取消", null)
                .show();
    }

    private static void addStorageRoot(List<File> roots, java.util.Set<String> seen, File dir) {
        if (dir == null || !dir.isDirectory() || !dir.canRead()) return;
        String[] list = dir.list();
        if (list == null || list.length == 0) return;
        String key;
        try { key = dir.getCanonicalPath(); } catch (java.io.IOException e) { key = dir.getAbsolutePath(); }
        if (seen.add(key)) roots.add(dir);
    }

    private void showJsonDirectory(final File dir) {
        if (!isAdded() || getActivity() == null) return;
        File[] files = dir.listFiles();
        if (files == null) {
            toast("无法读取此文件夹");
            browseDir = null;
            showStorageRoots();
            return;
        }
        browseDir = dir;
        List<File> dirs = new ArrayList<File>();
        List<File> jsons = new ArrayList<File>();
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            String lower = f.getName().toLowerCase(java.util.Locale.ROOT);
            if (f.isDirectory()) dirs.add(f);
            else if (lower.endsWith(".json") || lower.endsWith(".txt")) jsons.add(f);
        }
        java.util.Comparator<File> byName = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
        java.util.Collections.sort(dirs, byName);
        java.util.Collections.sort(jsons, byName);
        final List<File> targets = new ArrayList<File>();
        List<String> labels = new ArrayList<String>();
        labels.add("<< 返回存储位置列表");
        targets.add(null);
        File parent = dir.getParentFile();
        if (parent != null && parent.canRead() && parent.list() != null) {
            labels.add(".. 上一级");
            targets.add(parent);
        }
        for (File f : jsons) {
            labels.add("[JSON] " + f.getName() + "  (" + Formatter.formatFileSize(getActivity(), f.length()) + ")");
            targets.add(f);
        }
        for (File f : dirs) {
            labels.add("[文件夹] " + f.getName());
            targets.add(f);
        }
        String title = dir.getAbsolutePath() + (jsons.isEmpty() ? "（此处没有 JSON）" : "");
        new AlertDialog.Builder(getActivity(), R.style.TvDialog)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    File target = targets.get(which);
                    if (target == null) { browseDir = null; showStorageRoots(); }
                    else if (target.isDirectory()) showJsonDirectory(target);
                    else loadLocalCmsJson(() -> new java.io.FileInputStream(target));
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ===== 系统文件选择器（备用） =====
    private void pickLocalCmsJson() {
        // 安卓 4.4 上 GET_CONTENT 能列出已安装的文件管理器，优先使用。
        String[] actions = Build.VERSION.SDK_INT >= 19
                ? new String[]{Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT}
                : new String[]{Intent.ACTION_GET_CONTENT};
        for (String action : actions) {
            Intent intent = new Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivityForResult(intent, REQUEST_IMPORT_CMS);
                return;
            } catch (ActivityNotFoundException ignored) {
            } catch (SecurityException ignored) {
            }
        }
        toast("盒子没有可用的文件选择器，请用「从本机文件夹导入 JSON」");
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
        final android.content.ContentResolver resolver = getActivity().getApplicationContext().getContentResolver();
        loadLocalCmsJson(() -> {
            java.io.InputStream in = resolver.openInputStream(uri);
            if (in == null) throw new java.io.IOException("不能打开文件");
            return in;
        });
    }

    // ===== 读取 + 预览 + 导入 =====
    private void loadLocalCmsJson(final CmsStreamOpener opener) {
        final int generation = viewGeneration;
        TvBoxApp.get().executors().disk().execute(() -> {
            try {
                byte[] bytes;
                try (java.io.InputStream in = opener.open();
                     java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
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
        TvDialogs.confirm(getActivity(), "导入本地 CMS 源", preview.toString(),
                new TvDialogs.ConfirmListener() {
                    @Override public void onConfirm() {
                        if (!canShowCmsImport(generation)) return;
                        int added = settings.importLocalCmsApis(candidates);
                        refresh();
                        toast("本次添加 " + added + " 个源，可从「选择视频源」或首页来源栏切换");
                    }
                });
    }

'''

PERM_RESULT = '''        if (requestCode == REQUEST_READ_STORAGE) {
            // LOCAL_CMS_JSON_IMPORT: 授权后继续打开文件夹浏览。
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) startLocalJsonBrowser();
            else toast("没有存储读取权限，可改用系统文件选择器");
            return;
        }
        if (requestCode != REQUEST_SAVE_APK_STORAGE) {'''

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
        raise ValueError('源码与基线不符：' + before.strip()[:60])
    return text.replace(before, after, 1)


def transform(fragment, repo, manifest):
    if MARK in fragment and MARK in repo and READ_PERM in manifest:
        return fragment, repo, manifest
    if MARK in fragment or MARK in repo:
        raise ValueError('检测到旧版或部分补丁，请先恢复原始 Java 文件')
    if 'void onActivityResult(' in fragment or ' = 4108;' in fragment or ' = 4109;' in fragment:
        raise ValueError('文件选择回调或请求编号已存在，需手动合并')
    fragment = replace_one(fragment, 'manageCustomApis();', 'showApiManagement();')
    fragment = replace_one(fragment, 'private void manageCustomApis() {',
                           UI.strip('\n') + '\n\n    private void manageCustomApis() {')
    fragment = replace_one(fragment, '        if (requestCode != REQUEST_SAVE_APK_STORAGE) {', PERM_RESULT)
    fragment = fragment.replace('暂无自定义接口，请先扫码添加接口', '暂无自定义接口，可扫码添加或导入本地 JSON')
    # 中文备注：新版上游方法已经有 synchronized，不再重复替换导致 Action 失败。
    for plain, locked in [
        ('public ApiLine addCustomApi(', 'public synchronized ApiLine addCustomApi('),
        ('public void removeCustomApi(', 'public synchronized void removeCustomApi('),
    ]:
        plain_count, locked_count = repo.count(plain), repo.count(locked)
        if plain_count + locked_count != 1:
            raise ValueError('方法签名不唯一或源码已变化：' + plain)
        if plain_count == 1:
            repo = replace_one(repo, plain, locked)
    repo = replace_one(repo, '    /** URL 规范化：trim、补全末尾 /、限制 http/https。 */'.strip(),
                       STORE.strip('\n') + '\n\n    /** URL 规范化：trim、补全末尾 /、限制 http/https。 */')
    if READ_PERM not in manifest:
        # 安卓 4.4 安装时即授予；用于内置文件夹浏览读取 /sdcard 和 U 盘。
        manifest = replace_one(manifest, '<application',
                               '<uses-permission android:name="' + READ_PERM + '" />\n\n    <application')
    return fragment, repo, manifest


def main():
    parser = argparse.ArgumentParser(description='给 TVBox4.1+ 加本地 CMS JSON 导入入口。')
    parser.add_argument('project', type=Path, help='Android 工程根目录（包含 app 目录）')
    parser.add_argument('--apply', action='store_true', help='写入改动；默认只检查')
    args = parser.parse_args()
    paths = [args.project / FRAGMENT, args.project / REPOSITORY, args.project / MANIFEST]
    try:
        original = [p.read_text(encoding='utf-8-sig') for p in paths]
        updated = transform(*original)
        if tuple(original) == updated:
            print('源码已包含补丁。')
            return
        if not args.apply:
            print('插入位置检查通过；加 --apply 才会写入。')
            return
        for p, old, new in zip(paths, original, updated):
            if old == new:
                continue
            backup = p.with_name(p.name + '.local-json.bak')
            if backup.exists():
                raise ValueError('备份已存在，为避免覆盖请先移开 .local-json.bak')
            backup.write_text(old, encoding='utf-8')
            p.write_text(new, encoding='utf-8')
        print('已修改源码并保存备份；请重新构建 APK。')
    except (OSError, ValueError) as e:
        parser.exit(1, '未完成：' + str(e) + '\n')


if __name__ == '__main__':
    main()
