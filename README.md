# 피클 미러 (Pickle Mirror)

메인폰 화면 위에 **둥근 카드형 미니창(플로팅 오버레이)** 을 띄워 **공기계 화면을 실시간으로 보고,
미니창을 직접 탭·드래그해서 공기계를 조작**하는 안드로이드 앱입니다. (v0.3.0-poc · Shizuku 가상화면 PoC · H.264 60fps)

- APK 1개로 **메인폰(뷰어)** 과 **공기계(송신기)** 를 모두 지원합니다.
- 공기계는 **접근성 서비스 1회 허용**만으로 루트·PC·Shizuku 없이 캡처와 터치가 됩니다.
  (Android 11+ `AccessibilityService.takeScreenshot()` → MediaProjection 승인 팝업 없이 연속 캡처)

## 기능

| 구분 | 내용 |
|---|---|
| 미니창 | 둥근 모서리 + 그림자 카드, 어두운 타이틀 바(기기 이름 · 크기 전환 ⤢ · 앱 설정 ⋯ · 최소화 − · 닫기 ✕), 타이틀 바 드래그로 이동. `−` 를 누르면 작은 알약(▢ 이름)만 남고 알약을 끌거나 탭해 복원 |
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
| 권한 체크리스트 (0.2.2) | 메인 화면 맨 위 카드에 **접근성 서비스 · 다른 앱 위에 표시 · 배터리 최적화 제외 · 화면 캡처 동의** 4개를 한눈에 표시(`3/4 허용`). 꺼진 항목은 옆 버튼(`켜기/허용/제외/동의`) 한 번으로 해당 설정 화면 이동·시스템 승인 재요청. 화면 캡처 동의는 앱 재시작 시 시스템 팝업으로 재승인 필요 |
| 최소화 알약 (0.2.2) | 미니창 타이틀 바에 `−` 버튼. 누르면 창이 작은 알약(`▢ 기기 이름`)만 남고, 알약을 **끌어 이동**하거나 **탭하면 창 복원**. 최소화 중에도 스트리밍 연결 유지(H.264 복원 시 IDR 즉시 요청) |
| 다중 공기계 (0.2.2) | `Prefs` 에 여러 공기계 프로필(이름·🏠 집 주소·🌍 외부 주소·MCP 주소)을 저장. 뷰어 탭의 칩을 탭하면 그 기기로 바로 전환(떠 있는 미니창도 재연결), `＋ 이 기기 추가` / `현재 기기 삭제` |
| 상태 API (0.2.2) | 공기계 `GET /status` — 권한 4종·연결 수·스트리밍(H.264/JPEG·해상도·fps·비트레이트)·캡처 방식·뷰어 이름을 경량 JSON 으로 반환 |
| 자동 재연결 (0.2.2) | 뷰어 WebSocket 이 끊기면 0.8초 → 1.6 → 3.2 … 최대 15초 **지수 백오프(20% 지터)** 로 자동 재연결. 3초 이상 안정적으로 붙어 있다가 끊어진 경우는 백오프 초기화 |
| 종료 버튼 (0.2.3) | 미니창 타이틀 바의 **빨간 ✕(32×30dp)** · 최소화 알약의 **✕** · 메인 화면 첫 줄의 **빨간 [■ 미니창 끄기] / [■ 송신 중지]** · 알림창의 **[미니창 끄기] / [송신 중지]** 액션으로 어디서든 원터치 종료 |
| 스크롤 최소화 (0.2.3) | 권한 체크리스트는 4/4 허용 시 `✓ 권한 4/4 준비 완료 · 펼치기` **한 줄로 자동 접힘**(헤더 탭으로 펼침/접기, 미허용 항목이 있으면 항상 펼침). 첫 화면에 빠른 상태 · 켜기/끄기 · 기기 프로필 · 집↔외부 전환을 모으고 주소 입력·연결 방식·투명도·스트리밍 설정·사용법은 접이식 고급 설정으로 숨김 |
| 가로·세로 전환 (0.2.3) | 미니창 하단 바 `⟳` 버튼으로 창 방향을 **자동 → 가로 → 세로** 순으로 전환(영상과 창 방향이 다르면 영상을 90° 회전해 맞춤, 터치 좌표도 유지). 공기계 탭의 **📱 공기계 화면 회전** 버튼으로 공기계 시스템 회전을 자동 회전/가로 고정/세로 고정으로 토글(처음 한 번 '시스템 설정 변경 허용' 필요) |
| 주소 2개 | 🏠 집(WiFi) / 🌍 외부(Tailscale) 주소를 따로 저장하고 **[🏠 집]·[🌍 외부]·[🔄 자동]** 스위치로 즉시 전환·재연결. 자동은 2.5초 안에 집 연결이 안 되면 외부로 넘어감. 타이틀 바 배지 탭으로도 전환 |
| 모드 B | **HTTP MCP 폴링** — `android-remote-control-mcp`(ARC MCP) 같은 Streamable HTTP MCP 서버 `<url>/mcp` 에 JSON-RPC 로 스크린샷/터치 요청 (Bearer 토큰 지원) |
| HTTP 깨우기 | 공기계 포트에 `GET /wake` 한 번으로 화면 점등·잠금 해제(외부 에이전트·curl 용). `GET /health` 로 상태 확인 |
| 예비 캡처 | **캡처 1순위는 MediaProjection**(화면 보기), 접근성은 폴백. 터치·키 제어는 접근성 서비스가 담당 |
| 속도 (0.1.4) | 캡처(생산자)/인코딩·전송(소비자) 파이프라인 분리 + 최신 프레임 1장만 유지(밀리면 버림) · 터치 직후 50ms 에 다음 프레임 즉시 캡처 · 기본 `480px / 화질 50 / 12fps` |
| 좌표 (0.1.5) | 캡처·터치 모두 **상태바·내비바 포함 전체 물리 화면** 기준 — `dispatchGesture` 와 1:1 로 맞춰 탭이 위로 밀리지 않음 · 화면 회전 시 캡처 크기 자동 재조정 · 미니창 `fitCenter` 여백 제외하고 좌표 매핑 |

