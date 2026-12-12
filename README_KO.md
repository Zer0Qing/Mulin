<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</p>

<p align="center">기기 저장을 기본으로 하는 Android용 오픈 소스 AI 어시스턴트</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <b>한국어</b> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="assets/readme/badges/release-v2.8.0.png" width="83" height="20" alt="정식 버전 v2.8.0"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="assets/readme/badges/apk-downloads-2026-12-13-29414.png" width="102" height="20" alt="APK 누적 다운로드 29,414회"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="assets/readme/badges/stars-2026-12-13-116.png" width="59" height="20" alt="GitHub 별 116개"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="GPLv3 라이선스"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 이상">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="art/support/qq-group.jpg"><img src="assets/readme/badges/qq-group-v1.png" width="157" height="28" alt="QQ 그룹 905451314 QR 코드"></a>
  <a href="https://museai.ltd"><img src="assets/readme/badges/website-v1.png" width="153" height="28" alt="Mulin 공식 웹사이트"></a>
  <a href="https://museai.ltd/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="공식 웹사이트에서 APK 다운로드"></a>
</p>

<p align="center">
  <a href="#mulin-소개">Mulin 소개</a> ·
  <a href="#기능-상세">기능 상세</a> ·
  <a href="#다운로드-및-설치">다운로드 및 설치</a> ·
  <a href="#빠른-시작">빠른 시작</a> ·
  <a href="#데이터와-연결">데이터와 연결</a> ·
  <a href="#스크린샷">스크린샷</a> ·
  <a href="#소스에서-빌드">소스에서 빌드</a> ·
  <a href="#기여하기">기여하기</a>
</p>

---

## Mulin 소개

Android에서 원하는 모델을 골라 여러 어시스턴트와 대화하고, 내 문서를 검색하거나 휴대전화 작업을 예약할 수 있습니다. 앱 계정은 필요하지 않으며 대화, 기억, 지식 베이스는 기본적으로 기기에 저장됩니다.

## 기능 상세

### 어시스턴트와 개인 또는 그룹 채팅

어시스턴트마다 모델과 역할을 정한 뒤, 한 명과 대화하거나 여러 명을 한 그룹에 초대할 수 있습니다. 메시지를 길게 눌러 텍스트를 선택하고, 두 번 눌러 메시지 메뉴를 여세요. 필요한 기능을 설정하면 이미지, 파일, 음성도 보낼 수 있습니다.

그룹 채팅에서 “한 명은 종이배 접는 법을 쓰고, 다른 한 명은 어린이 전시 안내문으로 다듬어 줘.”라고 요청해 보세요.

<details>
<summary>읽기, 인터랙티브 카드, 음성과 이미지</summary>

- 긴 답변은 전체 화면으로 읽을 수 있습니다. 채팅은 코드 강조, KaTeX 수식, Mermaid, 여러 문자 체계가 섞인 글의 간격 조정을 지원합니다. 답변 버전을 바꾼 뒤에는 선택한 답변에서 대화를 이어갈 수 있습니다.
- HTML·SVG 카드는 진행 상태를 저장하고 백그라운드에서 어시스턴트에게 질문할 수 있습니다. 단어 카드나 퀴즈, 작은 도구에 쓸 수 있습니다.
- 채팅, 제목, 요약, 기억 정리에 다른 모델을 선택할 수 있습니다. 이미지 이해, 음성 입력과 읽어 주기를 설정하고 PDF, DOCX, EPUB 및 오프라인 OCR을 이용할 수 있습니다.

</details>

<details>
<summary>어시스턴트 협업과 메시지 채널</summary>

- 어시스턴트별로 모델, 역할, 기억, 도구를 설정할 수 있습니다. 채팅에서 `@`로 다른 어시스턴트를 부르거나 그룹에서 자료를 공유하고 일을 나눠 맡길 수 있습니다.
- WeChat, QQ, Feishu, Telegram, DingTalk을 연결할 수 있습니다. 채널은 어시스턴트별로 관리하고 대화 기록은 연락처별로 보관합니다.

</details>

### 내 문서에서 답 찾기

