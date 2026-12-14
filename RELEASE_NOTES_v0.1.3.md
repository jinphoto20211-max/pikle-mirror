# 피클 미러 v0.1.3

**미니창 투명도 조절** + **공기계 HTTP `GET /wake` (외부에서 원격 깨우기)** 를 담은 버전입니다.

**바로 받기:** `https://github.com/jinphoto20211-max/pikle-mirror/raw/main/apk/pikle-mirror-v0.1.3.apk`

- 패키지 `com.naeun.picklemirror`, `versionCode 4`, `versionName 0.1.3`, minSdk 26 / targetSdk 34
- 이전 버전과 **같은 debug 서명 키**로 빌드 → 지우지 않고 그대로 덮어 설치됩니다.

---

## 1) 미니창 투명도 조절 (요청: "투명도 조절되면 좋을 듯")

### 설정 화면 (메인폰 · 보기 탭)
- **미니창 투명도 슬라이더(30% ~ 100%)** + 현재 값 표시(`투명도: 100%`)를 추가했습니다.
- 슬라이더를 움직이면 **이미 떠 있는 미니창에 즉시 반영**됩니다(창을 닫았다 다시 열 필요 없음).
- 값은 `SharedPreferences`(`overlay_alpha`, 기본 100)에 저장돼 **앱을 껐다 켜도 유지**됩니다.
- 뷰어 상태 줄에도 `· 투명도 75%` 처럼 함께 표시됩니다.

### 미니창 자체에서 바로 조절
- 하단 바에 **`◐` 버튼**을 추가했습니다. 누를 때마다 **100% → 75% → 50% → 35% → 100%** 순환합니다.
- 창을 닫지 않고, 타이틀 바 드래그 영역도 건드리지 않습니다(하단 바에만 추가).
- 바꾼 값은 화면 아래에 `투명도 75%` 로 1.3초간 표시되고, 설정에도 바로 저장돼 **설정 화면 슬라이더와 항상 동기화**됩니다.
- 작은 창(150dp)에서도 7개 버튼이 균등 배치되어 조작에 무리가 없습니다.

### 적용 방식
- `WindowManager.LayoutParams.alpha`(`0.30f ~ 1.0f`) + `updateViewLayout()` 으로 **오버레이 창 한 장을 통째로** 반투명 처리합니다.
- 루트 뷰 alpha 와 달리 반투명 겹침·잔상이 생기지 않고, 그림자·모서리까지 한 번에 정리되며 터치 영역도 그대로입니다.

## 2) 공기계 HTTP `GET /wake` (외부 에이전트용)

공기계가 **송신 중**일 때, WebSocket 연결 없이 단발 HTTP 호출만으로 화면을 깨울 수 있습니다.

```bash
curl http://192.168.55.84:8765/wake
# HTTP/1.1 200 OK
# {"ok":true,"msg":"woken"}
```

- `GET /wake`(쿼리 허용, `/wake?from=hamamuse` 등) → 화면 점등 + 잠금 해제 시도 → 위 JSON 응답 후 소켓 종료.
- WebSocket 클라이언트가 없는 단발 호출이라 **15초짜리 화면 유지 펄스**를 주고 저절로 풀립니다(직후 바로 잠기는 문제 방지). 스와이프 잠금 해제는 0.9초·1.5초 두 번 시도합니다.
- 상태 확인용: `GET /health` → `{"ok":true,"listening":true,"clients":0}`, `GET /` → `{"ok":true,"service":"pickle-mirror"}`
- `POST` 등 다른 메서드는 `405`, 없는 경로는 `404` 로 JSON 응답합니다.
- 같은 포트(8765)에서 **WebSocket 미러링과 HTTP 호출이 동시에** 동작합니다(업그레이드 헤더 유무로 구분).

## 3) 그대로 유지되는 것

- 접근성 기반 캡처·터치(Android 11+ 팝업 없음), 카드형 오버레이, 탭/스와이프 정규화 좌표
- 🏠 집 / 🌍 외부 주소 2개 + 원터치 전환 + 🔄 자동(2.5초 폴백)
- 공기계 자동 깨우기·잠금 해제, 연결 중 화면 유지, 마지막 연결이 끊기면 해제
- 모드 B HTTP MCP 폴링, MediaProjection 예비 캡처

## 4) 검증

- 로컬 툴체인(JDK 17 / Android SDK 34 / Gradle 8.7)에서 `assembleDebug` + `assembleRelease` **BUILD SUCCESSFUL**.
- APK 검증: `aapt2` 로 `versionCode 4` / `versionName 0.1.3` / FGS 타입 확인, `apksigner` 서명 통과(기존 APK와 **동일 인증서 SHA-256 `91abdd63…`**).
- dex 에 `overlay_alpha`, `UPDATE_OVERLAY_ALPHA`, `alpha_percent`, `alphaHint`, `btnAlpha`, `woken`, `/health`, `PickleMirror:HttpWake` 포함 확인.
- WebSocket 서버 코드를 **JVM 으로 실제 컴파일해 실제 소켓 클라이언트로 테스트**:
  - HTTP: `GET /wake` → `200` + `{"ok":true,"msg":"woken"}`, `GET /health`, `GET /`, `GET /nope` → `404`, `POST /wake` → `405`, `HEAD /wake` → 헤더만.
  - WS: 핸드셰이크 accept 키 일치, JPEG 프레임 2장 수신, tap/key JSON 수신, ping→pong.
  - 동시: WebSocket 연결 유지 중 `/wake` 호출 → `200`, `/health` 가 `"clients":1` 보고, 프레임 계속 수신.

## 5) 알아두실 점

- 투명도는 **미니창 전체**(카드·그림자·버튼 포함)에 적용됩니다. 35%에서는 배경이 많이 비칩니다.
- `GET /wake` 는 평문 HTTP 이므로 같은 사설망(Wi-Fi/Tailscale)에서만 사용하세요. 인증은 없습니다.
- PIN·패턴·생체인식 잠금은 앱이 풀 수 없습니다(공기계 잠금은 '없음' 또는 '스와이프' 권장).
