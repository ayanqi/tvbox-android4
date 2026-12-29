#!/usr/bin/env python3
# 补丁2：适配新版 browseHeader 首页结构，保留遥控器/触屏切源。
import argparse
import re
from pathlib import Path

HOME = 'app/src/main/java/com/tvbox/android44/feature/home/HomeFragment.java'
MARK = '// HOME_SOURCE_SWITCH'
METHODS = r'''
    // HOME_SOURCE_SWITCH: 遥控器左右预览，800 毫秒后切换；触屏左右切换、中间选源。
    private static final long SOURCE_SWITCH_DELAY_MS = 800;
    private int previewSourceIndex = -1;
    private final Runnable commitSourceSwitch = this::commitPreviewSource;

    private void setupHomeSourceSwitcher() {
        if (sourceStats == null) return;
        sourceStats.setVisibility(View.VISIBLE);
        int pad = (int) (getResources().getDisplayMetrics().density * 10);
        sourceStats.setPadding(pad, pad / 2, pad, pad / 2);
        sourceStats.setFocusable(true);
        sourceStats.setFocusableInTouchMode(false);
        sourceStats.setClickable(true);
        sourceStats.setOnFocusChangeListener((v, hasFocus) -> {
            v.setBackgroundColor(hasFocus ? 0x4DFFFFFF : 0x00000000);
            if (!hasFocus && previewSourceIndex >= 0) {
                v.removeCallbacks(commitSourceSwitch);
                commitPreviewSource();
            }
        });
        sourceStats.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN)
                stepSource(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            return true;
        });
        sourceStats.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) return true;
            if (action != android.view.MotionEvent.ACTION_UP)
                return action == android.view.MotionEvent.ACTION_MOVE;
            float x = event.getX();
            int w = Math.max(1, v.getWidth());
            if (x < w / 3f) stepSource(-1);
            else if (x > w * 2f / 3f) stepSource(1);
            else v.performClick();
            return true;
        });
        sourceStats.setOnClickListener(v -> {
            if (previewSourceIndex >= 0) {
                v.removeCallbacks(commitSourceSwitch);
                commitPreviewSource();
            } else showHomeSourcePicker();
        });
    }

    private int currentSourceIndex(List<ApiLine> all) {
        for (int i = 0; i < all.size(); i++)
            if (activeApi != null && all.get(i).id.equals(activeApi.id)) return i;
        return 0;
    }

    private void stepSource(int step) {
        if (!sourceReady || activeApi == null || sourceStats == null || !isAdded()) return;
        List<ApiLine> all = TvBoxApp.get().settings().allApis();
        if (all.size() < 2) {
            android.widget.Toast.makeText(getActivity(), "只有一个视频源，无需切换", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        int index = previewSourceIndex >= 0 && previewSourceIndex < all.size()
                ? previewSourceIndex : currentSourceIndex(all);
        index = (index + step + all.size()) % all.size();
        previewSourceIndex = index;
        ApiLine api = all.get(index);
        sourceStats.setText("◀ " + api.name + (api.builtIn ? "" : "（自定义）")
                + " " + (index + 1) + "/" + all.size() + " ▶");
        sourceStats.removeCallbacks(commitSourceSwitch);
        sourceStats.postDelayed(commitSourceSwitch, SOURCE_SWITCH_DELAY_MS);
    }

    private void showHomeSourcePicker() {
        if (!sourceReady || activeApi == null || getActivity() == null) return;
        final List<ApiLine> all = TvBoxApp.get().settings().allApis();
        if (all.isEmpty()) return;
        List<String> names = new ArrayList<String>();
        for (ApiLine a : all) names.add(a.name + (a.builtIn ? "" : "（自定义）"));
        com.tvbox.android44.common.TvDialogs.singleChoice(getActivity(), "选择视频源", names,
                currentSourceIndex(all), new com.tvbox.android44.common.TvDialogs.ChoiceListener() {
                    @Override public void onChoice(int index) {
                        if (index < 0 || index >= all.size()) return;
                        // 直接选源时按 ID 查找，避免弹窗期间列表变化造成错选。
                        List<ApiLine> latest = TvBoxApp.get().settings().allApis();
                        for (int i = 0; i < latest.size(); i++) {
                            if (latest.get(i).id.equals(all.get(index).id)) {
                                previewSourceIndex = i;
                                commitPreviewSource();
                                break;
                            }
                        }
                    }
                });
    }

    private void commitPreviewSource() {
        int index = previewSourceIndex;
        previewSourceIndex = -1;
        if (index < 0 || !sourceReady || !isAdded() || getView() == null) return;
        List<ApiLine> all = TvBoxApp.get().settings().allApis();
        if (index >= all.size()) { renderStatus(); return; }
        ApiLine picked = all.get(index);
        if (activeApi != null && preferredApi != null
                && picked.id.equals(activeApi.id) && picked.id.equals(preferredApi.id)) {
            renderStatus();
            return;
        }
        TvBoxApp.get().settings().setCurrentApi(picked.id);
        TvBoxApp.get().movies().invalidateAll();
        onPreferredSourceSelected();
    }

    private void decorateSourceSwitcher() {
        if (sourceStats == null || previewSourceIndex >= 0) return;
        sourceStats.setText("◀ " + sourceStats.getText() + " ▶");
    }
'''