| 🧪 가상화면 PoC (0.3.0) | **Shizuku(shell UID 2000) 단독형 가상화면** — `dev.rikka.shizuku:api/provider 13.1.5` + AIDL `IUserService` + `UserService`. 물리 화면을 켜지 않아도 `DisplayManager.createVirtualDisplay`(4단계 플래그 후보·shell 컨텍스트 패키지 이름 우회·상세 오류 반환)로 **독립 가상화면(displayId 2, 3…)** 생성. `MediaCodec.createInputSurface()` 를 `VirtualDisplay.setSurface()` 에 **직접 연결(zero-copy)** 해 기존 `H264Streamer`/`MirrorWsServer` 로 60fps 스트리밍 |
| 가상화면 다중 제어 (0.3.0) | 최대 **2개 가상화면**(슬롯 1→포트 8766, 슬롯 2→8767 · 공기계 RAM 고려). `ActivityOptions.setLaunchDisplayId`(→ `am start --display`)로 앱 독립 실행, `MotionEvent.setDisplayId` + `InputManager.injectInputEvent`(→ `input -d <id>`)로 displayId 별 터치/키 주입, `screencap -d` 스크린샷. 공기계 탭 접이식 **`🧪 가상화면 PoC (Shizuku)` 카드**에서 상태/권한·생성·스트림·앱 실행·해제 조작 |
| 외부 에이전트 API (0.3.0) | 포트 8766(제어 겸용)·8767 에서 **HTTP API + WebSocket H.264 스트림** 동시 제공: `GET /status`(shizukuReady·virtualDisplays 포함), `GET /displays`, `POST /displays/create·destroy·launch·input·stream`, `GET /displays/screenshot?displayId=2`(raw JPEG 가능). WebSocket 제어 메시지에 **`displayId` 필드** 지원(다른 슬롯 가상화면으로 라우팅). 미니PC(u2/ADB)·하마뮤즈가 `adb forward`·Tailscale 로 각 displayId 에 동시에 붙어 작업 가능 |

