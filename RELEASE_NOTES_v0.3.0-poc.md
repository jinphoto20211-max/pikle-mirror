# pikle-mirror v0.3.0-poc — Shizuku 단독형 가상화면 다중 제어 PoC (방안 A · 1단계)

**배포일** 2026-12-18 · **versionCode 11 / versionName 0.3.0-poc** · 기존 v0.2.3 기능 모두 유지

> 물리 화면을 켜지 않아도 **Shizuku(shell UID 2000)가 만든 독립 가상화면(displayId 2, 3…)** 을
> H.264 로 스트리밍하고, `displayId` 별로 앱 실행·터치·키 주입·스크린샷까지 할 수 있는 PoC 입니다.
> 메인폰 미니창 뷰어뿐 아니라 **하마뮤즈·미니PC(u2/ADB) 같은 외부 에이전트가 HTTP/WebSocket API 로
> 각 displayId 에 동시에 붙어 작업**할 수 있도록 설계했습니다.

---

## 1) 새 기능 요약

### 🧪 Shizuku 단독형 가상화면 (displayId 2, 3 …)
- **Shizuku SDK** (`dev.rikka.shizuku:api` / `provider` 13.1.5) + `ShizukuProvider` 매니페스트 등록.
- **AIDL `IUserService`** 를 구현한 `com.naeun.picklemirror.shizuku.UserService` 가 Shizuku 로
  **shell UID 2000** 프로세스에서 실행됩니다.
  - `ActivityThread.systemMain()` 시스템 컨텍스트를 **`com.android.shell` 패키지 이름 ContextWrapper + AttributionSource(uid 2000)** 로 감싸
    DisplayManager 의 `packageName must match the calling uid` 검증을 통과합니다(Android 12+/17 호환).
  - `DisplayManager(Context)` hidden 생성자는 reflection 으로 만들고, 실패하면 `getSystemService` 로 폴백합니다.
  - `createVirtualDisplay` 는 **4단계 플래그 후보**를 순서대로 시도하고 모든 예외 원문을 모아 돌려줍니다:
    1. API 33/34 최신 플래그 포함 전체(scrcpy 방식: `PUBLIC | PRESENTATION | SUPPORTS_TOUCH | ROTATES_WITH_CONTENT | OWN_CONTENT_ONLY | DESTROY_CONTENT_ON_REMOVAL` + `TRUSTED · OWN_DISPLAY_GROUP · ALWAYS_UNLOCKED · TOUCH_FEEDBACK_DISABLED` + API 34 `OWN_FOCUS · DEVICE_DISPLAY_GROUP`)
    2. `TRUSTED` 중심 최소 플래그
    3. `PUBLIC | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL`
    4. `PUBLIC | OWN_CONTENT_ONLY`
    - `AUTO_MIRROR` 는 절대 넣지 않아 **물리 화면과 독립**입니다.
  - 실패 시 `{"ok":false,"error":"...","attempts":["flags=0x…: SecurityException: …", …]}` 로 상세 원인을 반환합니다.
- **H.264 스트리밍 직결**: 앱 프로세스의 `H264Streamer` 가 `MediaCodec(video/avc).createInputSurface()` 로 만든 Surface 를
  AIDL 로 UserService 에 넘겨 `VirtualDisplay.setSurface()` 에 **zero-copy 직결**합니다.
  기존 `MirrorWsServer` · `WireProtocol` · 메인폰 `H264Decoder/TextureView` 파이프라인을 그대로 씁니다.
  물리 화면이 꺼져 있어도 인코더·VirtualDisplay 만으로 스트리밍됩니다.
- **가상화면에 앱 독립 실행**: `ActivityOptions.makeBasic().setLaunchDisplayId(displayId)` + `startActivity`
  → 실패하면 `am start --display <id> -n <component>` → `am start --display <id> -a MAIN -c LAUNCHER -p <pkg>` 순으로 폴백합니다.
