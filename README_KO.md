<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin, 기기 저장을 기본으로 하는 Android AI 어시스턴트">
</p>

<p align="center">기기 저장을 기본으로 하는 Android용 오픈 소스 AI 어시스턴트</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <b>한국어</b> · <a href="README_ES.md">Español</a> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="https://img.shields.io/github/v/release/Zer0Qing/Mulin?style=flat-square&amp;label=release" alt="최신 공개 릴리스"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="GitHub 릴리스 첨부 파일 다운로드 수"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="https://img.shields.io/github/stars/Zer0Qing/Mulin?style=flat-square" alt="GitHub 스타"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="GPLv3 라이선스"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 이상">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="https://qm.qq.com/q/1E0hVqxkOs"><img src="assets/readme/badges/qq-group-v1.png" width="157" height="28" alt="QQ 그룹 905451314 가입하기"></a>
  <a href="https://getmulin.com"><img src="assets/readme/badges/website-v1.png" width="153" height="28" alt="Mulin 공식 웹사이트 getmulin.com"></a>
  <a href="https://getmulin.com/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="공식 웹사이트에서 APK 다운로드"></a>
</p>

<p align="center">
  <a href="#mulin-소개">Mulin 소개</a> ·
  <a href="#기능-상세">기능 상세</a> ·
  <a href="#스크린샷">스크린샷</a> ·
  <a href="#다운로드-및-설치">다운로드 및 설치</a> ·
  <a href="#빠른-시작">빠른 시작</a> ·
  <a href="#소스에서-빌드">소스에서 빌드</a> ·
  <a href="#기여하기">기여하기</a>
</p>

---

## Mulin 소개

Mulin은 기기 저장을 기본으로 하는 Android AI 어시스턴트입니다. 한 어시스턴트와 대화하거나 여러 어시스턴트에게 자료 검토, 토론, 후속 작업을 맡길 수 있습니다.

앱 계정을 만들 필요가 없습니다. 대화, 기억, 지식 베이스는 기본적으로 기기에 저장됩니다. 원하는 모델 제공자를 연결하거나 리소스 센터에서 지원되는 오프라인 모델을 내려받을 수 있습니다.

- **지난 대화를 이어가세요.** 어시스턴트가 기억한 내용을 원본 메시지와 함께 확인하고 수정하거나 지울 수 있습니다.
- **자료를 함께 검토하세요.** 문서를 지식 베이스로 가져와 출처와 함께 답을 받거나 그룹 대화에서 여러 어시스턴트에게 검토를 나눠 맡길 수 있습니다.
- **할 일을 맡기세요.** 예약 작업의 실행 기록을 확인하고 받은편지함에서 원래 작업이나 대화로 돌아갈 수 있습니다.
- **결과를 대화에 남기세요.** 답변에 수식, 흐름도, 인터랙티브 카드를 담을 수 있습니다. 행사 안내서를 출처가 있는 체크리스트와 진행 상황이 저장되는 복습 카드로 만들어 보세요.

