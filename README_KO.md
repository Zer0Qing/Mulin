<h1 align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</h1>
<p align="center">Android용 오픈 소스 개인 AI 어시스턴트</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <b>한국어</b> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0">Mulin v2.8.0</a> · <a href="https://museai.ltd/download/">APK 다운로드</a> · Android 8.0+ · <a href="LICENSE">GPLv3</a><br>
  <a href="https://museai.ltd">공식 웹사이트</a> · <a href="https://qm.qq.com/q/905451314">QQ 그룹 905451314</a>
</p>

<p align="center">
  <a href="#mulin이란-무엇인가">Mulin이란 무엇인가</a> ·
  <a href="#다운로드">다운로드</a> ·
  <a href="#빠른-시작">빠른 시작</a> ·
  <a href="#연결-방식">연결 방식</a> ·
  <a href="#기능-상세">기능 상세</a> ·
  <a href="#스크린샷">스크린샷</a> ·
  <a href="#소스에서-빌드">소스에서 빌드</a> ·
  <a href="#기여하기">기여하기</a>
</p>

---

## Mulin이란 무엇인가

<strong>Mulin(이전 이름 Muse)</strong>은 원하는 AI 모델을 Android 스마트폰에서 사용할 수 있는 개인 어시스턴트입니다. 대화와 문서 검색에 쓸 수 있으며, 권한을 허용하면 기기 작업도 맡길 수 있습니다. 앱에 가입할 필요가 없고, 대화 기록과 기억, 지식 베이스는 기본적으로 스마트폰에 저장됩니다.

- **대화와 기억.** 어시스턴트별로 모델과 역할을 설정하고 필요할 때 장기 기억을 켜세요. 대화에서 지식 베이스를 검색할 수 있습니다.
- **그룹과 후속 작업.** 한 그룹에서 여러 어시스턴트가 의견을 나누게 하거나 알림과 작업을 예약하세요. 결과는 원래 대화에서 확인할 수 있습니다.
- **도구와 자동화.** 웹을 검색하고, 접근을 허용한 파일을 처리하고, 대화에 인터랙티브 카드를 만들 수 있습니다. MCP 도구, 스킬, 플러그인을 추가하거나 기기 조작 권한을 허용할 수 있습니다.

---

## 다운로드

최신 공개 버전은 **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**이며 **Android 8.0(API 26) 이상**에서 사용할 수 있습니다.

메시지를 길게 누르면 원하는 부분을 선택해 복사할 수 있고, 두 번 누르면 추가 메뉴가 열립니다. 답변에는 어시스턴트가 실제로 찾아보고 사용한 자료의 출처가 표시됩니다.

| 기기 | 선택할 APK |
| --- | --- |
| 대부분의 Android 스마트폰 | `arm64-v8a` |
| 구형 32비트 ARM 기기 | `armeabi-v7a` |
| 아키텍처를 모르거나 x86/x86_64 에뮬레이터를 사용하는 경우 | `universal`(용량이 더 큼) |

