# 피클 미러 (Pickle Mirror)

메인폰 화면 위에 **둥근 카드형 미니창(플로팅 오버레이)** 을 띄워 **공기계 화면을 실시간으로 보고,
미니창을 직접 탭·드래그해서 공기계를 조작**하는 안드로이드 앱입니다. (v0.2.1 · H.264 60fps)

- APK 1개로 **메인폰(뷰어)** 과 **공기계(송신기)** 를 모두 지원합니다.
- 공기계는 **접근성 서비스 1회 허용**만으로 루트·PC·Shizuku 없이 캡처와 터치가 됩니다.
  (Android 11+ `AccessibilityService.takeScreenshot()` → MediaProjection 승인 팝업 없이 연속 캡처)

## 기능

| 구분 | 내용 |
|---|---|
| 미니창 | 둥근 모서리 + 그림자 카드, 어두운 타이틀 바(기기 이름 · 크기 전환 ⤢ · 앱 설정 ⋯ · 닫기 ✕), 타이틀 바 드래그로 이동 |
| 크기 | 작게(150dp) / 크게(320dp) 전환, 창 비율은 공기계 화면 비율에 맞춰 자동 |
| 터치 | 창 안을 탭 → 공기계 탭, 끌기 → 스와이프 (정규화 좌표 0..1 전송) |
| 하단 바 | 뒤로 ◀ / 홈 ● / 최근앱 ■ / 텍스트 보내기 ⌨ / 공기계 깨우기 ☀ / 투명도 순환 ◐ / 접기 ▾ |
| 투명도 | 미니창 전체 투명도 **30%~100%** — 설정 슬라이더 + 미니창 `◐` 버튼(100→75→50→35% 순환). `LayoutParams.alpha` 로 적용해 잔상 없음, 값은 저장·동기화 |
| 자동 깨우기 | 연결 시 공기계 화면 점등(WakeLock 8초 펄스) → 투명 WakeActivity → 잠금이 남으면 접근성 스와이프 1회. 연결 유지 중엔 화면 켜 둠, 마지막 연결이 끊기면 즉시 해제해 다시 슬립 |
| 모드 A | **WebSocket 실시간** — 공기계(또는 미니PC 브리지)가 연 `ws://IP:8765` 에 접속해 화면 수신, JSON 명령 즉시 전송 |
| H.264 (0.2.0) | 공기계 `MediaProjection` → `MediaCodec.createInputSurface()` **zero-copy 하드웨어 인코딩**(최대 60fps) · 메인폰은 `TextureView` + 하드웨어 디코더로 렌더 · 새 뷰어 접속 시 **SPS/PPS 즉시 전송 + IDR 키프레임 요청**으로 첫 화면 지연 없음 · 회전/해상도 변경 시 인코더·디코더 자동 재초기화 |
| 스트리밍 설정 (0.2.0) | **자동(H.264 우선) / H.264 전용 / 호환 JPEG** · 목표 FPS(15~60, 기본 60) · 해상도(가로 px, 기본 720) · 비트레이트(기본 6000kbps). H.264 불가·실패 시 JPEG 로 자동 폴백 |
| 투명도·모서리 | H.264(TextureView)에서도 창 `LayoutParams.alpha` 와 둥근 모서리(`clipToOutline`)가 그대로 유지 |
| 안정성 (0.2.1) | `TextureView` 에 `android:background` 를 주면 inflate 즉시 `UnsupportedOperationException` 으로 서비스가 죽는다 → 제거하고 검은 바탕은 부모 `imageHolder` 가 담당. 레이아웃 회귀 테스트(`LayoutXmlSafetyTest`) 추가 |
| 주소 2개 | 🏠 집(WiFi) / 🌍 외부(Tailscale) 주소를 따로 저장하고 **[🏠 집]·[🌍 외부]·[🔄 자동]** 스위치로 즉시 전환·재연결. 자동은 2.5초 안에 집 연결이 안 되면 외부로 넘어감. 타이틀 바 배지 탭으로도 전환 |
| 모드 B | **HTTP MCP 폴링** — `android-remote-control-mcp`(ARC MCP) 같은 Streamable HTTP MCP 서버 `<url>/mcp` 에 JSON-RPC 로 스크린샷/터치 요청 (Bearer 토큰 지원) |
| HTTP 깨우기 | 공기계 포트에 `GET /wake` 한 번으로 화면 점등·잠금 해제(외부 에이전트·curl 용). `GET /health` 로 상태 확인 |
| 예비 캡처 | **캡처 1순위는 MediaProjection**(화면 보기), 접근성은 폴백. 터치·키 제어는 접근성 서비스가 담당 |
| 속도 (0.1.4) | 캡처(생산자)/인코딩·전송(소비자) 파이프라인 분리 + 최신 프레임 1장만 유지(밀리면 버림) · 터치 직후 50ms 에 다음 프레임 즉시 캡처 · 기본 `480px / 화질 50 / 12fps` |
| 좌표 (0.1.5) | 캡처·터치 모두 **상태바·내비바 포함 전체 물리 화면** 기준 — `dispatchGesture` 와 1:1 로 맞춰 탭이 위로 밀리지 않음 · 화면 회전 시 캡처 크기 자동 재조정 · 미니창 `fitCenter` 여백 제외하고 좌표 매핑 |