[GitHub에서 릴리스 목록 보기](https://github.com/Zer0Qing/Mulin/releases) · 배지는 GitHub에 공개된 릴리스의 모든 첨부 파일 다운로드 횟수를 합산합니다.

---

## 기능 상세

- **네 층의 기억.** 사실, 오늘, 최근(이번 주 앞부분), 장기로 나눠 정리합니다. 다음에 어린이 전시를 준비할 때 어시스턴트가 전시 설명문의 문체에 관한 선호를 불러올 수 있습니다.
- **지식 베이스.** 행사 안내서 PDF를 가져온 다음 채팅에서 지식 베이스의 안내서를 선택하고 “자원봉사자는 몇 시까지 와야 하고 무엇을 가져와야 해?”라고 물어보세요. Mulin이 지정한 자료에서 관련 부분을 찾아 질문과 함께 모델에 전달합니다. 답변에 인용이 있으면 열어서 원문을 확인할 수 있습니다.
- **자동화.** 매주 금요일에 지식 베이스 접근을 허용한 어시스턴트가 행사 안내서를 읽고, 다음 주 준비물을 골라 체크리스트로 정리하도록 설정할 수 있습니다. 결과는 실행 기록에서 확인합니다.

<details>
<summary><b>네 층의 기억</b> · 저장, 불러오기, 관리</summary>

- **대화가 기억이 되는 과정.** 장기 기억을 켜면 Mulin이 대화에서 내가 표현한 사실, 선호, 관계를 뽑아낼 수 있습니다. 대화가 이어지면 요약을 갱신하고, 장기적으로 정리하면서 중복 정보를 합칠 수 있습니다.
- **전시 준비를 예로 들면.** 층마다 다음과 같은 내용이 남을 수 있습니다.
  - **중요한 사실.** 어린이용 전시 설명문에는 전문 용어를 적게 쓰는 것을 선호합니다.
  - **오늘.** 오늘 전시 설명문의 초안을 완성했습니다.
  - **최근(이번 주 앞부분).** 요 며칠 자원봉사자 일정을 여러 차례 확인했습니다.
  - **장기.** 어린이 과학 전시를 꾸준히 맡고 있습니다.
- **다음 대화에서 쓰는 법.** 새 질문과 관련된 사실을 찾고, 사용할 수 있는 범위에서 고정한 항목, 정리된 기억, 대화 요약도 함께 쓸 수 있습니다.
- **확인하고 고치기.** 기억 화면에서 사실을 검색하거나 직접 추가하고 기억을 갱신할 수 있습니다. 출처가 있는 기록은 원본 메시지로 돌아갈 수 있고, 수정 이력과 관련 기억도 확인할 수 있습니다. 저장한 사실은 수정, 삭제, 중요도 변경, 고정 및 해제가 가능합니다. 권한이 있는 어시스턴트는 특별히 기억해 달라고 한 내용을 고정할 수 있습니다.
- **기억 공간과 개인정보.** 기억 화면에서 공간을 바꿀 수 있습니다. 사실은 어시스턴트와 선택한 공간별로 관리하고 개인 프로필은 따로 설정합니다. 설정에서 장기 기억과 대화 불러오기를 켜거나 끄고 기억 사용량을 조절할 수 있습니다. 기억은 기본적으로 기기에 저장되며, 외부 모델을 쓰면 관련 내용이 요청에 포함될 수 있습니다.
- **후속 연락.** 시점이 있는 일을 기록하고 방해 금지 시간과 유효 기간에 맞춰 알림을 예약할 수 있습니다.

</details>

<details>
<summary><b>지식 베이스</b> · 자료 가져오기부터 원문 확인까지</summary>

- **파일을 가져와 색인 만들기.** PDF, Word(DOCX), PPTX, XLSX, Markdown, 일반 텍스트, EPUB 등 지원하는 파일을 한꺼번에 가져오고 실패한 파일만 다시 시도할 수 있습니다. Mulin은 읽을 수 있는 본문을 찾아보기 쉬운 분량으로 나누고 기기에 색인을 만듭니다. 형식에 따라 페이지, 문단, 셀 같은 위치 정보도 남깁니다. 이미지나 스캔에는 문자 인식이 필요할 수 있고, 읽어 낸 내용만 색인에 들어갑니다.
- **고른 자료에서 검색하기.** 안내서 색인이 준비되면 채팅의 + 메뉴에서 지식 베이스를 열어 안내서를 선택합니다. 입력창에 안내서를 가리키는 `@` 멘션이 추가되면 질문을 이어서 입력하세요. 어시스턴트는 접근을 허용한 자료만 읽을 수 있습니다. 새 지식 베이스는 기본적으로 “접수” 같은 키워드를 오프라인으로 검색할 수 있습니다. 의미를 비교하는 임베딩 모델을 설정하고 혼합 검색을 켜면 표현이 달라도 뜻이 비슷한 부분을 찾을 수 있습니다.
- **답변에서 원문 확인하기.** 검색에서 찾은 관련 부분을 질문과 함께 선택한 모델에 전달합니다. 답변이 검색된 부분을 명시적으로 인용하면 해당 답변에 인용이 표시됩니다. 인용을 열어 발췌문을 보고, 출처와 위치 정보가 있으면 PDF 페이지, 문서 문단, 슬라이드, 표의 셀로 이동할 수 있습니다.
- **주제별로 공부하기.** 안내서와 자원봉사자 안내문을 “자원봉사자 교육” 주제에 연결해 출처가 있는 브리핑과 복습 카드를 만들 수 있습니다. 자료를 바꾼 뒤에는 다시 생성할 수 있습니다.
- **외부 서비스에 연결하는 경우.** 키워드 색인과 검색은 기기에서 실행할 수 있습니다. 클라우드 문서 분석을 설정해 사용하면 파일이 해당 서비스에 전송될 수 있습니다. 클라우드 임베딩을 허용하면 본문 일부나 검색어가 해당 서비스에 전달됩니다. 클라우드 모델을 선택하면 답변이나 학습 자료에 쓰이는 발췌문도 모델 요청에 포함될 수 있습니다.

</details>

<details>
<summary><b>채팅과 읽기</b> · 홈, 답변 분기, 인터랙티브 카드, 미디어</summary>

- **홈과 브리핑.** 대화·어시스턴트·그룹 탭을 오가거나 서랍에서 작업 공간, 할 일, 받은편지함을 엽니다. 지난 일일 브리핑의 주제는 원래 어시스턴트와 이어서 이야기할 수 있습니다.
- **메시지와 답변 분기.** 길게 눌러 텍스트를 선택하고 두 번 눌러 메시지 메뉴를 엽니다. 이전 질문을 수정하거나 답변을 바꾸면 그 분기에서 이어집니다. 전송 대기 메시지는 순서를 바꾸거나 바로 보내거나 지울 수 있습니다.
- **읽기와 카드.** 긴 답변은 전체 화면에서 읽을 수 있습니다. 코드 강조 표시, KaTeX, Mermaid를 지원하고 HTML·SVG 카드 안에서 진행 상황을 저장하거나 질문할 수 있습니다.
- **이미지, 음성, 모델.** 더하기 메뉴에서 사진을 찍거나 파일을 선택합니다. 길게 눌러 말하고, 손을 떼어 보내거나 위로 밀어 취소할 수 있습니다. 대화, 제목, 요약, 기억, 이미지, 음성에 서로 다른 모델을 지정할 수 있습니다.
- **작업 공간과 창작.** 이미지와 영상 초안을 저장할 수 있습니다. 흐름도를 Mermaid 또는 SVG로, 편집한 프레젠테이션을 PPTX로 내보낼 수 있습니다.

</details>

<details>
<summary><b>자동화와 기기 조작</b> · 예약 작업, 실행 환경, 가상 화면, 내 호스트</summary>

서랍의 ‘예약된 작업’에서 작업을 만들고 자료 접근을 허용한 어시스턴트를 선택한 뒤, 실행할 단계를 입력하고 매주 반복하도록 설정하세요.

- **실행 조건.** 예약 작업은 한 번, 반복 일정 또는 수동으로 실행할 수 있습니다. 담당 어시스턴트를 지정하고 다음 실행 시간을 확인하세요. 일부 루틴에서는 설정한 시간이나 이벤트 조건도 쓸 수 있습니다. 후속 연락의 방해 금지 시간과 유효 기간은 따로 정합니다.
- **실행 범위.** 현재 작업과 실행 경로에서 켜고 허용한 도구만 사용합니다. 작업에 따라 작업 공간 파일, 채널, 기기 접근을 설정하세요. 승인이 필요한 동작은 확인을 기다립니다. 지원되는 가상 화면은 직접 이어받을 수 있습니다.
- **실행 확인과 중지.** 예정 시간, 실행 기록, 실패 또는 결과를 알 수 없는 항목을 확인하세요. 받은편지함에서 작업이나 대화로 돌아갈 수 있습니다. 일정을 일시중지하면 다음 실행부터 멈춥니다. 이미 외부 서비스에 보낸 동작은 해당 서비스에서 확인하세요.
- **실행에 영향을 주는 조건.** Android의 백그라운드 및 절전 설정, 알림 권한, 네트워크, 모델, 기기 준비 상태가 실행이나 알림에 영향을 줍니다. 결과는 실행 기록에서 확인하세요.
- **스크립트와 오프라인 리소스.** 앱에서 Ubuntu 실행 환경을 내려받아 Node.js나 Python을 사용할 수 있습니다. 리소스 센터에서 오프라인 텍스트 모델과 음성 전사 리소스도 관리합니다.
- **내 기기 연결.** 자신의 Linux 호스트를 연결할 수 있습니다. 지원되는 페어링 PC에서 ACP 작업을 이어가고, 호환 A2A 상대에게 위임한 결과를 원래 대화에서 받을 수 있습니다.

</details>

<details>
<summary><b>여러 어시스턴트, 그룹, 채널, 플러그인</b> · 업무 분담, 받은편지함, 확장 기능</summary>

- **업무 나누기.** 어시스턴트마다 모델, 역할, 기억, 도구를 지정할 수 있습니다. `@`로 위임하거나 같은 그룹에 초대하고, 멤버별 결과를 열어 한 명만 다시 시도할 수 있습니다.
- **메시지 채널.** WeChat, QQ, Feishu, Telegram, DingTalk를 연결할 수 있습니다. 채널과 메시지는 어시스턴트별로 관리하며 받은편지함에서 원래 대화를 엽니다.
- **도구 확장.** 도구 및 플러그인에서 MCP, 스킬, 플러그인을 관리할 수 있습니다. 설치할 때 권한을 확인하고, 기록한 기기 조작은 스킬로 만들 수 있습니다.

</details>

<details>
<summary><b>디자인, 백업, 개인정보</b> · 홈 화면, 보기 설정, 백업 미리보기, 권한</summary>

- **외관 바꾸기.** 탭 홈과 서랍 홈을 전환하고 테마, 글꼴, 말풍선, 홈 아이콘을 바꿀 수 있습니다. 화면의 펫에 바로가기를 지정할 수도 있습니다.
- **복원 전 확인.** 암호화한 로컬 백업을 내보내거나 WebDAV 또는 S3를 설정합니다. 복원 전 백업에서 대화를 검색하고 지원되는 채팅 기록을 가져올 수 있습니다.
- **정보를 보낼 때의 권한.** API 키는 Android Keystore로 보호합니다. 요청 전 민감한 정보를 가릴 수 있고 도시 정보와 건강 요약 권한을 따로 설정할 수 있습니다.

</details>

---

## 스크린샷

각 캡션을 열면 공식 웹사이트에서 원본을 볼 수 있습니다. [Mulin 공식 사이트 열기](https://getmulin.com)

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/home.jpg" width="176" alt="대화 홈"><br><a href="https://getmulin.com/assets/screenshots/en/home.webp">대화 홈</a></td>
    <td align="center"><img src="screenshots/readme/en/chat.jpg" width="176" alt="어시스턴트와의 대화"><br><a href="https://getmulin.com/assets/screenshots/en/chat.webp">어시스턴트와의 대화</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/group-chat.jpg" width="176" alt="여러 어시스턴트와의 그룹 채팅"><br><a href="https://getmulin.com/assets/screenshots/en/group-chat.webp">여러 어시스턴트와의 그룹 채팅</a></td>
    <td align="center"><img src="screenshots/readme/en/knowledge.jpg" width="176" alt="지식 베이스"><br><a href="https://getmulin.com/assets/screenshots/en/knowledge.webp">지식 베이스</a></td>
  </tr>
</table>

<details>
<summary>스크린샷 더 보기</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/assistants.jpg" width="176" alt="어시스턴트 관리"><br><a href="https://getmulin.com/assets/screenshots/en/assistants.webp">어시스턴트 관리</a></td>
    <td align="center"><img src="screenshots/readme/en/resources.jpg" width="176" alt="리소스 및 도구"><br><a href="https://getmulin.com/assets/screenshots/en/resources.webp">리소스 및 도구</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/automation.jpg" width="176" alt="자동화"><br><a href="https://getmulin.com/assets/screenshots/en/automation.webp">자동화</a></td>
    <td align="center"><img src="screenshots/readme/en/settings.jpg" width="176" alt="설정"><br><a href="https://getmulin.com/assets/screenshots/en/settings.webp">설정</a></td>
  </tr>
</table>

</details>

---

## 다운로드 및 설치

Android 8.0(API 26) 이상이 필요합니다. GitHub 최신 릴리스의 첨부 파일에서 기기에 맞는 APK를 고르거나 공식 사이트에서 내려받으세요.

| 기기 | 선택할 APK | 참고 |
| --- | --- | --- |
| 대부분의 최신 Android 휴대전화 | `arm64-v8a` | 대부분의 64비트 ARM 휴대전화용 |
| 오래된 32비트 ARM 기기 | `armeabi-v7a` | 32비트 ARM 전용 |
| 아키텍처를 모르거나 x86/x86_64 에뮬레이터를 사용 | `universal` | 여러 아키텍처를 포함해 용량이 큼 |

- [최신 GitHub 릴리스](https://github.com/Zer0Qing/Mulin/releases/latest)
- [공식 다운로드 페이지](https://getmulin.com/download/)

업데이트하기 전에 로컬 데이터를 백업한 뒤 기존 앱과 같은 키로 서명된 APK를 설치하세요.

---

## 빠른 시작

1. **모델 연결.** 초기 설정이나 모델 및 제공자 설정에서 서비스를 추가합니다. 필요하면 API 키를 입력하고 연결을 테스트한 뒤 모델 목록을 새로 고칩니다.
2. **홈 화면 선택.** 외관 설정에서 탭 홈이나 서랍 홈을 선택합니다. 자주 쓰는 대화와 어시스턴트, 그룹을 찾을 수 있습니다.
3. **메시지 보내기.** 일반 대화에서 질문하거나 어시스턴트 그룹을 만들거나 지식 베이스로 문서를 가져옵니다.
4. **필요한 도구 켜기.** 기기 조작, 스크립트 실행, 오프라인 전사를 쓸 때 관련 권한을 설정하거나 리소스를 다운로드합니다.

> 앱 설정에서도 사용 안내를 열 수 있습니다.

---

## 기기 데이터와 외부 연결

| | 기기에서 처리하는 내용 | 외부 서비스에 연결하는 경우 |
| --- | --- | --- |
| 대화, 기억, 지식 베이스 | 기본적으로 기기에 저장 | 선택한 모델에 관련 메시지, 문서 발췌, 첨부 파일이 전송될 수 있음 |
| 검색과 파일 | 새 지식 베이스는 오프라인 키워드 검색 지원 | 클라우드 임베딩과 웹 검색은 설정한 서비스 이용 |
| 작업과 백업 | 실행 결과를 확인하고 로컬 백업 내보내기 | 메시지 채널, 페어링 기기, 클라우드 백업은 설정 후 연결 |

---

## 기술 스택 및 모듈

| 영역 | 기술 |
|---|---|
| 언어 / UI | Kotlin · Jetpack Compose · Material 3 |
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

JDK 21, Android SDK Platform 36, 프로젝트에서 지정한 NDK와 CMake가 필요합니다.

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

서명된 배포 빌드는 `keystore.properties`와 버전 설정이 필요합니다.

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## 기여하기

이슈, 플러그인, 번역 기여를 환영합니다. PR을 열기 전에 기여 가이드를 읽고 관련 검사와 테스트를 실행하세요.

- [기여 가이드](CONTRIBUTING.md) · [보안 정책](SECURITY.md) · [플러그인 문서](docs/plugin/)

---

## 후원 및 연락처

Mulin은 개인이 관리하는 무료 오픈 소스 앱입니다. 그룹이나 GitHub 토론에서 사용 경험을 나눌 수 있습니다. 후원은 자율입니다.

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="WeChat Group">
  <a href="https://qm.qq.com/q/1E0hVqxkOs"><img src="art/support/qq-group.jpg" width="180" alt="QQ 그룹 905451314 가입하기"></a>
</p>

<p align="center">
  <a href="https://getmulin.com">공식 웹사이트</a> · <a href="art/support/qq-group.jpg">QQ 그룹 QR 코드</a> · <a href="https://github.com/Zer0Qing/Mulin/discussions">GitHub 토론</a> · <a href="assets/readme/social-preview.png">공유 이미지</a>
</p>

---

## 라이선스

Mulin은 GNU 일반 공중 사용 허가서 버전 3 이상에 따라 배포됩니다. [LICENSE](LICENSE) · [NOTICE](NOTICE)