- [GitHub 릴리스](https://github.com/Zer0Qing/Mulin/releases/latest)
- [공식 다운로드 페이지](https://museai.ltd/download/)

위 공식 경로에서 내려받으세요. 업데이트하려면 로컬 데이터를 먼저 백업하고 기존 공개 버전과 동일한 서명의 APK를 덮어 설치하세요.

---

## 빠른 시작

1. **모델을 연결합니다.** 첫 실행 안내를 따르거나 나중에 설정에서 모델 제공업체를 추가하세요. 앱의 무료 모델을 사용하거나 DeepSeek, Qwen, OpenAI, Anthropic, Gemini 또는 호환 API를 연결할 수 있습니다. 제공업체에서 요구하는 경우 API 키를 입력하고 연결을 테스트한 뒤 모델 목록을 불러오세요.
2. **첫 메시지를 보냅니다.** 대화 모델을 선택하고 대화를 시작하세요. 홈 화면 구성은 나중에 외관 설정에서 바꿀 수 있습니다.
3. **필요한 도구를 켭니다.** 텍스트 대화에는 기기 자동화 권한이 필요하지 않습니다. 화면을 조작하거나 스크립트를 실행하려면 앱의 안내를 따라 설정하세요.

---

## 연결 방식

- **모델 요청.** Mulin은 메시지와 답변에 필요한 맥락을 스마트폰에서 선택한 모델 엔드포인트로 보냅니다. 클라우드 모델을 사용하면 해당 업체가 요청을 처리하며 사용 한도와 요금을 정합니다. 자체 호스팅 엔드포인트를 사용하려면 스마트폰에서 해당 주소에 접속할 수 있어야 합니다.
- **기기에 저장되는 데이터.** 대화 기록, 기억, 지식 베이스는 기본적으로 스마트폰에 저장됩니다. 기억이나 지식 검색, 첨부 파일을 사용하면 관련 내용이 모델 요청에 포함될 수 있습니다. 외부 검색, 클라우드 백업, 메시지 연결을 사용하면 해당 데이터가 구성한 서비스로 전송됩니다.
- **선택적 연결.** MCP로 외부 도구를 연결할 수 있습니다. 연결 서비스는 메시지 콜백과 A2A 연결을 처리하며, 필요한 경우 인증 정보를 설정합니다. 원격 실행에는 자체 Linux 컴퓨팅 노드를 SSH로 연결할 수 있습니다.

---

## 기능 상세

<details>
<summary><b>채팅 및 읽기 경험</b> —— 듀얼 홈, 타이포그래피, 인터랙티브 카드, 음성·비전</summary>

- **두 가지 홈 레이아웃**: 3탭 구성과 바로 대화 시작형 서랍(Drawer) 레이아웃을 지원합니다.
- **안정적인 스트리밍**: SSE 스트리밍 중단/재개, 빈 스트림 자동 비스트리밍 폴백, 사고 강도(`OFF`~`XHIGH`) 설정을 지원합니다.
- **정돈된 가독성**: 한중일 문자와 영문·숫자·인라인 코드 사이의 간격 자동 보정(URL과 `$...$` 수식 보호), 20개 이상 언어 구문 강조, KaTeX, Mermaid, 전체 화면 아티팩트 리더를 제공합니다.
- **카드 내 조용한 상호작용**: HTML/SVG 카드 안에서 `window.muse.ask` / `saveState`로 채팅창을 어지럽히지 않고 백그라운드로 AI와 여러 턴을 주고받습니다.
- **멀티 모델 및 비전 보조**: 대화·제목·압축·기억 정리에 서로 다른 모델을 지정할 수 있고, 비전 미지원 모델에 이미지를 보낼 때는 비전 모델이 8가지 항목으로 설명을 만들어 전달합니다.
- **검색·음성·문서**: 웹 검색, 세션별 내장 브라우저, 스트리밍 음성 입력, 로컬/클라우드 TTS 및 음성 복제, PDF / DOCX / EPUB / 오프라인 OCR을 지원합니다.

</details>

<details>
<summary><b>기억과 지식 베이스</b> —— 4계층 기억, 독립 프로필, 로컬 RAG, 예약 알림</summary>

- **4계층 기억**: 대화 스트림 → 사실 추출 → 롤링 요약 → 주기적/수동 Dream 정리(롤백 지원).
- **독립 저장되는 '나에 대한 정보'**: 습관·건강·대인·업무/학습·취향 5개 영역을 지식 베이스와 분리된 로컬 파일에 보관하며 별도 스위치로 켜고 끌 수 있습니다.
- **로컬 RAG**: 벡터+키워드 하이브리드 검색, `@문서` 범위 지정, 대용량 파일 스트리밍 색인, 대형 폴더/지식 베이스 일괄 삭제를 지원합니다.
- **정밀 예약 선제 메시지**: 몇 분 뒤 또는 특정 시각에 깨어나 알림을 보내며, 방해 금지 시간과 사용자 무시에 따라 빈도를 조절합니다.

</details>

<details>
<summary><b>기기 자동화 및 클라우드 PC</b> —— 180+ 도구, proot 런타임, 가상 화면, SSH</summary>

- **계층형 도구 모음**: 180개 이상 내장 도구(MCP·플러그인·스킬 확장 시 200+개)를 `find_tools`로 필요할 때만 불러와 컨텍스트를 아낍니다.
- **다양한 실행 채널**: 별도 프로세스 접근성 서비스(앱 업데이트 후에도 유지), Shizuku, Root, Termux, 그리고 기본 APK 용량을 늘리지 않는 온디맨드 `proot` Ubuntu(Node / Python)를 지원합니다.
- **가상 디스플레이 & GUI Agent**: 숨겨진 백그라운드 화면에서 다단계 조작을 처리해 메인 화면을 가리지 않습니다.
- **경량 Linux 클라우드 PC(Compute Node)**: 개인 Linux 서버에 SSH 터널로 연결해 무거운 작업이나 원격 브라우저 실시간 제어를 맡길 수 있습니다.
- **안전 장치**: `device_shell` 허용 명령어 화이트리스트, 4단계 도구 권한, 위험도 승인, 작업공간 샌드박스, 제조사별 백그라운드 제한 진단을 포함합니다.

</details>

<details>
<summary><b>멀티 에이전트·그룹 채팅·채널·플러그인</b> —— WeChat / QQ / Feishu / Telegram / DingTalk</summary>

- **멀티 어시스턴트 & `@` 위임**: 어시스턴트별로 페르소나·모델·기억 공간을 나누고 `@이름`으로 작업을 맡기거나 그룹 회의에서 토론할 수 있습니다.
- **5개 외부 메신저 연동**: WeChat, QQ, Feishu, Telegram, DingTalk를 연결해 연락처별 대화는 분리하면서 같은 인격과 기억을 공유합니다.
- **MCP·스킬·JS 플러그인**: 외부 MCP 서버(OAuth/SSE), `.skill.json`, 화면 녹화 기반 스킬 컴파일, 샌드박스 JS 플러그인을 지원합니다.

</details>

<details>
<summary><b>외관·백업·프라이버시</b> —— 테마, 가져오기, 암호화 백업</summary>

- **커스터마이징**: 12종 라이트/다크 테마, 색각 이상 배려 팔레트, Android 12+ 다이나믹 컬러, 179개 자체 아이콘([muse-icons](https://github.com/Zer0Qing/muse-icons)), 7개 언어 UI.
- **백업과 마이그레이션**: 암호화 로컬 내보내기, WebDAV / S3 동기화, ChatGPT·CherryStudio·Chatbox·RikkaHub·Kelivo 기록 가져오기를 지원합니다.
- **기본 프라이버시**: 계정 없음, 텔레메트리 없음, Android Keystore 암호화, 전송 전 개인정보(전화번호·신분증·카드번호) 자동 마스킹을 지원합니다.

</details>

---

## 스크린샷

에뮬레이터에서 캡처한 화면으로, 가상의 예시 데이터를 사용했습니다.

<p align="center">
  <img src="screenshots/en/home.webp" width="180" alt="대화 홈">
  <img src="screenshots/en/chat.webp" width="180" alt="어시스턴트와의 대화">
  <img src="screenshots/en/group-chat.webp" width="180" alt="여러 어시스턴트와의 그룹 채팅">
  <img src="screenshots/en/knowledge.webp" width="180" alt="지식 베이스">
</p>
<p align="center">공식 사이트에서 원본 보기<br>
  <a href="https://museai.ltd/assets/screenshots/en/home.webp">대화 홈</a> · <a href="https://museai.ltd/assets/screenshots/en/chat.webp">어시스턴트와의 대화</a> · <a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">여러 어시스턴트와의 그룹 채팅</a> · <a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">지식 베이스</a>
</p>

<details>
<summary>스크린샷 더 보기</summary>

<p align="center">
  <img src="screenshots/en/assistants.webp" width="180" alt="어시스턴트 관리">
  <img src="screenshots/en/resources.webp" width="180" alt="리소스 및 도구">
  <img src="screenshots/en/automation.webp" width="180" alt="자동화">
  <img src="screenshots/en/settings.webp" width="180" alt="설정">
</p>
<p align="center">공식 사이트에서 원본 보기<br>
  <a href="https://museai.ltd/assets/screenshots/en/assistants.webp">어시스턴트 관리</a> · <a href="https://museai.ltd/assets/screenshots/en/resources.webp">리소스 및 도구</a> · <a href="https://museai.ltd/assets/screenshots/en/automation.webp">자동화</a> · <a href="https://museai.ltd/assets/screenshots/en/settings.webp">설정</a>
</p>

</details>

---

## 기술 스택 및 모듈

| 영역 | 기술 |
|---|---|
| 언어 / UI | Kotlin 2.4 · Jetpack Compose · Material 3 |
| 아키텍처 | MVVM + 단방향 데이터 흐름 · Koin |
| 데이터 / 검색 | Room (SQLite) · DataStore · ONNX Runtime · HNSW + FTS |
| 네트워크 / 원격 | OkHttp · Ktor · JSch (SSH 터널) |
| 런타임 / 파싱 | `proot` Ubuntu 런타임 · PDFBox · ML Kit OCR · 자체 PTY/xterm |
| 품질 검증 | detekt · ktlint · Android Lint · 커스텀 CI 스크립트 |

```text
:app                        메인 앱 (UI, 세션, 도구 오케스트레이션, 채널, 설정)
:ai                         모델 프로바이더 추상화 (OpenAI / Anthropic / Gemini)
:memory                     기억 엔진 (사실 저장소, 요약, 컴파일, Dream)
:conversation-core          공통 대화 상태 및 메시지 계약
:material3                  다이나믹 컬러 및 커스텀 테마 확장
:miniphone                  독립 미니폰 샌드박스 모듈
:accessibility(+provider)   접근성 서비스 및 별도 프로세스 유지 프로바이더
:virtual-display-*          가상 디스플레이 프로토콜 및 서버
:common                     로깅, Result, 프로세스 쓰기 게이트 등 공용 유틸리티
```

---

## 소스에서 빌드

필요 환경: **JDK 21**, **Android SDK** (Platform 36, Build-Tools 36.0.0).

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

릴리스 빌드는 명시적 버전 플래그와 루트 `keystore.properties`가 필요합니다:

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## 기여하기

이슈, PR, 플러그인, 번역 기여 모두 환영합니다:

- [기여 가이드](CONTRIBUTING.md) · [보안 정책](SECURITY.md) · [플러그인 문서](docs/plugin/)
- PR 전에 `ci/script/` 검사 스크립트와 단위 테스트를 확인해 주세요.

---

## 후원 및 연락처

Mulin은 1인 개발자가 무료 오픈소스로 만들고 유지하고 있습니다. 도움이 되었다면 커피 한 잔 정도의 자발적 후원으로 응원해 주실 수 있습니다:

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="WeChat Group">
  <img src="art/support/qq-group.jpg" width="180" alt="QQ Group">
</p>

청두의 개인 개발자가 유지보수하고 있습니다. 연락처 WeChat: `QingTian07707`.

---

## 라이선스

**GNU General Public License v3** (GPL v3). 자세한 내용은 [LICENSE](LICENSE) 및 [NOTICE](NOTICE)를 참고하세요.
