# pikle-mirror v0.2.2 — 권한 체크리스트 · 최소화 알약 · 다중 공기계 · GET /status · 자동 재연결

**배포일** 2026-12-18 · **versionCode 9 / versionName 0.2.2** · 커밋 `(아래 배포 커밋)`

## 새 기능

### 1) 권한 체크리스트 카드 + 원클릭 복구
메인 화면 맨 위(탭보다 위)에 권한 카드가 추가됐습니다. 네 항목의 허용 여부를 `✓/○` 로 한눈에 보여 주고
`n/4 허용` 요약을 표시합니다.

| 항목 | 확인 방법 | 꺼져 있을 때 버튼 |
|---|---|---|
| 접근성 서비스 | `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` 에서 `com.naeun.picklemirror/.sender.MirrorAccessibilityService` 확인 (서비스 인스턴스 유무도 같이 확인) | **켜기** → 접근성 설정 |
| 다른 앱 위에 표시 (오버레이) | `Settings.canDrawOverlays()` | **허용** → 오버레이 권한 화면 |
| 배터리 최적화 제외 | `PowerManager.isIgnoringBatteryOptimizations()` | **제외** → 시스템 승인 팝업(`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), 실패 시 설정 목록 |
| 화면 캡처 동의 (H.264) | `SenderService.projectionActive` | **동의** → `MediaProjection` 동의 팝업 재요청 |

- 이미 허용된 항목의 버튼은 `설정` 으로 바뀌어 해당 설정을 다시 열 수 있습니다.
- `MediaProjection` 동의는 앱(서비스)을 다시 시작하면 시스템 팝업으로 다시 승인해야 한다는 점을 라벨에 적었습니다.
- 재설치 후 접근성 서비스가 꺼지는 문제를 첫 화면에서 바로 알 수 있습니다.
- 새 권한: `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (배터리 최적화 제외 원클릭 요청용).

### 2) 플로팅 창 최소화(–) 알약 토글 + 다중 공기계 전환
- 미니창 타이틀 바에 **`−` (최소화)** 버튼이 추가됐습니다. 누르면 창이 작은 알약(`▢ 기기 이름`, `bg_pill` 둥근 테두리)만 남습니다.
  - 알약은 **끌어서 이동**할 수 있고(타이틀 바와 같은 `DraggableTitleBar`), **탭하면 창이 복원**됩니다.
  - 최소화 중에도 WebSocket·스트리밍 연결은 그대로 유지되며, H.264 복원 시 `{"type":"keyframe"}` 으로 IDR 을 바로 요청해 첫 화면 지연을 줄였습니다.
  - 타이틀 바 버튼 폭을 28dp→24dp 로 줄이고 좌우 패딩을 조정해 작은 창(150dp)에서도 기기 이름 표시 폭을 유지했습니다.
- **다중 기기 프로필**: `Prefs` 에 여러 공기계(이름 · 🏠 집 주소 · 🌍 외부 주소 · MCP 주소)를 저장합니다.
  - 뷰어 탭의 **공기계 기기 프로필** 칩을 탭하면 그 기기로 바로 전환(떠 있는 미니창도 즉시 재연결).
  - `＋ 이 기기 추가`(최대 12대) / `현재 기기 삭제`(마지막 1대는 삭제 불가).
  - v0.2.1 이하에서 올라오면 기존 이름·주소가 첫 프로필(`서브폰`)로 자동 이전됩니다.

### 3) `GET /status` 상태 API + 뷰어 WebSocket 자동 재연결·백오프 강화
- 송신기(`MirrorWsServer`, 8765 포트)에 경량 `GET /status` 를 추가했습니다. (기존 `/health`·`/wake`·`/` 그대로)

```bash
curl http://192.168.55.84:8765/status
# {"ok":true,"service":"pickle-mirror","version":"0.2.2","listening":true,"port":8765,"clients":1,
#  "stream":{"mode":"h264","width":720,"height":1560,"fps":60,"bitrateKbps":6000,"info":"H.264 720x1560 · 60fps"},
#  "capture":"MediaProjection(H.264)",
#  "permissions":{"accessibility":true,"overlay":true,"batteryOptimizationIgnored":true,"projectionConsent":true},
#  "viewerName":"서브폰"}
```

- 뷰어(`WsLink`) 자동 재연결을 강화했습니다.
  - 연속 실패 시 **지수 백오프**: 0.8초 → 1.6 → 3.2 → 6.4 → 12.8 → 최대 15초 (각 단계 +최대 20% 무작위 지터).
  - 상태 문구에 재연결 대기 시간과 시도 횟수를 표시(예: `연결 실패 · 1.6초 후 재연결 (2회째)`).
  - 3초 이상 안정적으로 연결돼 있었다가 끊어진 경우는 백오프를 초기화해 바로 다시 연결합니다.
  - 종료 시 예약된 재연결 콜백을 모두 취소합니다.

### 제외 항목
- `VirtualDisplay` 가상화면, 무선 ADB 복구는 이번 버전에서 제외했습니다.

## 테스트

**단위 테스트 60개 전부 통과** `./gradlew testDebugUnitTest`

| 테스트 | 개수 | 범위 |
|---|---|---|
| WireProtocolTest | 7 | 기존 바이너리 프레이밍 |
| AvcTest | 9 | 기존 SPS/PPS 해석 |
| GeometryTest | 8 | 기존 fitCenter·좌표 |
| LayoutXmlSafetyTest | 3 | 기존 레이아웃 안전성(TextureView 배경 금지 등) |
| PermissionStatusTest (신규) | 6 | 접근성 설정 문자열 파싱(전체/축약 클래스명·목록·오타/다른 앱), 체크리스트 4항목 순서, 요약·개수 |
| DeviceProfilesTest (신규) | 9 | 프로필 직렬화 왕복(탭·줄바꿈·백슬래시·한글 이스케이프), 깨진 줄/중복 id 허용, 활성 선택 폴백, upsert/remove(마지막 1대 보호)/새 id |
| BackoffTest (신규) | 6 | 0.8/1.6/3.2/6.4/12.8초 성장, 15초 상한, 지터 ≤20%, 음수 시도·범위 밖 난수 클램프, 라벨 |
| StatusApiTest (신규) | 3 | `/status` JSON 필드·권한 블록, 문자열 이스케이프, 중괄호 균형 |
| MirrorWsServerHttpTest (신규) | 4 | 실제 소켓으로 `GET /status`(provider JSON·폴백), `/health`·`/wake`·`/`·404·405, 쿼리스트링 무시 |
| V022LayoutTest (신규) | 5 | 체크리스트 카드가 탭보다 상단, 4행 버튼 id, 기기 프로필 컨트롤, 미니창 `btnMin`/숨긴 `minPill`/`minPillLabel`, 버튼이 타이틀 바 안에 있는지 |

## 서명·설치

- debug 인증서 SHA-256 `91abdd6382799f8fb6330caf78131e635d5801de75cd02ce547861f46f4b268a` — 기존 설치본과 동일, **덮어쓰기 설치 가능**.
- APK 크기 5,107,642 bytes · SHA-256 `d4977911bd40068569a9854a4eb1475cfe76ccc82f5b63a8fe6331bf40d7a830`.
- `versionCode 9 / versionName 0.2.2` (`aapt dump badging` 확인).

## 설치·업데이트 방법

**두 폰 모두 같은 `pikle-mirror-v0.2.2.apk` 를 덮어 설치합니다.**

1. **공기계(진분홍 폰)**
   - 설치 후 **[송신 시작] 을 끄고 다시 켜기** (서버 코드가 바뀌었으므로 재시작 필요).
   - 메인 화면 위 체크리스트에서 `접근성 서비스`·`배터리 최적화 제외` 가 허용인지 확인.
   - H.264 를 쓰려면 `화면 캡처 동의` 도 허용(앱 재시작 시 재승인).
   - 상태 확인: 같은 주소로 `curl http://<공기계IP>:8765/status`.
2. **메인폰(나은 님 폰)**
   - 설치 후 **메인폰(보기)** 탭 → 맨 위 체크리스트에서 오버레이 권한·배터리 최적화 제외 확인.
   - 기존 이름·주소는 첫 기기 프로필로 자동 이전됩니다. 다른 공기계를 쓰려면 `＋ 이 기기 추가`.
   - **[미니창 띄우기]** → 타이틀 바 `−` 로 최소화 알약 테스트, 알약 탭으로 복원 확인.

## 다운로드

- raw: https://github.com/jinphoto20211-max/pikle-mirror/raw/main/apk/pikle-mirror-v0.2.2.apk
- 릴리즈: https://github.com/jinphoto20211-max/pikle-mirror/releases/tag/v0.2.2