## 설치

**바로 다운로드:** [pikle-mirror-v0.3.0-poc.apk](https://github.com/jinphoto20211-max/pikle-mirror/raw/main/apk/pikle-mirror-v0.3.0-poc.apk) (폰에서 열어 설치)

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
2. 맨 위 **권한 체크리스트** 카드에서 네 항목(접근성 · 오버레이 · 배터리 최적화 제외 · 화면 캡처 동의) 상태를 확인하고 꺼진 항목은 옆 버튼으로 바로 복구
3. **[표시 권한]** → '다른 앱 위에 표시' 허용
4. **공기계 기기 프로필** 칩으로 기기를 전환하거나 `＋ 이 기기 추가` — 기기마다 이름·주소를 따로 저장
5. 🏠 집(WiFi) 주소(예: `192.168.55.84:8765`)와 🌍 외부(Tailscale) 주소(예: `100.x.x.x:8765`)를 각각 입력
6. **[🏠 집] / [🌍 외부] / [🔄 자동]** 중 하나 선택 (앱을 꺼도 유지, 누르면 열린 미니창이 바로 재연결)
7. **[미니창 띄우기]** → 화면 위에 미니창이 뜹니다

## 3) 자동 깨우기

- 메인폰이 연결되면 공기계가 **자동으로 화면을 켜고 잠금 해제를 시도**합니다.
- 공기계 **화면 잠금은 '없음' 또는 '스와이프(드래그)'를 권장**합니다. PIN·패턴·생체인식은 보안상 앱이 풀 수 없습니다.
- 메인폰 하단 `☀` 버튼 또는 `{"type":"wake"}` 로도 깨울 수 있고, `{"type":"sleep"}` 으로 화면 유지 락을 풀 수 있습니다.

### 외부에서 HTTP 로 깨우기 (WebSocket 없이)

공기계가 송신 중일 때 같은 주소로 단발 HTTP 호출만 하면 됩니다.

```bash
curl http://192.168.55.84:8765/wake     # → {"ok":true,"msg":"woken"}
curl http://192.168.55.84:8765/health   # → {"ok":true,"listening":true,"clients":0}
curl http://192.168.55.84:8765/status   # → 권한·연결·스트리밍 상태 JSON (0.2.2)
```

`/status` 응답 예:

```json
{"ok":true,"service":"pickle-mirror","version":"0.3.0-poc","listening":true,"port":8765,"clients":1,
 "stream":{"mode":"h264","width":720,"height":1560,"fps":60,"bitrateKbps":6000,"info":"H.264 720x1560 · 60fps"},
 "capture":"MediaProjection(H.264)",
 "permissions":{"accessibility":true,"overlay":true,"batteryOptimizationIgnored":true,"projectionConsent":true},
 "viewerName":"서브폰",
 "shizukuInstalled":true,"shizukuPermission":true,"shizukuReady":true,"shizukuUid":2000,
 "virtualDisplays":[{"displayId":2,"slot":1,"channel":"vd1","name":"pickle-vd-1","width":720,"height":1280,"dpi":320,"orientation":"portrait","streaming":true,"port":8766,"clients":0,"streamInfo":"H.264 720x1280 · 60fps"}],
 "virtualStreaming":true,"virtualPort":8766}
```

- 화면을 켜고 잠금 해제를 시도한 뒤 약 **15초 유지**하고 자동으로 풀립니다(연결 없는 단발 호출 대응).
- WebSocket 미러링과 같은 포트에서 동시에 동작합니다.


## 4) 🧪 가상화면 PoC (Shizuku · v0.3.0-poc)

물리 화면과 독립된 **가상화면(displayId 2, 3 …)** 을 Shizuku(shell UID 2000)로 만들어 H.264 로 보내고
`displayId` 별로 앱 실행·터치·키·스크린샷을 할 수 있습니다. 자세한 설명과 예시는
[RELEASE_NOTES_v0.3.0-poc.md](RELEASE_NOTES_v0.3.0-poc.md) 를 참고하세요.

### 공기계 사전 세팅 (한 번)
1. **Shizuku 앱 설치** (`moe.shizuku.manager`, Play 스토어 또는 공식 Release APK).
2. **개발자 옵션** → `무선 디버깅` 켜기 → `무선 디버깅으로 페어링`(6자리 코드·IP:포트) → Shizuku 앱에서 페어링 후 `시작`.
   (USB 케이블이 있으면 PC `adb` 연결 후 Shizuku 에서 `시작` 해도 됩니다.)
3. pikle-mirror → `공기계 (송신)` 탭 → **`🧪 가상화면 PoC (Shizuku)`** 펼치기 → **[Shizuku 권한 허용]** → 허용.
   상태가 `✓ Shizuku 준비됨 · shell UID 2000` 이면 준비 완료.
4. **[＋ 가상화면 생성]** → 행의 **[▶ 앱 실행]**(기본 `com.android.settings`) → **[▶ 스트림 시작]**.
5. **재부팅 후**: Shizuku 서비스가 꺼지므로 Shizuku 앱에서 다시 `시작` → 상태 `✓` 확인.
   Wi-Fi 가 바뀌어도 무선 디버깅을 다시 켜야 할 수 있습니다.
6. 가상화면은 **최대 2개** 권장(공기계 RAM 고려). 안 쓸 때는 **[■ 해제]** 또는 **[■ 가상화면 전체 끄기]**.

### 메인폰 뷰어로 보기
`메인폰 (보기)` 탭 → **[고급 설정] → 화면 채널** 에서 `공기계 화면 / 🧪 가상화면 1 / 🧪 가상화면 2` 선택.
같은 공기계 주소의 8765(공기계 화면) / 8766(가상화면 1) / 8767(가상화면 2) 포트로 자동 연결됩니다.

### 외부 에이전트 · 미니PC(u2/ADB) HTTP/WebSocket API
가상화면 서비스가 켜져 있으면 **8766**(제어·API · 슬롯1 스트림)과 **8767**(슬롯2 스트림)에서
HTTP API 와 WebSocket H.264 스트림을 함께 제공합니다. 메인 포트 8765 의 `GET /status` 에도 PoC 상태가 들어가고,
8765 의 `GET /displays` 는 가상화면 서비스로 전달됩니다.

| 메서드 · 경로 | 설명 |
|---|---|
| `GET /status` | 전체 상태 + `shizukuReady` · `virtualDisplays[]` · `virtualStreaming` · `virtualPort` |
| `GET /displays` | 활성 가상화면 목록(`displayId`·`slot`·`channel`·크기/DPI/방향·`streaming`·`port`·`clients`·`wsUrls`) |
| `POST /displays/create` | `{"width":720,"height":1280,"dpi":320}` → 가상화면 생성 (최대 2개, 빈 슬롯 배정) |
| `POST /displays/destroy` | `{"displayId":2}` → 해제 |
| `POST /displays/launch` | `{"displayId":2,"packageName":"com.android.settings"}` → 해당 displayId 에 앱 실행 |
| `POST /displays/input` | `{"displayId":2,"type":"tap","x":0.5,"y":0.5}` · `swipe` · `key` (`"pixel":true` 면 px 좌표) |
| `POST /displays/stream` | `{"displayId":2,"action":"start"}` / `"stop"` → H.264 스트림 시작·중지 |
| `GET /displays/screenshot?displayId=2` | JSON(base64 JPEG) · `&raw=1` 이면 `image/jpeg` |

```bash
# 같은 Wi-Fi / Tailscale
curl http://192.168.55.84:8766/displays
curl -X POST http://192.168.55.84:8766/displays/create -d '{"width":720,"height":1280}'
curl -X POST http://192.168.55.84:8766/displays/launch -d '{"displayId":2,"packageName":"com.android.settings"}'
curl -o vd2.jpg "http://192.168.55.84:8766/displays/screenshot?displayId=2&raw=1"
curl -X POST http://192.168.55.84:8766/displays/input -d '{"displayId":2,"type":"tap","x":0.5,"y":0.5}'

# 미니PC 에서 USB ADB 로 붙을 때
adb forward tcp:8766 tcp:8766
curl http://127.0.0.1:8766/displays
adb shell screencap -d 2 -p > vd2.png                 # 대안 화면 덤프
adb shell uiautomator dump --display-id 2 /sdcard/vd2.xml

# WebSocket 제어 메시지 (ws://<IP>:8766 ← 슬롯1 H.264 스트림)
#   {"type":"tap","x":0.5,"y":0.5}                       이 슬롯의 가상화면
#   {"type":"tap","displayId":3,"x":0.5,"y":0.5}         다른 displayId 로 라우팅
#   {"type":"swipe","displayId":3,"x1":..,"y1":..,"x2":..,"y2":..,"duration":240}
#   {"type":"key","displayId":3,"key":"back"} · {"type":"keyframe"} · {"type":"ping"}
```

- 실패 응답은 `{"ok":false,"error":"..."}` + 400/404/409/503 이며, Shizuku 준비 전 요청은 503과 원인을 돌려줍니다.
- 화면 녹화 방지(`FLAG_SECURE`) 앱·일부 DRM 화면은 가상화면 캡처/스크린샷이 검게 나옵니다.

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
{"type":"keyframe"}                    // 0.2.2: 다음 프레임을 IDR 로 요청 (최소화 복원·디코더 재생성 시)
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

단위 테스트(`app/src/test`, 총 125개)는 Android 없이 도는 순수 Kotlin 검증입니다 — 바이너리 프레이밍/예전 JPEG 호환,
Annex-B SPS·PPS 분리와 SPS 해석(ffmpeg 로 만든 실제 SPS 벡터), fitCenter·레터박스 좌표 계산, 해상도 스케일 규칙,
레이아웃 XML 안전성(`LayoutXmlSafetyTest`·`V022LayoutTest`), 권한 체크리스트 판정(`PermissionStatusTest`),
기기 프로필 직렬화(`DeviceProfilesTest`), 재연결 백오프(`BackoffTest`), `GET /status` JSON(`StatusApiTest`),
실제 소켓 HTTP 응답(`MirrorWsServerHttpTest`), Shizuku 상태(`ShizukuStatusTest`), 가상화면 규칙·터치·채널(`VirtualDisplayTest`),
가상화면 HTTP API 라우터(`DisplayApiTest`), v0.3.0 레이아웃(`V030LayoutTest`).

## 알려진 제약

- **60fps 는 두 폰 모두 0.2.0 이상이고 공기계에서 화면 캡처를 허용했을 때** 나옵니다. 실제 fps 는 기기 성능·화면 변화량·네트워크(Tailscale)에 따라 달라집니다.
- H.264 를 쓰려면 공기계에서 **화면 캡처 허용(MediaProjection)** 이 필요합니다. 거부하거나 인코더가 실패하면 자동으로 JPEG 로 폴백하며, 이때 최대 24fps 입니다.
- 접근성 캡처는 시스템이 요청 간격을 제한하므로 **5~15fps** 수준입니다(기기·화면에 따라 다름). 접근성은 터치·키 제어에도 필요합니다.
- 접근성 서비스가 꺼져 있으면 화면(MediaProjection 예비 캡처)은 보이지만 **터치 제어는 되지 않습니다**. 탭·스와이프·뒤로/홈은 접근성 서비스가 필요합니다.
- 텍스트 보내기는 공기계에서 **입력창에 포커스가 있을 때** 동작합니다(포커스가 없으면 클립보드 복사).
- 암호화되지 않은 `ws://`·`http://` 통신입니다. 같은 기기/사설망(Tailscale·Wi-Fi)에서만 쓰세요.
- 화면 녹화 방지(FLAG_SECURE) 앱은 캡처가 검게 나옵니다.
- **가상화면 PoC(v0.3.0-poc)**: 공기계에 Shizuku 앱이 실행 중이어야 하며(재부팅 시 다시 시작 필요), OS·제조사에 따라 VirtualDisplay 플래그/입력 주입 폴백이 다르게 동작할 수 있습니다. 실기 검증이 필요한 1단계 PoC 입니다.