- **displayId 기반 독립 터치/키**:
  `MotionEvent.obtain` → `setDisplayId(displayId)`(reflection, 실제 적용 여부 검증) → `InputManager.injectInputEvent(event, WAIT_FOR_FINISH)`
  → 실패하면 **`input -d <displayId> tap|swipe|keyevent …`** 폴백. `setDisplayId` 가 확인되지 않으면 물리 화면(display 0)을 누르지 않도록 주입하지 않고 CLI 폴백만 씁니다.
- **스크린샷**: `screencap -d <displayId> -p` → BitmapFactory 로 디코드·축소 후 JPEG(base64) 또는 원본 `image/jpeg` 로 반환.

### 🖥 다중 가상화면 (1차 상한 2개 · displayId 2, 3 …)
- **슬롯 1 / 슬롯 2** = 가상화면 스트림 + API 포트
  - 슬롯 1 → **8766** (제어/HTTP API 겸용 · 첫 번째 가상화면 스트림)
  - 슬롯 2 → **8767** (두 번째 가상화면 스트림 · 같은 HTTP API 응답)
  - 기존 물리 화면 미러링은 포트 **8765** 그대로 (v0.2.3 기능 유지)
- 공기계 RAM 을 고려해 `MAX_DISPLAYS = 2` (문서·API·UI 모두 1~2개 권장). 초과 요청은 409로 거부합니다.
- WebSocket 제어 메시지에 **`displayId` 필드**를 넣으면 어느 슬롯 서버로 보내든 그 displayId 의 가상화면으로 라우팅됩니다.
  - 예: 8766 에 접속해 `{"type":"tap","displayId":3,"x":0.5,"y":0.5}` → 두 번째 가상화면(displayId 3)을 탭.
  - 기존 물리 화면 서버(8765)로 `{"type":"tap","displayId":3,…}` 를 보내도 VirtualDisplayService 로 전달됩니다.
- **메인폰 뷰어 연동**: 메인폰 `메인폰(보기)` 탭 → **[고급 설정] → 화면 채널**에서
  `공기계 화면 / 🧪 가상화면 1 / 🧪 가상화면 2` 를 고르면 같은 공기계 호스트의 8766/8767 포트로 바로 연결됩니다.
  (기존 집/외부 주소·자동 폴백·백오프·미니창·터치·회전 기능 그대로 사용)

### 📡 외부 에이전트·미니PC(u2/ADB) 친화 HTTP/WebSocket API (제어 포트 8766)
> 같은 API 가 8767 에서도 응답합니다. 메인 포트 8765 의 `GET /status` 에도 PoC 상태가 포함되고, 8765 의 `GET /displays` 는 가상화면 서비스로 넘어갑니다.

| 메서드 · 경로 | 설명 |
|---|---|
| `GET /status` | 전체 상태 + `shizukuInstalled` · `shizukuPermission` · `shizukuReady` · `shizukuUid` · `virtualDisplays[]` · `virtualStreaming` · `virtualPort` |
| `GET /displays` | 활성 가상화면 목록: `displayId` · `slot` · `channel` · 크기/DPI/방향 · `streaming` · `port` · `clients` · `streamInfo` · `wsUrls` |
| `POST /displays/create` | `{"width":720,"height":1280,"dpi":320,"name":"pickle-vd-1"}` → 가상화면 생성(다음 빈 슬롯, 최대 2개) |
| `POST /displays/destroy` | `{"displayId":2}` → 스트림 중지 후 가상화면 해제 |
| `POST /displays/launch` | `{"displayId":2,"packageName":"com.android.settings"}` → 해당 displayId 에 앱 실행 |
| `POST /displays/input` | `{"displayId":2,"type":"tap","x":0.5,"y":0.5}` (정규화 0..1 · `"pixel":true` 면 px) · `swipe`(x1,y1,x2,y2,duration) · `key`(back/home/recents) |
| `POST /displays/stream` | `{"displayId":2,"action":"start"}` 또는 `{"displayId":2,"action":"stop"}` — H.264 스트림 시작/중지 |
| `GET /displays/screenshot?displayId=2` | 스크린샷 JSON(`mime` · `base64` JPEG, 최대 720px) · `&raw=1` 이면 `image/jpeg` 원본 바이트 |

