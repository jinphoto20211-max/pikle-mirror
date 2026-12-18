// v0.3.0-poc: Shizuku UserService (shell UID 2000) AIDL
// 가상화면(VirtualDisplay) 생성/해제 · Surface 직결 · displayId 앱 실행 · displayId 터치/키 주입 · 스크린샷
package com.naeun.picklemirror.shizuku;

import android.view.Surface;

interface IUserService {
    /** shell 프로세스 정보 JSON: {"ok":true,"uid":2000,"sdk":34,...} */
    String getInfo();

    /** VirtualDisplay 생성. surface 는 null 허용(나중에 resizeVirtualDisplay 로 붙임). 결과 JSON */
    String createVirtualDisplay(String name, int width, int height, int dpi, in Surface surface);

    /** 기존 가상화면 크기 조정 + 인코더 Surface 연결. 결과 JSON */
    String resizeVirtualDisplay(int displayId, int width, int height, int dpi, in Surface surface);

    /** Surface 분리(가상화면은 유지). 결과 JSON */
    String detachSurface(int displayId);

    /** 가상화면 해제. 결과 JSON */
    String releaseVirtualDisplay(int displayId);

    /** displayId 위에 앱 실행 (ActivityOptions.setLaunchDisplayId → am start --display 폴백) */
    String launchApp(int displayId, String packageName);

    /** displayId 로 픽셀 좌표 탭 주입 (InputManager.injectInputEvent + setDisplayId → input -d 폴백) */
    String injectTap(int displayId, float x, float y);

    /** displayId 로 픽셀 좌표 스와이프 주입 */
    String injectSwipe(int displayId, float x1, float y1, float x2, float y2, int durationMs);

    /** displayId 로 키 주입 (back / home / recents / notifications) */
    String injectKey(int displayId, String keyName);

    /** displayId 화면 스크린샷 (screencap -d → JPEG base64 JSON) */
    String screenshot(int displayId, int maxWidth, int quality);
}
