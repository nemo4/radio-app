# NEMO 라디오 (Android 앱)

[NEMO 유틸리티 허브](https://nemo4.github.io/page/)의 라디오 도구(`radio.html`)를 안드로이드 네이티브 앱으로 만든 것입니다.
웹(PWA)은 메모리 정리·최근 앱 '모두 닫기'를 하면 꺼지지만, 이 앱은 **재생 중이면 앱을 닫아도 알림창 재생 바와 함께 계속 재생**됩니다.

## 설치 (휴대폰)

1. 휴대폰 브라우저로 아래 주소를 열어 APK를 받습니다. (항상 최신 버전)
   - https://github.com/nemo4/radio-app/releases/latest/download/nemo-radio.apk
2. 처음 한 번은 "출처를 알 수 없는 앱 설치"를 허용합니다. (설정 → 브라우저 앱 → 알 수 없는 앱 설치 허용)
3. 새 버전이 나오면 앱 위쪽에 **"새 버전이 있습니다 [업데이트]"** 안내가 뜹니다. 누르면 앱이 받아서 설치 화면을 띄웁니다. (처음 한 번은 '이 출처 허용'을 켜야 함, 설정·최근 재생 목록은 유지)

## 기능

- SBS 파워FM·러브FM, KBS 1라디오·해피FM·클래식FM·쿨FM, MBC 표준FM·FM4U·올댓뮤직, EBS FM, CBS 음악FM
- 알림창·잠금 화면·블루투스 버튼으로 재생/정지, 이어폰을 빼면 멈춤
- 지금 방송 중인 프로그램 이름·이미지: 방송 카드·미니 플레이어·알림(실시간 정보)·캐스트 화면에 표시, 1분마다 확인 (이미지가 없으면 방송사 색 카드)
  - SBS·KBS·EBS는 방송사의 '지금 방송' 응답, MBC는 주간 편성표, CBS는 오늘 편성표로 계산 (방송사 홈페이지용 비공개 주소라 바뀌면 이름만 안 나옴)
  - 갤럭시의 미디어 출력 버튼이 사라지는 문제로 '출력 전환(Output Switcher)'은 쓰지 않음
- 선곡표: 미니 플레이어의 그림·방송 정보를 누르거나 방송 카드를 길게 누르면 지금 프로그램의 오늘 선곡표 (최근 곡이 위)
  - KBS·SBS·CBS는 나온 시각까지, MBC는 순서만. CBS는 앨범 이미지 없음. EBS는 게시판에만 올라와 홈페이지 열기 버튼만 제공
- 저장한 곡: 선곡표에서 곡 옆 ＋를 누르면 담김(다시 누르면 빼기). 메인 위쪽 바 오른쪽 버튼으로 목록을 보고, 곡을 누르면 YouTube Music에서 듣기·YouTube에서 찾기·삭제
  - 이 기기에만 저장 (최대 500곡, 같은 곡은 한 번만). 앱을 지우면 함께 지워짐
  - 공유 받기: Shazam·YouTube Music 등에서 [공유 → NEMO 라디오에 담기] → 제목·가수 확인(고칠 수 있음) 후 저장. 마지막으로 들은 방송·지금 프로그램도 함께 기록
    - Shazam 링크는 곡 페이지의 구조 데이터(곡 이름·가수)와 앨범 이미지, YouTube 링크는 공개 oEmbed로 읽음
- 아래쪽 미니 플레이어의 캐스트 버튼으로 구글 홈·크롬캐스트에 보내기 (구글 기본 미디어 수신기, 웹과 같음). 캐스트가 끊기면 휴대폰으로 돌아와 멈춘 상태로 대기
- 앱 안 업데이트: 켤 때 GitHub Releases의 최신 버전을 확인
- 방송사 토큰이 만료돼 끊기면 주소를 새로 받아 자동으로 다시 연결 (최대 3번)
- 최근에 들은 방송부터 보여 줌 (이 기기에만 저장)
- MBC는 방송사 주소를 운영자 n8n 중계 서버(`/webhook/radio/mbc`)에서 받아 옴 (웹 라디오와 같음)

## 구조

```text
app/src/main/java/io/github/nemo4/radio/
├── Stations.kt        # 방송 목록 (id는 저장 키라 바꾸지 말 것)
├── StreamResolver.kt  # 방송사 API에서 실제 m3u8 주소 받기 (30분 기억)
├── ProgramGuide.kt    # 지금 방송 중인 프로그램 이름·이미지 주소 (끝나는 시각까지 기억)
├── ImageLoader.kt     # 프로그램 이미지 받기 (줄여서 메모리에 기억, 라이브러리 없음)
├── Playlist.kt        # 방송사별 선곡표 받기 (KBS·SBS·MBC·CBS)
├── PlaylistActivity.kt # 선곡표 화면 (곡마다 ＋ 저장 버튼)
├── SongStore.kt       # 저장한 곡 (이 기기 SharedPreferences, JSON)
├── SavedActivity.kt   # 저장한 곡 화면
├── ShareActivity.kt   # 공유 받기 (Shazam 등에서 보낸 곡을 저장한 곡에 담기)
├── PlaybackService.kt # Media3 재생 서비스 (포그라운드 재생, 알림, 자동 재연결, 휴대폰↔캐스트 전환)
├── Cast.kt            # 캐스트 설정(기본 미디어 수신기) + 재생 항목 ↔ 캐스트 항목 변환
├── UpdateChecker.kt   # 앱 안 업데이트 (최신 릴리스 확인 → APK 받기 → 설치 화면)
└── MainActivity.kt    # 방송 고르기 화면 (코드로 그림: 로고 바, 3열 카드, 아래쪽 미니 플레이어)
.github/workflows/build.yml  # APK 빌드 → Releases 업로드
```

## 빌드 (PC에 안드로이드 SDK 없이)

- `main`에 푸시하면 GitHub Actions가 APK를 빌드해 Releases에 `v1.0.<실행 번호>`로 올립니다. 버전 번호(versionCode)도 실행 번호를 씁니다.
- 서명 키는 저장소 비밀값 `RADIO_KEYSTORE_B64`(PKCS12 파일을 base64로), `RADIO_KEYSTORE_PASSWORD`에 있습니다. 키 별칭은 `radio`입니다.
- **서명 키 원본 파일은 PC에 따로 보관합니다. 잃어버리면 새 키로 만든 앱은 덮어 설치가 안 되어 앱을 지우고 다시 설치해야 합니다.**
- 로컬에서 빌드하려면 JDK 17·Android SDK를 설치한 뒤 `gradle assembleRelease` (키가 없으면 디버그 키로 서명)

## 기술

Kotlin, AndroidX Media3 1.5 (ExoPlayer + HLS + MediaSessionService + CastPlayer), Google Cast SDK, minSdk 26(Android 8.0), targetSdk 35