- 모든 응답은 `Cache-Control: no-store`, CORS(`Access-Control-Allow-Origin: *`, `GET, POST, OPTIONS`), 오류 시
  `{"ok":false,"error":"..."}` + 400/404/405/409/503 등 상태 코드.
- Shizuku 가 준비되지 않으면 생성/실행/입력 요청은 `503` + 원인(`Shizuku 서비스가 준비되지 않았어요 — …`)을 돌려줍니다.

#### curl 예시 (같은 Wi-Fi / Tailscale)
```bash
# 상태 · 가상화면 목록
curl http://192.168.55.84:8766/status
curl http://192.168.55.84:8766/displays

# 가상화면 1개 만들기 (displayId 2, 슬롯 1 → 스트림 포트 8766)
curl -X POST http://192.168.55.84:8766/displays/create \
     -H 'Content-Type: application/json' \
     -d '{"width":720,"height":1280,"dpi":320}'

# 그 가상화면에 설정 앱 실행
curl -X POST http://192.168.55.84:8766/displays/launch \
     -H 'Content-Type: application/json' \
     -d '{"displayId":2,"packageName":"com.android.settings"}'

# 스크린샷(JSON base64 / raw JPEG 파일)
curl "http://192.168.55.84:8766/displays/screenshot?displayId=2"
curl -o vd2.jpg "http://192.168.55.84:8766/displays/screenshot?displayId=2&raw=1"

# 터치 · 스와이프 · 키
curl -X POST http://192.168.55.84:8766/displays/input -H 'Content-Type: application/json' \
     -d '{"displayId":2,"type":"tap","x":0.5,"y":0.5}'
curl -X POST http://192.168.55.84:8766/displays/input -H 'Content-Type: application/json' \
     -d '{"displayId":2,"type":"swipe","x1":0.5,"y1":0.8,"x2":0.5,"y2":0.2,"duration":300}'
curl -X POST http://192.168.55.84:8766/displays/input -H 'Content-Type: application/json' \
     -d '{"displayId":2,"type":"key","key":"back"}'

# H.264 스트림 시작 → ws://192.168.55.84:8766 로 뷰어(또는 메인폰 미니창) 접속
curl -X POST http://192.168.55.84:8766/displays/stream -H 'Content-Type: application/json' \
     -d '{"displayId":2,"action":"start"}'

# 정리
curl -X POST http://192.168.55.84:8766/displays/destroy -H 'Content-Type: application/json' \
     -d '{"displayId":2}'
```

#### 미니PC(u2) · ADB 로 붙는 방법
```bash
# USB 로 연결된 공기계의 8766/8767 을 PC localhost 로 포워딩 (한 번만)
adb forward tcp:8766 tcp:8766
adb forward tcp:8767 tcp:8767

curl http://127.0.0.1:8766/displays
curl -X POST http://127.0.0.1:8766/displays/create -d '{"width":720,"height":1280}'

# 외부 에이전트가 화면을 직접 덤프하는 대안(ADB shell, 셸 권한 그대로)
adb shell screencap -d 2 -p > /tmp/vd2.png
adb shell uiautomator dump --display-id 2 /sdcard/vd2.xml

# WebSocket 제어 (웹소켓 클라이언트에서)
#   ws://127.0.0.1:8766  ← 슬롯1 가상화면 H.264 스트림 수신 + 제어
#   → {"type":"tap","x":0.5,"y":0.5}                  (이 슬롯의 가상화면)
#   → {"type":"tap","displayId":3,"x":0.5,"y":0.5}    (다른 슬롯 가상화면으로 라우팅)
#   → {"type":"swipe","displayId":3,"x1":..,"y1":..,"x2":..,"y2":..,"duration":240}
#   → {"type":"key","displayId":3,"key":"back"} / {"type":"keyframe"} / {"type":"ping"}
```
- Tailscale 로 원격 접속할 때는 `192.168.x.x` 대신 `100.x.x.x` 주소를 쓰면 됩니다.
- ADB 포워딩 · Tailscale 모두 **앱의 가상화면 API 서버(공기계 탭 [🧪 가상화면 PoC] → ＋ 가상화면 생성 또는 스트림 시작)** 가 켜져 있어야 합니다.
- `GET /displays` 응답의 `wsUrls` 에 폰의 모든 IPv4 기준 주소와 포트가 들어 있습니다.

