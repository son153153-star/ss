# 한마디 실시간 자막 (Hanmadi Live) — Android 전용 네이티브 앱 (.apk)

Mimi 앱을 전혀 쓰지 않고 **내 휴대폰 내부 소리(유튜브·트위치·넷플릭스·브라우저 등)** 또는 **마이크 소리**를 직접 잡아 **다른 앱 화면 위에 반투명 한국어 구어체 자막 오버레이**를 띄워주는 자체 제작 Android 앱 전체 소스 패키지입니다.

- **실시간 음성 인식**: [`gemini-3.5-transcribe-live`](https://aistudio.google.com/docs/live-api/live-transcribe) (16kHz 16-bit PCM WebSocket 스트리밍, 출발 언어 고정 지원)
- **한국어 구어체 의역**: [`gemini-3.8-flash`](https://aistudio.google.com/docs/models/gemini-3.8-flash) (`reasoning_effort: "low"`, 직역투 원천 배제 시스템 프롬프트 + 직전 3줄 대사 문맥 슬라이딩 윈도우 탑재, [Gemini OpenAI 호환 엔드포인트](https://aistudio.google.com/docs/openai))

## 코딩·프로그램 설치 없이 휴대폰 설치용 `.apk` 파일 만드는 방법 (약 3분)

컴퓨터에 Android Studio 같은 무거운 개발 도구를 전혀 설치할 필요가 없습니다. GitHub 무료 계정에 이 폴더를 올리기만 하면 클라우드 서버가 자동으로 휴대폰 설치 파일(`app-debug.apk`)을 만들어 줍니다.

1. 압축을 푼 폴더 안의 모든 파일(`app/`, `.github/`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`)을 확인합니다.
2. [GitHub 새 저장소 만들기](https://github.com/new)에 접속해 이름(예: `hanmadi-subtitle`)을 적고 **Create repository**를 누릅니다.
3. 화면 가운데의 **uploading an existing file** 링크를 눌러 압축 푼 폴더 안의 파일들을 통째로 끌어다 놓고 **Commit changes**를 누릅니다. (숨김 폴더인 `.github/workflows/build-apk.yml`이 함께 올라가야 자동 빌드가 실행됩니다.)
4. 상단 **Actions** 탭을 클릭하면 **Build Hanmadi Subtitle APK** 작업이 자동으로 돌아가며 약 2~3분 뒤 초록색 체크 표시가 뜹니다.
5. 완료된 작업 아래쪽 **Artifacts** 항목에서 **`hanmadi-live-subtitle-apk`**를 눌러 휴대폰에 다운로드하고 압축을 풀어 `app-debug.apk`를 설치합니다.
6. 앱을 실행해 [Google AI Studio](https://aistudio.google.com/apikey)에서 발급받은 Gemini API 키를 넣고 **다른 앱 위에 표시 권한**을 허용한 뒤 **반투명 자막 오버레이 시작**을 누르면 유튜브·방송 화면 위에 자연스러운 구어체 자막이 뜹니다!