문서를 지식 베이스로 가져와 채팅 중에 검색하고 답변에 인용된 출처를 열 수 있습니다. 새 지식 베이스는 기본 설정으로 오프라인 키워드 검색이 가능합니다. 장기 기억을 켜면 자주 쓰는 정보를 어시스턴트가 기억할 수 있습니다.

행사 안내서를 가져온 뒤 “미리 준비할 물건을 체크리스트로 만들고 PDF에서 근거가 되는 부분을 알려 줘.”라고 물어보세요.

<details>
<summary>장기 기억과 문서 검색</summary>

- 대화에서 필요한 정보를 뽑고 요약을 만들어 기억을 정리할 수 있습니다. 기억을 열면 원본 메시지와 수정 내역이 표시됩니다.
- 사용자 프로필은 기기에 별도로 보관되며 독립적으로 켜고 끌 수 있습니다.
- 새 라이브러리는 기본으로 오프라인 키워드 검색을 지원합니다. 의미 검색과 키워드 검색을 함께 쓰거나 `@문서`로 범위를 좁혀 답변에 인용된 출처를 열 수 있습니다.

</details>

### 알림과 휴대전화 작업 예약

어시스턴트에 알림이나 예약 작업을 맡기고 받은편지함에서 원래 대화로 돌아갈 수 있습니다. 필요에 따라 웹 검색, MCP 도구, 스킬, 플러그인을 추가하세요. 권한을 허용하면 어시스턴트가 기기를 조작할 수도 있습니다.

“금요일 오후 5시에 행사 준비물을 확인하라고 알려 줘.”라고 요청해 보세요. 예약 작업 메뉴에서 다음 실행 시간과 기록을 확인할 수 있습니다.

<details>
<summary>알림, 확장 기능, 로컬 실행 환경</summary>

- 예약한 알림이나 어시스턴트가 먼저 보내는 메시지를 받을 수 있고, 방해받지 않을 시간대를 설정할 수 있습니다.
- 도구 및 플러그인에서 MCP, 스킬, 플러그인을 관리하세요. `.skill.json` 파일을 가져오거나 작업 순서를 기록해 재사용할 스킬을 만들 수 있습니다.
- 필요에 따라 접근성, Shizuku, Root, Termux를 설정하세요. 별도로 내려받는 Ubuntu 환경에서 Node.js와 Python을 실행하거나 가상 화면에서 화면 작업을 할 수 있습니다.
- 로컬 리소스 센터에서 텍스트 모델이나 음성 리소스를 내려받아 오프라인으로 모델을 시험하거나 녹음을 글로 옮길 수 있습니다.
- SSH로 자체 Linux 컴퓨팅 노드에 연결할 수 있습니다. 기기 및 원격 작업에는 해당 권한이 필요하며 실행 전 확인을 요청할 수 있습니다.

</details>

### 대화 보관과 백업

Mulin을 쓰는 데 앱 계정이 필요하지 않습니다. 대화, 기억, 지식 베이스는 기본적으로 휴대전화에 저장됩니다. 홈 화면 구성과 디자인을 바꾸거나 데이터를 백업해 다른 기기로 옮길 수 있습니다.

휴대전화를 바꾸기 전에 암호화된 백업을 내보내고 새 기기에서 대화를 미리 본 뒤 복원하세요.

<details>
<summary>홈 화면, 백업, 데이터 이전</summary>

- 탭 화면이나 서랍 화면을 선택하고 테마, 말풍선, 동적 색상을 조정할 수 있습니다.
- 암호화된 로컬 백업을 내보내거나 WebDAV·S3 클라우드 백업을 설정하고, 지원되는 채팅 기록을 가져올 수 있습니다.
- API 키는 Android Keystore로 보호합니다. 요청 전에 민감한 정보를 가리는 기능을 켤 수 있습니다. 전송 범위는 데이터와 연결을 확인하세요.

</details>

## 다운로드 및 설치

최신 공개 버전은 **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**이며 **Android 8.0(API 26) 이상**에서 사용할 수 있습니다.

