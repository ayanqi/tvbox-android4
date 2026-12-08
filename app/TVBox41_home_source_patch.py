#!/usr/bin/env python3
# 为 TVBox4.1+ 首页加入切换视频源（遥控器左右键 + 触屏点击）；只修改 HomeFragment.java。
import argparse
from pathlib import Path

HOME = 'app/src/main/java/com/tvbox/android44/feature/home/HomeFragment.java'
MARK = '// HOME_SOURCE_SWITCH'

METHODS = r'''
    // HOME_SOURCE_SWITCH: 首页来源栏同时支持遥控器和触屏切源。
    // 遥控器：选中来源栏后按左右键预览，停 0.8 秒或按确定键切换。
    // 触屏：点左边 1/3 上一个源，点右边 1/3 下一个源，点中间弹出源列表。
    private static final long SOURCE_SWITCH_DELAY_MS = 800;
    private int previewSourceIndex = -1;
    private final Runnable commitSourceSwitch = this::commitPreviewSource;

    private void setupHomeSourceSwitcher() {
        if (sourceStats == null) return;
        // 原来窄屏会隐藏来源栏，这里强制显示，并加大点击区域方便手指点。
        sourceStats.setVisibility(View.VISIBLE);
        int pad = (int) (getResources().getDisplayMetrics().density * 10);
        sourceStats.setPadding(pad, pad / 2, pad, pad / 2);
        sourceStats.setFocusable(true);
        sourceStats.setFocusableInTouchMode(false); // 触屏点一下就生效，不用先点一下获取焦点
        sourceStats.setClickable(true);
        sourceStats.setOnFocusChangeListener((v, hasFocus) -> {
            // 遥控器选中时加半透明底色。
            v.setBackgroundColor(hasFocus ? 0x4DFFFFFF : 0x00000000);
            if (!hasFocus && previewSourceIndex >= 0) {
                v.removeCallbacks(commitSourceSwitch);
                commitPreviewSource();
            }
        });
        // 遥控器左右键。
        sourceStats.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                stepSource(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            }
            return true;
        });
        // 触屏：按点击位置判断左 / 中 / 右。
        sourceStats.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) return true;
            if (action != android.view.MotionEvent.ACTION_UP) return action == android.view.MotionEvent.ACTION_MOVE;
            float x = event.getX();
            int w = Math.max(1, v.getWidth());
            if (x < w / 3f) stepSource(-1);
            else if (x > w * 2f / 3f) stepSource(1);
            else v.performClick();
            return true;
        });
        // 确定键或点中间：有预览就立即切换，没有就弹出源列表。
        sourceStats.setOnClickListener(v -> {
            if (previewSourceIndex >= 0) {
                v.removeCallbacks(commitSourceSwitch);
                commitPreviewSource();
            } else {
                showHomeSourcePicker();
            }
        });
    }

    private int currentSourceIndex(List<ApiLine> all) {
        for (int i = 0; i < all.size(); i++) {
            if (activeApi != null && all.get(i).id.equals(activeApi.id)) return i;
        }
        return 0;
    }

    private void stepSource(int step) {
        if (!sourceReady || activeApi == null || sourceStats == null) return;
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
                + "  " + (index + 1) + "/" + all.size() + " ▶");
        // 连按 / 连点时只在最后一次操作后切换，避免每次都刷新首页。
        sourceStats.removeCallbacks(commitSourceSwitch);
        sourceStats.postDelayed(commitSourceSwitch, SOURCE_SWITCH_DELAY_MS);
    }

    // 弹出全部源列表，触屏和遥控器都能直接选。
    private void showHomeSourcePicker() {
        if (!sourceReady || activeApi == null || getActivity() == null) return;
        final List<ApiLine> all = TvBoxApp.get().settings().allApis();
        List<String> names = new ArrayList<String>();
        for (ApiLine a : all) names.add(a.name + (a.builtIn ? "" : "（自定义）"));
        com.tvbox.android44.common.TvDialogs.singleChoice(getActivity(), "选择视频源", names,
                currentSourceIndex(all), new com.tvbox.android44.common.TvDialogs.ChoiceListener() {
                    @Override public void onChoice(int index) {
                        previewSourceIndex = index;
                        commitPreviewSource();
                    }
                });
    }

    private void commitPreviewSource() {
        int index = previewSourceIndex;
        previewSourceIndex = -1;
        if (index < 0 || !isAdded() || getView() == null) return;
        List<ApiLine> all = TvBoxApp.get().settings().allApis();
        if (index >= all.size()) { renderStatus(); return; }
        ApiLine picked = all.get(index);
        if (picked.id.equals(activeApi.id) && picked.id.equals(preferredApi.id)) {
            renderStatus();
            return;
        }
        // 与设置页「选择视频源」相同：保存当前源、清缓存，再走首页原有的换源刷新流程。
        TvBoxApp.get().settings().setCurrentApi(picked.id);
        TvBoxApp.get().movies().invalidateAll();
        onPreferredSourceSelected();
    }

    // 来源栏始终带 ◀ ▶，提示可以点击或左右切换。
    private void decorateSourceSwitcher() {
        if (sourceStats == null || previewSourceIndex >= 0) return;
        sourceStats.setText("◀ " + sourceStats.getText() + " ▶");
    }

'''


def replace_one(text, before, after):
    if text.count(before) != 1:
        raise ValueError('源码与基线不符，找不到唯一位置：' + before.strip())
    return text.replace(before, after, 1)


def transform(home):
    if MARK in home:
        return home
    home = replace_one(home, 'sectionTitle = root.findViewById(R.id.home_section_title);',
                       'sectionTitle = root.findViewById(R.id.home_section_title);\n        setupHomeSourceSwitcher();')
    home = replace_one(home, 'setStatusText(text);', 'setStatusText(text);\n        decorateSourceSwitcher();')
    home = replace_one(home, 'sourceReady = false;',
                       'sourceReady = false;\n        if (sourceStats != null) sourceStats.removeCallbacks(commitSourceSwitch);')
    home = replace_one(home, '// ===== 交互 =====', METHODS.strip('\n') + '\n\n    // ===== 交互 =====')
    return home


def main():
    parser = argparse.ArgumentParser(description='给 TVBox4.1+ 首页加左右键切换视频源。')
    parser.add_argument('project', type=Path, help='Android 工程根目录（包含 app 目录）')
    parser.add_argument('--apply', action='store_true', help='写入改动；默认只检查')
    args = parser.parse_args()
    path = args.project / HOME
    try:
        original = path.read_text(encoding='utf-8-sig')
        updated = transform(original)
        if updated == original:
            print('首页源码已包含切源补丁。')
            return
        if not args.apply:
            print('首页插入位置检查通过；加 --apply 才会写入。')
            return
        backup = path.with_name(path.name + '.home-source.bak')
        if backup.exists():
            raise ValueError('备份已存在，请先移开 .home-source.bak')
        backup.write_bytes(path.read_bytes())
        path.write_text(updated, encoding='utf-8')
        print('已修改 HomeFragment.java 并保存备份。')
    except (OSError, ValueError) as e:
        parser.exit(1, '未完成：' + str(e) + '\n')


if __name__ == '__main__':
    main()
