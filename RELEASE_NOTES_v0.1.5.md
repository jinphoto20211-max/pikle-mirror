# 피클 미러 v0.1.5

**터치 좌표 보정** 버전입니다. 미니창을 탭하면 공기계의 **살짝 위쪽**이 눌리던 문제를 고쳤습니다.

**바로 받기:** `https://github.com/jinphoto20211-max/pikle-mirror/raw/main/apk/pikle-mirror-v0.1.5.apk`

- 패키지 `com.naeun.picklemirror`, `versionCode 6`, `versionName 0.1.5`, minSdk 26 / targetSdk 34
- 이전 버전과 **같은 debug 서명 키**로 빌드 → 지우지 않고 그대로 덮어 설치됩니다.
- 설치 후 **공기계(송신)에서 「송신 시작」을 한 번 껐다 켜면** 새 캡처 크기가 적용됩니다.

---

## 0) 원인: 왜 위쪽이 눌렸나

좌표를 계산하는 두 곳이 서로 다른 "화면 크기"를 쓰고 있었습니다.

1. **캡처(MediaProjection)** — `ProjectionCapture.kt` 가 `context.resources.displayMetrics` 의
   `widthPixels`/`heightPixels` 로 `ImageReader`·`VirtualDisplay` 를 만들었습니다.
   이 값은 **상태바와 내비게이션바를 뺀 앱 영역**이라, 프레임이 실제 화면보다 짧았습니다.
2. **터치 전송** — `SenderService.screenSize()` 가 `lastFrameWidth/Height`(위의 짧은 프레임 크기)를
   최우선으로 돌려줘 `py = ny × sh` 가 실제보다 작게 계산됐습니다. 반면
   `AccessibilityService.dispatchGesture` 는 **상태바·내비바까지 포함한 전체 물리 화면** 기준입니다.

결과적으로 화면 중앙을 눌러도 실제로는 **중앙보다 위**가 눌렸고, 아래로 갈수록 어긋남이 커졌습니다.
(예: 1080×2400 기기에서 앱 영역이 1080×2268 이면 중앙 탭이 **66px**, 하단 0.95 지점 탭이 **126px** 위로.)

## 1) 전체 물리 화면 크기 사용 (`RealScreen.kt` 신규)

- 새 파일 `sender/RealScreen.kt` 에 전체 화면 크기를 구하는 한 곳을 만들었습니다.
  - API 30(R)+: `WindowManager.maximumWindowMetrics.bounds` (서비스 컨텍스트에서도 사용 가능, 창 상태와 무관하게 디스플레이 전체), 실패 시 `currentWindowMetrics.bounds`
  - API 29 이하: `windowManager.defaultDisplay.getRealMetrics(DisplayMetrics())`
  - 둘 다 실패하면 예전처럼 `displayMetrics` 로 대체(안전망)
- `ProjectionCapture.kt` 와 `SenderService.kt` 가 **같은 값**을 쓰므로 캡처 프레임과 `dispatchGesture` 좌표가 1:1 로 맞습니다.

## 2) 캡처 크기를 전체 화면으로 (`ProjectionCapture.kt`)

- `ImageReader`·`VirtualDisplay` 를 **전체 물리 해상도**로 생성합니다. 이제 프레임에 상태바·내비바까지 들어옵니다.
- **화면 회전 대응**: `ensureSize(w, h)` 를 추가해 물리 크기가 바뀌면
  `VirtualDisplay.resize()` + 새 `ImageReader` 로 `setSurface()` 해 크기를 맞춥니다.
  (MediaProjection 토큰은 다시 쓸 수 없어서 `getMediaProjection` 재호출 대신 resize 로 처리)
- 프레임 변환은 `Image` 가 알려 주는 `image.width/height` 를 그대로 써서 회전 직후에도 안전합니다.
- 크기가 바뀌면 비율이 다른 이전 프레임은 버려 뷰어 좌표가 어긋나지 않게 했습니다.
- 변환·버퍼 반환·재활용 구조는 0.1.4 그대로입니다(최신 1장 유지, 밀리면 버림).

## 3) 터치 좌표는 프레임 크기에 의존하지 않음 (`SenderService.kt`)

- `screenSize()` 는 이제 **항상 `RealScreen` 의 전체 물리 화면 크기**를 돌려줍니다.
  (캡처 소스가 MediaProjection 이든 접근성 screenshot 이든 동일 기준)
- `lastFrameWidth/Height` 의존과 `noteFrameSize()` 를 없앴습니다.
- 캡처 루프에서는 0.5초 캐시(`screenSizeCached()`)로 크기를 다시 읽어 회전을 따라가고,
  바뀌면 `ProjectionCapture.ensureSize()` 로 캡처 크기도 같이 맞춥니다.
- `hello` 메시지의 `w`/`h` 도 전체 물리 화면 크기로 나갑니다.

## 4) 뷰어 좌표 매핑 보강 (`OverlayService.kt`)

- 미니창 `ImageView` 는 `scaleType="fitCenter"` 라 창 비율과 프레임 비율이 다르면 위아래(또는 좌우)에
  **검은 여백**이 생깁니다. 예전에는 뷰 전체 크기(여백 포함)로 나눠서 그만큼 좌표가 밀렸습니다.
- `imageDrawRect()` 를 추가해 `imageMatrix` 의 스케일·이동 값으로 **비트맵이 실제로 그려진 영역**을 구하고,
  그 영역 기준으로 `nx, ny` 를 계산합니다(탭·스와이프 시작/끝 모두).
- 프레임이 오기 전(그려진 영역 없음)에는 기존처럼 뷰 전체 기준으로 동작합니다.

## 5) 검증

- 로컬 툴체인(JDK 17 / Android SDK 34 / Gradle 8.7)에서 `assembleRelease` **BUILD SUCCESSFUL** (debug 서명 키 `/workspace/home/.android/debug.keystore`).
- APK 검증: `aapt2` 로 `versionCode 6` / `versionName 0.1.5` / minSdk 26 / targetSdk 34 확인,
  `apksigner` 서명 통과 — 인증서 SHA-256 **`91abdd63…b268a`** (v0.1.4 와 동일 → 덮어 설치 가능).
- dex 확인: `RealScreen`, `ensureSize`, `getMaximumWindowMetrics`, `getCurrentWindowMetrics`, `getRealMetrics`, `setSurface`, `imageDrawRect`/`getImageMatrix` 심볼 포함.
- 좌표 수식 검증(순수 계산): 1080×2400 기기·앱 영역 1080×2268 기준
  - `ny=0.50` → 0.1.4 는 y=1134, 0.1.5 는 **y=1200** (정확)
  - `ny=0.95` → 0.1.4 는 y=2154, 0.1.5 는 **y=2280** (정확)
  - fitCenter 여백 8.3px 케이스에서 상단 `y=20` → 0.1.4 ny=0.020(y=48) / 0.1.5 **ny=0.012(y=28.5)** 로 비트맵 모서리와 일치.

## 6) 알아두실 점

- 이제 미니창에 **상태바·내비게이션바까지** 보입니다. 좌표를 1:1 로 맞추기 위한 의도된 변화입니다.
- 앱을 재시작하면 MediaProjection 허용 팝업을 한 번 더 눌러야 합니다(예전과 동일). 허용하지 않으면 접근성 캡처로 동작하며, 그때도 좌표 기준은 전체 물리 화면으로 같습니다.
- 접근성 서비스는 계속 필요합니다(터치·키 제어 담당).
- 기기별로 상태바 높이가 달라도 이제 앱이 실제 화면 크기를 읽어 쓰므로 자동으로 맞습니다.