---

## 2) UI 변경

### 공기계(송신) 탭 — 접이식 `🧪 가상화면 PoC (Shizuku)` 카드
- **Shizuku 상태 한 줄**: `✓ Shizuku 준비됨 · shell UID 2000` / 미설치 · 서비스 꺼짐 · 권한 필요 · 연결 중 안내.
- **[Shizuku 권한 허용] 버튼**: 상태에 따라 `Shizuku 설치 안내` → `Shizuku 앱 열기` → `Shizuku 권한 허용` → `서비스 연결 중…` → `권한 허용됨 ✓` 로 바뀌며, 그에 맞는 동작을 합니다.
- **[Shizuku 연결 확인]**: 바인더·권한·UserService 연결을 즉시 다시 확인합니다.
- **가상화면 크기(px)**: 기본 720×1280 (240~2400, 짝수로 자동 보정).
- **[＋ 가상화면 생성]**: 다음 빈 슬롯에 가상화면 생성(최대 2개).
- **활성 가상화면 목록**(동적 행): `가상화면 1 · displayId #2 · 720x1280 (320dpi)` + `● 스트리밍 중 · H.264 … · 뷰어 N대 · ws://<IP>:8766`
  각 행에 **[▶ 스트림 시작/■ 스트림 중지] [▶ 앱 실행] [■ 해제]** 버튼.
- **테스트 앱 패키지** 입력(기본 `com.android.settings`) — [▶ 앱 실행] 이 해당 가상화면에 띄웁니다.
- **가상화면 API 주소** 표시(선택 복사 가능): `http://<IP>:8766`, `ws://<IP>:8766`, `ws://<IP>:8767`.
- **[■ 가상화면 전체 끄기]**: 스트림·가상화면·API 서버를 모두 정리하고 서비스 종료(알림창의 `[가상화면 끄기]` 도 동일).

### 메인폰(보기) 탭 — 뷰어 화면 채널
- **[고급 설정] 안에 화면 채널 라디오**: `공기계 화면 / 🧪 가상화면 1 / 🧪 가상화면 2`.
- 선택 즉시 떠 있는 미니창이 해당 포트(8765/8766/8767)로 재연결하며, 선택값은 저장됩니다.
- 가상화면 스트림도 H.264 `TextureView` 렌더·터치 좌표·투명도·회전(`⟳`)을 그대로 씁니다.

### 유지되는 v0.2.3 기능
종료 버튼 개선(빨간 ✕·알약 ✕·첫 화면 원터치·알림 액션), 스크롤 최소화(권한 4/4 자동 접힘·접이식 고급 설정), 화면 가로·세로 전환(미니창 `⟳`·공기계 회전 토글), H.264 60fps, 다중 기기 프로필, 자동 재연결 백오프, `GET /status` · `/wake` · `/health` — 모두 그대로입니다.

---

## 3) 공기계 사전 세팅 체크리스트 (나은 님 · 진분홍 · 하마뮤즈 전달용)

> 공기계(진분홍이 쓰는 폰)에서 **한 번만** 해 두면 됩니다. 재부팅·Shizuku 업데이트 후에는 5~6번을 다시 확인하세요.

1. **Shizuku 앱 설치**
   - Play 스토어에서 `Shizuku`(패키지 `moe.shizuku.manager`, 개발자 RikkaApps) 검색·설치. (또는 공식 Release APK)
2. **개발자 옵션 켜기**
   - 설정 → 휴대전화 정보 → `빌드 번호` 7회 탭 → 개발자 옵션 활성화.