## 설치

**바로 다운로드:** [pikle-mirror-v0.2.1.apk](https://github.com/jinphoto20211-max/pikle-mirror/raw/main/apk/pikle-mirror-v0.2.1.apk) (폰에서 열어 설치)

- [Releases](https://github.com/jinphoto20211-max/pikle-mirror/releases) 페이지와 GitHub Actions 아티팩트(Actions → Build APK → Artifacts)에서도 받을 수 있습니다.
- Android 8.0(API 26) 이상. release APK 는 debug 키로 서명되어 바로 설치됩니다.

## 1) 공기계 (송신) 설정

1. APK 설치 → **공기계 (송신)** 탭
2. **[접근성 서비스 켜기 (1회)]** → 설정 → 접근성 → 설치된 앱 → **피클 미러 화면 송신** 켜기
3. **[화면 캡처 허용 (H.264 고속 스트리밍)]** → '지금 시작' (H.264 60fps 에 필요, 1회). 허용하지 않으면 JPEG(최대 24fps)로 자동 동작
4. 스트리밍 모드/목표 FPS/해상도/비트레이트를 고릅니다 (기본: 자동 · 60fps · 720px · 6000kbps)
5. **[송신 시작]** → 내장 WebSocket 서버가 열립니다(기본 포트 `8765`)
6. 화면에 표시되는 주소(예: `ws://100.64.0.5:8765`)를 메인폰에 입력
   - 두 폰이 같은 Wi-Fi면 `192.168.x.x`, Tailscale이면 `100.x.x.x`
   - 서버는 `0.0.0.0` 에 열리므로 Tailscale/Wi-Fi 어느 쪽으로도 접속됩니다

## 2) 메인폰 (뷰어) 설정

1. APK 설치 → **메인폰 (보기)** 탭
2. **[표시 권한]** → '다른 앱 위에 표시' 허용
3. 🏠 집(WiFi) 주소(예: `192.168.55.84:8765`)와 🌍 외부(Tailscale) 주소(예: `100.x.x.x:8765`)를 각각 입력
4. **[🏠 집] / [🌍 외부] / [🔄 자동]** 중 하나 선택 (앱을 꺼도 유지, 누르면 열린 미니창이 바로 재연결)
5. **[미니창 띄우기]** → 화면 위에 미니창이 뜹니다

## 3) 자동 깨우기

- 메인폰이 연결되면 공기계가 **자동으로 화면을 켜고 잠금 해제를 시도**합니다.
- 공기계 **화면 잠금은 '없음' 또는 '스와이프(드래그)'를 권장**합니다. PIN·패턴·생체인식은 보안상 앱이 풀 수 없습니다.
- 메인폰 하단 `☀` 버튼 또는 `{"type":"wake"}` 로도 깨울 수 있고, `{"type":"sleep"}` 으로 화면 유지 락을 풀 수 있습니다.

### 외부에서 HTTP 로 깨우기 (WebSocket 없이)

공기계가 송신 중일 때 같은 주소로 단발 HTTP 호출만 하면 됩니다.

```bash
curl http://192.168.55.84:8765/wake     # → {"ok":true,"msg":"woken"}
curl http://192.168.55.84:8765/health   # → {"ok":true,"listening":true,"clients":0}
```

- 화면을 켜고 잠금 해제를 시도한 뒤 약 **15초 유지**하고 자동으로 풀립니다(연결 없는 단발 호출 대응).
- WebSocket 미러링과 같은 포트에서 동시에 동작합니다.

## 프로토콜 (직접 브리지를 만들 때)

**공기계 → 메인폰 (0.2.0 바이너리 프레임)**

첫 1바이트가 타입입니다.

| 타입 | 형식 | 내용 |
|---|---|---|
| `0x01` | `01` + JPEG | 호환 JPEG 프레임 (v0.1.5 이전 송신기는 헤더 없이 raw JPEG — 새 뷰어는 `FF D8` 로 알아본다) |
| `0x02` | `02` + SPS/PPS | H.264 설정 (Annex-B, 4바이트 start code) — 새 뷰어 접속 시 즉시 전송 |
| `0x03` | `03` + flags(1) + pts(8, BE) + AU | H.264 접근 단위(IDR/P). flags bit0 = IDR |

- 텍스트: `{"type":"hello","name":"서브폰","w":1080,"h":2400,"fps":60,"source":"MediaProjection(H.264)","stream":"h264","sw":720,"sh":1560,"bitrate":6000}` — `w`/`h` 는 **상태바·내비바까지 포함한 전체 물리 화면** 크기(0.1.5), `sw`/`sh` 는 스트리밍 해상도
- 텍스트: `{"type":"status","message":"..."}`, `{"type":"pong"}`

**메인폰 → 공기계** (좌표는 모두 화면 기준 정규화 0..1)
```json
{"type":"tap","x":0.42,"y":0.77}
{"type":"swipe","x1":0.5,"y1":0.8,"x2":0.5,"y2":0.2,"duration":240}
{"type":"key","key":"back"}          // back | home | recents | notifications
{"type":"text","text":"안녕하세요"}
{"type":"wake"}                        // 공기계 화면 켜기 + 잠금 해제 시도
{"type":"sleep"}                       // 화면 유지 락 해제 (다시 슬립 가능)
{"type":"config","fps":12,"quality":70,"maxWidth":720}            // JPEG 경로
{"type":"config","streamFps":60,"streamWidth":720,"streamBitrate":6000}  // H.264 경로
```

**모드 B (MCP)** 도구 호출

| 용도 | 도구 | 인자 |
|---|---|---|
| 화면 | `android_get_screen_state` | `{"include_screenshot":true,"annotate":false}` → `image/jpeg` base64 + `screen:WxH` |
| 탭 | `android_tap` | `{"x":540,"y":1200}` (픽셀) |
| 스와이프 | `android_swipe` | `{"x1":..,"y1":..,"x2":..,"y2":..,"duration":300}` |
| 텍스트 | `android_type_append_text` | `{"text":"..."}` |
| 시스템 키 | `android_press_back` / `android_press_home` / `android_press_recents` | `{}` |

## 빌드

GitHub Actions(`.github/workflows/build-apk.yml`)가 push 시 Debug/Release APK 를 만들고 아티팩트로 올립니다.
로컬 빌드는 JDK 17 + Android SDK 34:

```bash
./gradlew testDebugUnitTest assembleDebug     # 단위 테스트 + debug APK
./gradlew assembleRelease                     # release APK (debug 키 서명)
```

단위 테스트(`app/src/test`)는 Android 없이 도는 순수 Kotlin 검증입니다 — 바이너리 프레이밍/예전 JPEG 호환,
Annex-B SPS·PPS 분리와 SPS 해석(ffmpeg 로 만든 실제 SPS 벡터), fitCenter·레터박스 좌표 계산, 해상도 스케일 규칙.

## 알려진 제약

- **60fps 는 두 폰 모두 0.2.0 이상이고 공기계에서 화면 캡처를 허용했을 때** 나옵니다. 실제 fps 는 기기 성능·화면 변화량·네트워크(Tailscale)에 따라 달라집니다.
- H.264 를 쓰려면 공기계에서 **화면 캡처 허용(MediaProjection)** 이 필요합니다. 거부하거나 인코더가 실패하면 자동으로 JPEG 로 폴백하며, 이때 최대 24fps 입니다.
- 접근성 캡처는 시스템이 요청 간격을 제한하므로 **5~15fps** 수준입니다(기기·화면에 따라 다름). 접근성은 터치·키 제어에도 필요합니다.
- 접근성 서비스가 꺼져 있으면 화면(MediaProjection 예비 캡처)은 보이지만 **터치 제어는 되지 않습니다**. 탭·스와이프·뒤로/홈은 접근성 서비스가 필요합니다.
- 텍스트 보내기는 공기계에서 **입력창에 포커스가 있을 때** 동작합니다(포커스가 없으면 클립보드 복사).
- 암호화되지 않은 `ws://`·`http://` 통신입니다. 같은 기기/사설망(Tailscale·Wi-Fi)에서만 쓰세요.
- 화면 녹화 방지(FLAG_SECURE) 앱은 캡처가 검게 나옵니다.
