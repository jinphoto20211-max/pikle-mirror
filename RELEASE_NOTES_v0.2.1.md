# pikle-mirror v0.2.1 — TextureView 크래시 핫픽스

**배포일** 2026-12-15 · **versionCode 8 / versionName 0.2.1** · 커밋 `(아래 배포 커밋)`

## 무엇을 고쳤나

v0.2.0 은 메인폰에서 미니창을 띄우는 순간 앱(OverlayService)이 즉시 죽었습니다.

```
java.lang.UnsupportedOperationException:
  TextureView doesn't support displaying a background drawable
```

원인은 `app/src/main/res/layout/overlay_card.xml` 의 H.264 출력용 뷰 한 줄이었습니다.

```xml
<TextureView
    android:id="@+id/videoView"
    android:background="#000000" />   <!-- ← 여기 -->
```

`TextureView` 는 `setBackground()` / `android:background` 를 지원하지 않습니다. 레이아웃을
inflate 하는 순간 예외가 나고, 그 예외로 `OverlayService` 가 곧바로 종료됐습니다.

- `android:background="#000000"` 한 줄을 제거했습니다. 검은 바탕은 부모 `FrameLayout(@id/imageHolder)` 의
  `android:background="#000000"` 이 이미 담당하므로 화면은 이전과 똑같이 검게 보입니다.
- `app/src/main` 전체에서 `TextureView` 에 `setBackground*` 를 호출하는 코드가 없는지 확인했습니다(없음).

## 재발 방지 테스트

`app/src/test/java/com/naeun/picklemirror/LayoutXmlSafetyTest.kt` (3 테스트) 추가 — `./gradlew test` 에 포함됩니다.

1. `allLayoutsAreWellFormed` — `res/layout/*.xml` 이 모두 정상 파싱되는지.
2. `noTextureViewHasBackground` — 어떤 레이아웃에서도 `<TextureView>` 에 `android:background` 가 붙지 않는지.
3. `overlayCardKeepsBlackBackdropOnImageHolder` — `@id/imageHolder` 가 `#000000` 을 갖고, `@id/videoView` 는
   background 속성 없이 inflate 되는지(이번 수정 내용 고정).

실제로 `android:background` 를 다시 넣어 테스트를 돌려 **2개가 실패**하는 것을 확인한 뒤 되돌려 통과시켰습니다
(가드가 실제로 동작함).

**테스트 결과: 27개 전부 통과** — WireProtocol 7 / Avc 9 / Geometry 8 / LayoutXmlSafety 3.

## 서명·설치

- debug 인증서 SHA-256 `91abdd6382799f8fb6330caf78131e635d5801de75cd02ce547861f46f4b268a` — 기존 설치본과 동일,
  **덮어쓰기 설치 가능**.
- APK 크기 5,091,714 bytes · SHA-256 `3eee19ec2cddd7724b2686130d6ec1e77cf9899b5e164f5aa44351c2218afb71`.

## 업데이트 방법

1. **메인폰·공기계 둘 다** v0.2.1 APK 를 덮어 설치합니다.
2. 공기계는 설치 후 **[송신 시작] 을 껐다 켜기**.
3. 메인폰은 `화면 보기` 탭에서 **[미니창 띄우기]** — 이제 크래시 없이 미니창이 뜹니다.

기능은 v0.2.0 과 같습니다(H.264 60fps · 스트리밍 설정 · 투명도 · 집/외부 주소 · `/wake` · 터치 좌표 보정).