def replace_unique(text, pattern, replacement, label):
    matches = list(re.finditer(pattern, text, flags=re.MULTILINE))
    if len(matches) != 1:
        raise ValueError(f'{label}：需要唯一匹配，实际 {len(matches)} 处；源码可能已更新')
    m = matches[0]
    return text[:m.start()] + replacement(m) + text[m.end():]


def transform(home):
    # 中文备注：标记存在时还检查关键方法，避免误判半成品补丁。
    if MARK in home:
        required = ['setupHomeSourceSwitcher();', 'decorateSourceSwitcher();',
                    'private void commitPreviewSource()', 'removeCallbacks(commitSourceSwitch)']
        if all(s in home for s in required):
            return home
        raise ValueError('检测到不完整的旧补丁，请恢复原始 HomeFragment.java 后重试')
    if 'private void setupHomeSourceSwitcher(' in home:
        raise ValueError('存在未标记的切源方法，停止以避免重复插入')
    # 中文备注：新版来源栏绑定在 browseHeader，旧版可能绑定在 root；在绑定之后安装事件。
    home = replace_unique(home,
        r'(?m)^[ \t]*sectionTitle\s*=\s*(?:browseHeader|root)\.findViewById\(R\.id\.home_section_title\);[ \t]*$',
        lambda m: m.group(0) + '\n        setupHomeSourceSwitcher();', '首页来源栏绑定位置')
    # 中文备注：只在 renderStatus 方法末尾装饰，避免误匹配其他 setStatusText 调用。
    home = replace_unique(home,
        r'(?m)^[ \t]*setStatusText\(text\);[ \t]*$',
        lambda m: m.group(0) + '\n        decorateSourceSwitcher();', '状态文字更新位置')
    # 中文备注：视图销毁时取消延迟任务，避免旧 View 上的 Runnable 残留。
    home = replace_unique(home,
        r'(?m)^[ \t]*sourceReady\s*=\s*false;[ \t]*$',
        lambda m: m.group(0) + '\n        if (sourceStats != null) sourceStats.removeCallbacks(commitSourceSwitch);\n        previewSourceIndex = -1;',
        '销毁时清理位置')
    home = replace_unique(home, r'(?m)^[ \t]*// ===== 交互 =====[ \t]*$',
                          lambda m: METHODS.rstrip() + '\n\n' + m.group(0), '交互方法插入位置')
    return home


def main():
    parser = argparse.ArgumentParser(description='TVBox4.1+ 首页切源补丁（适配 browseHeader）')
    parser.add_argument('project', type=Path, help='Android 工程根目录')
    parser.add_argument('--apply', action='store_true', help='实际写入；默认只检查')
    args = parser.parse_args()
    path = args.project / HOME
    try:
        original = path.read_text(encoding='utf-8-sig')
        updated = transform(original)
        if updated == original:
            print('首页源码已包含切源补丁。')
            return
        if not args.apply:
            print('新版首页插入位置检查通过；加 --apply 才会写入。')
            return
        backup = path.with_name(path.name + '.home-source.bak')
        if backup.exists():
            raise ValueError('备份已存在，请先移开 .home-source.bak')
        backup.write_bytes(path.read_bytes())
        try:
            path.write_text(updated, encoding='utf-8')
        except OSError:
            path.write_bytes(backup.read_bytes())
            raise
        print('已修改 HomeFragment.java 并保存备份。')
    except (OSError, ValueError) as e:
        parser.exit(1, '未完成：' + str(e) + '\n')


if __name__ == '__main__':
    main()