3. **무선 디버깅 페어링 (Wi-Fi ADB · PC 없이 폰에서 가능)**
   - 개발자 옵션 → `무선 디버깅` 켜기 → `무선 디버깅으로 페어링` → 생성되는 6자리 페어링 코드와 IP:포트·디버깅 포트를 확인.
   - 같은 화면에서 Shizuku 앱을 열고 `페어링` → 코드 입력 → `시작`을 누릅니다.
   - (USB 케이블이 있으면 PC에서 `adb devices` 로 한 번 연결한 뒤 Shizuku에서 `시작` 을 눌러도 됩니다.)
   - **주의**: Wi-Fi 가 바뀌거나 폰을 재부팅하면 무선 디버깅이 꺼집니다 → Shizuku 앱을 열어 다시 `시작`(또는 재페어링)해야 합니다.
4. **Shizuku 서비스 시작 확인**
   - Shizuku 앱 상단에 `Shizuku is running` (실행 중) 이 보이면 OK.
5. **pikle-mirror 에 Shizuku 권한 허용**
   - `pikle-mirror v0.3.0-poc` 설치 → `공기계 (송신)` 탭 → `🧪 가상화면 PoC (Shizuku)` 펼치기 →
     `[Shizuku 권한 허용]` → Shizuku 권한 팝업에서 **허용**.
   - 상태가 `✓ Shizuku 준비됨 · shell UID 2000` 이 되면 성공입니다.
   - (앱을 업데이트하면 Shizuku 가 UserService 버전 변경을 감지해 새로 연결합니다. `서비스 연결 중…` 이 길어지면 `[Shizuku 연결 확인]` 을 한 번 누르거나 Shizuku 앱을 껐다 켜세요.)
6. **재부팅 후 주의점**
   - 폰을 재부팅하면 **Shizuku 서비스가 꺼집니다** → Shizuku 앱을 열어 다시 `시작` → pikle-mirror `공기계(송신)` 탭에서 상태가 `✓` 인지 확인.
   - 배터리 최적화 제외(앱 체크리스트의 `배터리 최적화 제외`)와 알림 권한을 허용해 두면 가상화면 서비스가 백그라운드에서 덜 끊깁니다.
   - **RAM 주의**: 가상화면 1개당 앱 실행·H.264 인코더가 추가로 메모리를 씁니다. 1차 권장 상한은 **최대 2개**이며, 안 쓸 때는 `[■ 해제]`·`[■ 가상화면 전체 끄기]` 로 정리하세요.
   - 화면 녹화 방지(`FLAG_SECURE`) 앱과 일부 DRM 화면은 가상화면 캡처·스크린샷이 검게 나옵니다.

---

## 4) 버전 · API

- `versionCode 11 / versionName 0.3.0-poc`.
- `GET /status` 의 `version` 이 `0.3.0-poc`, PoC 필드 추가:
  `shizukuInstalled`, `shizukuPermission`, `shizukuReady`, `shizukuUid`, `virtualDisplays[]`(`displayId·slot·channel·name·width·height·dpi·orientation·streaming·port·clients·streamInfo`), `virtualStreaming`, `virtualPort`.
- 기존 `GET /wake` · `GET /health` · `GET /status`(0.2.2/0.2.3 필드) · WebSocket 프로토콜(0x01/0x02/0x03, hello/status/tap/swipe/key/text/wake/config/keyframe) 그대로 호환.
- `GET /displays` · `POST /displays/*` · `GET /displays/screenshot` 신규.

---

## 5) 테스트

**단위 테스트 125개 전부 통과** `./gradlew testDebugUnitTest -Duser.home=/workspace/home` (기존 87 + 신규 38)

