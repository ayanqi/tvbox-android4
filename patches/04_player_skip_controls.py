#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""TVBox4.1+ 播放栏一键记录片头/片尾时间；传入 Android 工程根目录。"""
from pathlib import Path
import os, sys
MARK='PLAYER_SKIP_QUICK_V1'
BASE='app/src/main/'
def root():
    starts=([sys.argv[1]] if len(sys.argv)>1 else [])+[os.getcwd(),os.environ.get('GITHUB_WORKSPACE',''),str(Path(__file__).resolve().parent.parent)]
    for x in starts:
        if x and (Path(x)/BASE/'java/com/tvbox/android44/feature/player/PlayerActivity.java').is_file():return Path(x).resolve()
    raise SystemExit('找不到 TVBox4.1+ 工程根目录')
def change(path, pairs):
    raw=path.read_bytes();bom=raw.startswith(b'\xef\xbb\xbf');text=raw.decode('utf-8-sig');crlf='\r\n' in text;text=text.replace('\r\n','\n')
    if MARK in text:
        if all(new in text for _,new in pairs):print('跳过已打补丁:',path);return
        raise SystemExit('补丁不完整: '+str(path))
    for old,new in pairs:
        if text.count(old)!=1:raise SystemExit('定位失败或不唯一: '+str(path)+' '+old[:70])
        text=text.replace(old,new,1)
    data=text.replace('\n','\r\n' if crlf else '\n').encode('utf-8')
    path.write_bytes((b'\xef\xbb\xbf' if bom else b'')+data)
    print('已修改:',path)
def main():
    base=root(); java=base/BASE/'java/com/tvbox/android44/feature/player';xml=base/BASE/'res/layout/activity_player.xml'
    change(xml,[( '<TextView android:id="@+id/player_speed"', '''<!-- PLAYER_SKIP_QUICK_V1：在控制栏增加一键记录片头、片尾的遥控器按钮。 -->
                      <TextView android:id="@+id/player_skip_intro" android:layout_width="wrap_content" android:layout_height="wrap_content" style="@style/Widget.Tv.Pill"
                          android:layout_marginRight="10dp" android:text="片头 关闭"/>
                      <TextView android:id="@+id/player_skip_outro" android:layout_width="wrap_content" android:layout_height="wrap_content" style="@style/Widget.Tv.Pill"
                          android:layout_marginRight="10dp" android:text="片尾 关闭"/>
                      <TextView android:id="@+id/player_speed"''')])
    change(java/'PlayerControllerView.java',[
      ('void onOpenSettings();','void onOpenSettings();\n          // PLAYER_SKIP_QUICK_V1：确认键立即保存当前播放点。\n          void onSaveIntroAtCurrentPosition();\n          void onSaveOutroAtCurrentPosition();'),
      ('private final TextView speed;', 'private final TextView speed;\n      private final TextView skipIntro;\n      private final TextView skipOutro;'),
      ('speed = rootView.findViewById(R.id.player_speed);','speed = rootView.findViewById(R.id.player_speed);\n          skipIntro = rootView.findViewById(R.id.player_skip_intro);\n          skipOutro = rootView.findViewById(R.id.player_skip_outro);'),
      ('actions = new View[]{prev, toggle, next, speed, settings};','actions = new View[]{prev, toggle, next, skipIntro, skipOutro, speed, settings};'),
      ('speed.setOnClickListener(v -> listener.onCycleSpeed());','skipIntro.setOnClickListener(v -> listener.onSaveIntroAtCurrentPosition());\n          skipOutro.setOnClickListener(v -> listener.onSaveOutroAtCurrentPosition());\n          speed.setOnClickListener(v -> listener.onCycleSpeed());'),
      ('public void setIntroLabel(CharSequence value) {','''// PLAYER_SKIP_QUICK_V1：更新控制栏显示的已保存秒数。
      public void setSkipLabels(int introSeconds, int outroSeconds) {
          skipIntro.setText("片头 " + (introSeconds <= 0 ? "关闭" : formatTime(introSeconds * 1000L)));
          skipOutro.setText("片尾 " + (outroSeconds <= 0 ? "关闭" : formatTime(outroSeconds * 1000L)));
      }
      public void setIntroLabel(CharSequence value) {''')])
    change(java/'PlayerActivity.java',[
      ('public void onOpenSettings() {\n                openPlaybackOptions();\n            }','''public void onOpenSettings() {
                openPlaybackOptions();
            }
            // PLAYER_SKIP_QUICK_V1：遥控器确认即记录当前播放点，不弹出调整面板。
            @Override public void onSaveIntroAtCurrentPosition() { saveSkipAtCurrentPosition(false); }
            @Override public void onSaveOutroAtCurrentPosition() { saveSkipAtCurrentPosition(true); }'''),
      ('private void updateIntroLabel() {','''// PLAYER_SKIP_QUICK_V1：片头取当前位置；片尾取总时长与当前位置的差。
    private void saveSkipAtCurrentPosition(boolean outro) {
        if (player == null || movie == null || currentEpisode == null
                || !player.isCurrentMediaItemSeekable() || player.isCurrentMediaItemLive()
                || player.isCurrentMediaItemDynamic() || controller.isScrubbing()) {
            showHint("当前视频无法设置跳过时间");
            return;
        }
        long duration = player.getDuration(), position = player.getCurrentPosition();
        if (duration <= 0 || position < 0 || position > duration) {
            showHint("无法取得有效播放时间");
            return;
        }
        long value = outro ? duration - position : position;
        long seconds = (value + 500L) / 1000L;
        if (seconds > SettingsRepository.MAX_INTRO_SKIP_SECONDS) {
            showHint("跳过时间不能超过600秒，请先移动到目标位置");
            return;
        }
        int saved = (int) seconds;
        TvBoxApp.get().settings().setPlaybackSkipSeconds(outro, apiId, movieId,
                movie.name, skipYear(), saved);
        if (outro) {
            outroSeconds = saved;
            outroSkipIssued = true; // 本次播放不立即跳下一集，下次播放恢复自动跳片尾。
        } else {
            introSeconds = saved;
            introPending = false; // 本次设置后不再跳转当前播放点。
        }
        updateIntroLabel();
        showHint((outro ? "片尾已设置：" : "片头已设置：")
                + PlayerControllerView.formatTime(saved * 1000L));
    }

    private void updateIntroLabel() {'''),
      ('controller.setIntroLabel(getString(R.string.tv_player_intro, PlayerOptionsDialog.introLabel(this, seconds)));','controller.setIntroLabel(getString(R.string.tv_player_intro, PlayerOptionsDialog.introLabel(this, seconds)));\n        controller.setSkipLabels(seconds, skipSeconds(true));')])
if __name__=='__main__':main()