| 기기 | 선택할 APK |
| --- | --- |
| 대부분의 Android 스마트폰 | [`arm64-v8a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk) |
| 구형 32비트 ARM 기기 | [`armeabi-v7a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_armeabi-v7a.apk) |
| 아키텍처를 모르거나 x86/x86_64 에뮬레이터를 사용하는 경우 | [`universal`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk)(용량이 더 큼) |

- [GitHub 릴리스](https://github.com/Zer0Qing/Mulin/releases/latest)
- [공식 다운로드 페이지](https://museai.ltd/download/)

[APK 누적 다운로드 29,414회](https://github.com/Zer0Qing/Mulin/releases) · 2026-12-13 기준 GitHub Releases 정식 버전 APK 파일의 누적 다운로드 횟수입니다.

위 공식 경로에서 내려받으세요. 업데이트하려면 로컬 데이터를 먼저 백업하고 기존 공개 버전과 동일한 서명의 APK를 덮어 설치하세요.

## 빠른 시작

1. **모델을 연결합니다.** 첫 실행 안내를 따르거나 나중에 설정에서 모델 제공업체를 추가하세요. 앱의 무료 모델을 사용하거나 DeepSeek, Qwen, OpenAI, Anthropic, Gemini 또는 호환 API를 연결할 수 있습니다. 제공업체에서 요구하는 경우 API 키를 입력하고 연결을 테스트한 뒤 모델 목록을 불러오세요.
2. **첫 메시지를 보내세요.** 대화용 모델을 골라 채팅을 시작하세요.

## 데이터와 연결

모델 요청은 선택한 제공업체로 바로 전송됩니다. 답변에 필요한 메시지, 문서 일부, 첨부 파일이 포함될 수 있습니다. 사용 한도와 요금은 제공업체에서 정합니다. 자체 서버를 쓰는 경우 휴대전화에서 해당 주소에 접속할 수 있어야 합니다.

웹 검색, 클라우드 백업, 메시지 채널은 필요할 때 연결하세요. 전송된 데이터는 연결한 서비스에서 처리합니다. 기기 조작이나 스크립트 실행에는 해당 권한이나 실행 환경이 필요합니다.

## 스크린샷

예시 데이터를 사용한 에뮬레이터 화면입니다. 각 캡션을 열면 공식 웹사이트에서 원본을 볼 수 있습니다.

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/home.webp" width="176" alt="대화 홈"><br><a href="https://museai.ltd/assets/screenshots/en/home.webp">대화 홈</a></td>
    <td align="center"><img src="screenshots/en/chat.webp" width="176" alt="어시스턴트와의 대화"><br><a href="https://museai.ltd/assets/screenshots/en/chat.webp">어시스턴트와의 대화</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/group-chat.webp" width="176" alt="여러 어시스턴트와의 그룹 채팅"><br><a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">여러 어시스턴트와의 그룹 채팅</a></td>
    <td align="center"><img src="screenshots/en/knowledge.webp" width="176" alt="지식 베이스"><br><a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">지식 베이스</a></td>
  </tr>
</table>

<details>
<summary>스크린샷 더 보기</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/assistants.webp" width="176" alt="어시스턴트 관리"><br><a href="https://museai.ltd/assets/screenshots/en/assistants.webp">어시스턴트 관리</a></td>
    <td align="center"><img src="screenshots/en/resources.webp" width="176" alt="리소스 및 도구"><br><a href="https://museai.ltd/assets/screenshots/en/resources.webp">리소스 및 도구</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/automation.webp" width="176" alt="자동화"><br><a href="https://museai.ltd/assets/screenshots/en/automation.webp">자동화</a></td>
    <td align="center"><img src="screenshots/en/settings.webp" width="176" alt="설정"><br><a href="https://museai.ltd/assets/screenshots/en/settings.webp">설정</a></td>
  </tr>
</table>

</details>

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

<p align="center">
  <a href="https://museai.ltd">공식 웹사이트</a> · <a href="art/support/qq-group.jpg">QQ 그룹 QR 코드</a>
</p>

청두의 개인 개발자가 유지보수하고 있습니다. 연락처 WeChat: `QingTian07707`.

---

## 라이선스

**GNU General Public License v3** (GPL v3). 자세한 내용은 [LICENSE](LICENSE) 및 [NOTICE](NOTICE)를 참고하세요.