| 테스트 | 개수 | 범위 |
|---|---|---|
| ShizukuStatusTest (신규) | 8 | Shizuku 설치→바인더→권한→UserService 연결 단계별 다음 행동·문구·준비 판정·shell UID 2000 |
| VirtualDisplayTest (신규) | 11 | 크기 정규화(짝수·클램프·DPI), 4단계 플래그 후보(API 30/34, AUTO_MIRROR 금지, TRUSTED), 슬롯/포트/채널, 정규화→픽셀 터치·스와이프·클램프, 키 매핑, 채널 포트 치환(경로·IPv6 포함), 알림 액션, Shizuku 의존성·매니페스트·AIDL·UserService/H264Streamer/VirtualDisplayService/WsLink/SenderService/MainActivity 배선 |
| DisplayApiTest (신규) | 12 | `/displays`·`/status`·`create` JSON 본문·빈 본문·잘못된 JSON 400·405·미지 경로 null(레거시 폴백)·OPTIONS 204·destroy/launch/input/stream 상태코드·screenshot displayId 검증/raw JPEG·백엔드 예외 500·쿼리 파싱·오류 JSON 이스케이프 |
| V030LayoutTest (신규) | 4 | 공기계 탭 접이식 `🧪 가상화면 PoC (Shizuku)` 카드 위치·기본 접힘·컨트롤 id·빨간 전체 끄기 버튼·뷰어 화면 채널 라디오(고급 설정 안)·헤더 v0.3.0-poc |
| StatusApiTest (갱신) | 5 | 0.3.0-poc 버전, shizuku/virtualDisplays/virtualStreaming/virtualPort JSON, 기본값 호환 |
| MirrorWsServerHttpTest (갱신) | 5 | 기존 4 + POST 본문·쿼리·헤더 파싱, httpHandler raw 응답, null 시 레거시 /health 폴백 |
| 기존 테스트 (Avc·WireProtocol·Geometry·LayoutXmlSafety·PermissionStatus·DeviceProfiles·Backoff·Controls·Rotation·V022·V023) | 80 | 전부 그대로 통과 |

---

## 6) 서명 · 설치

- debug 인증서 SHA-256 `91abdd6382799f8fb6330caf78131e635d5801de75cd02ce547861f46f4b268a` — 기존 설치본과 동일, **덮어쓰기 설치 가능**.
- APK 크기 **5,212,076 bytes** · SHA-256 `1a53cf0a9273a72cdc2bb7a46d9e97a13167266267ae83dc51559a29b8fe8bcf`.
- `versionCode 11 / versionName 0.3.0-poc` (`aapt dump badging` 확인).
- APK 1개를 두 폰 모두에 덮어 설치합니다. 공기계에서는 설치 후 공기계 탭에서 **새로 시작**하고(서비스는 설치 시 종료됨), 메인폰은 떠 있던 미니창을 껐다 다시 띄웁니다.

---

## 7) 실기 확인 필요 포인트 (검증 한계)

컨테이너에 폰이 연결되지 않아 아래는 **코드·단위 테스트·APK 빌드까지만 검증**했고 실기 동작은 확인하지 못했습니다.

1. **Shizuku 권한·UserService 바인딩**: Shizuku 앱 버전과 무선 디버깅 상태에서 `✓ Shizuku 준비됨 · shell UID 2000` 이 뜨는지.
2. **VirtualDisplay 생성**: 기기의 OS/제조사(Android 11~17, One UI 등)에서 4단계 플래그 후보 중 어느 것이 통과하는지.
   실패하면 `GET /status`·UI 의 `lastError` 와 `/displays/create` 응답의 `attempts` 에 예외 원문이 남습니다.
3. **Surface 직결 H.264 스트림**: 가상화면 → 인코더 → 미니창/WS 뷰어까지 첫 프레임이 뜨는지(물리 화면 꺼짐 상태 포함), 발열·fps.
4. **앱 실행**: `com.android.settings` 등이 `ActivityOptions.setLaunchDisplayId` 또는 `am start --display` 폴백으로 가상화면에 뜨는지.
5. **터치/키 주입**: `InputManager.injectInputEvent + setDisplayId` 또는 `input -d` 폴백으로 가상화면 각각에 정확히 들어가는지(물리 화면이 눌리지 않는지).
6. **스크린샷**: `screencap -d <id>` 가 동작하는지, BitmapFactory 변환·크기 제한(약 700KB) 내에 들어오는지.
7. **두 번째 가상화면**: 8767 포트 스트림·`displayId` 교차 라우팅·동시 2개 실행 시 RAM 사용량.
8. **ADB/Tailscale 외부 접근**: `adb forward tcp:8766 tcp:8766` 및 `100.x.x.x:8766` 접근, CORS.
