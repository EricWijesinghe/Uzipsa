# 8단계 스토어 · 개인정보 준비 체크리스트 / Phase 8 store and compliance checklist

**사장님(DODA)이 App Store Connect 와 Play Console 에서 직접 하는 일**이에요. 개발자는 이 순서대로 빌드와 자료를 준비해 둬요. 제출은 사장님이 정한 날에 해요.
What the owner (DODA) does in App Store Connect and Play Console. The developer has the builds and texts ready; submission happens on the day the owner picks.

대상 앱 / Apps: 팀 앱 `kr.co.uzipsa.team` (iOS, Android) · 상담 앱 `kr.co.uzipsa.console` (iOS, Android) · 관리 앱 `kr.co.uzipsa.admin` (Managed Google Play 비공개). 고객 앱은 이 목록에 없어요 (이미 따로 진행 중).

## 0. 먼저 정할 것 / Decide first

- [ ] 개인정보처리방침 개정안 검토: [../legal/privacy-policy-draft-3.8.ko.md](../legal/privacy-policy-draft-3.8.ko.md). `[DODA 결정]` 칸(통화 기록 보관 기간, 원본 덤프 파기 기한, 050·센트릭스 사업자 상호, 드라이브 사진 보관 위치)을 채우고 **시행일**을 정해요. / Review the policy draft, fill the `[DODA decides]` values and pick the effective date.
- [ ] 시행 7일 전 공지(앱 공지 + 웹사이트). 개발자가 `scripts/build_legal.py` 로 새 방침을 만들어 배포해요. 스토어에는 **새 방침이 게시된 뒤** 제출해요. / Announce 7 days ahead; the developer publishes it; submit only after it is live.
- [ ] 팀 앱 앱 ID: 새 `kr.co.uzipsa.team` 또는 은퇴한 파트너 앱 등록 재사용 ([team-app.md](team-app.md) 4.).

## 1. 공통 준비 / Common

- [ ] Apple Developer(팀 `283BFNU8GR`)와 Play 개발자 계정에 로그인되는지 확인. 계정 소유자·결제 정보는 DODA 명의.
- [ ] 개인정보처리방침 주소 `https://<도메인>/privacy.html`, 계정 삭제 안내 `https://<도메인>/delete-account.html` 이 열리는지 확인.
- [ ] 고객센터 연락처(전화, 이메일)를 콘솔 [설정 → 사업자 정보]에 채워 두기 (스토어 연락처와 같게).

## 2. 데모 서버와 심사 계정 / Demo server and review accounts (개발자가 하고 결과만 전달)

- [ ] 개발자: 실제 서비스와 분리된 **데모 서버**를 띄우고 `api demo load` → `api demo review-accounts` 실행. 실제 서버에서는 이 명령이 멈추고 아무것도 쓰지 않아요.
- [ ] 개발자: 출력된 상담 앱 이메일·비밀번호와 팀 앱 번호·6자리 코드를 사장님에게 **비밀번호 관리자(회사 금고)**로 전달. 문자·메신저·저장소에 적지 않아요.
- [ ] 심사 빌드가 데모 서버 주소로 만들어졌는지 개발자에게 확인 (`EXPO_PUBLIC_API_BASE`).
- [ ] 팀 앱 코드는 14일 뒤 꺼져요. 심사가 길어지면 개발자가 명령을 다시 실행해 새 코드를 받고, 스토어의 심사 메모도 바꿔요.

## 3. App Store Connect (팀 앱, 상담 앱 각각)

- [ ] [앱] → [+] 새 앱: 플랫폼 iOS, 이름(팀: "우집사 팀", 상담: "우집사 상담"), 기본 언어 한국어, 번들 ID 선택, SKU 아무 값.
- [ ] [앱 정보]: 카테고리 **비즈니스**, 연령 등급 설문(모두 "없음" → 4+), 콘텐츠 권한 "제3자 콘텐츠 없음".
- [ ] [앱 개인정보 보호] → 개인정보 처리방침 URL 입력 → [데이터 유형] 에 라벨 입력:
  - 팀 앱: [team-app.md](team-app.md) 1. 표 그대로
  - 상담 앱: [console-desk-privacy.md](console-desk-privacy.md) 1. 표 그대로
  - "사용자에게 연결"은 표의 칸 그대로 (팀 앱의 충돌 데이터만 "아니요", 나머지는 "예"), "추적"은 모두 "아니요". 추적 질문에 "아니요"면 ATT 팝업이 필요 없어요.
- [ ] [버전] 화면: 스크린샷(iPhone 6.9", 데모 계정으로 찍은 것만, [assets.md](assets.md)), 설명·키워드([listing-team-ko.md](listing-team-ko.md)), 지원 URL, 저작권 "© DODA".
- [ ] [앱 심사 정보]: 로그인 필요 체크 → 사용자 이름/비밀번호 칸에 2단계에서 받은 값. 팀 앱은 사용자 이름 = 전화번호, 비밀번호 = 6자리 코드. 메모 칸에 심사 메모 원문 붙여 넣기 (팀: listing-team-ko.md, 상담: console-desk-privacy.md 3.). 연락처는 DODA 담당자.
- [ ] [수출 규정 준수]: "표준 암호화만 사용(HTTPS)" → 면제. (`ITSAppUsesNonExemptEncryption` 이 빌드에 없으면 업로드 때마다 물어봐요.)
- [ ] 빌드 선택(개발자가 EAS 로 올린 것) → [심사에 제출]. 출시 방식은 "수동 출시" 권장.
- [ ] 상담 앱이 "특정 회사 전용 앱"으로 거절되면: [Unlisted 앱 배포 요청](https://developer.apple.com/support/unlisted-app-distribution/) 양식 제출 → 승인 후 링크로만 설치. 팀 앱도 같은 이유로 처음부터 Unlisted 를 요청할 수 있어요.

## 4. Google Play Console (팀 앱, 상담 앱 각각)

- [ ] [앱 만들기]: 이름, 기본 언어 한국어, 앱, 무료, 정책 동의.
- [ ] [앱 콘텐츠] (대시보드의 "앱 설정" 항목 모두):
  - 개인정보처리방침 URL
  - **앱 액세스**: "일부 기능 제한" → 안내 추가: 2단계 계정 + 심사 메모 원문
  - 광고: "광고 없음"
  - 콘텐츠 등급 설문: 카테고리 "유틸리티·생산성·커뮤니케이션 등", 모두 "아니요"
  - 타겟층: 18세 이상
  - **데이터 보안**: 팀 앱 [team-app.md](team-app.md) 1. "Google Play 데이터 보안" 표, 상담 앱 [console-desk-privacy.md](console-desk-privacy.md) 2. 표 그대로 입력
  - 정부 앱 아님, 금융 기능 없음, 건강 앱 아님
  - 사진·동영상 권한 선언(팀 앱만, Play 가 물으면): [play-declarations.md](play-declarations.md) 참고. 팀 앱은 시스템 사진 선택기를 써서 전체 사진 권한을 요청하지 않아요.
- [ ] [기본 스토어 등록정보]: 짧은 설명·자세한 설명([listing-team-ko.md](listing-team-ko.md)), 아이콘 512, 그래픽 이미지 1024x500, 휴대전화 스크린샷 2장 이상.
- [ ] **새 앱 아이콘(2026-12-03 확정, 파랑)**: Play Console 의 앱 아이콘을 [play-store-icon-512.png](play-store-icon-512.png) 로 바꿔요 (고객·팀·상담 앱 모두). App Store 는 빌드 안의 아이콘을 쓰니 따로 올리지 않아요. 휴대폰에 새 아이콘이 보이려면 **새 스토어 빌드**를 올려야 해요 (앱 업데이트만으로는 아이콘이 바뀌지 않아요). / Replace the Play listing icon with play-store-icon-512.png; native apps show the new icon only after a new store build.
- [ ] [테스트 → 내부 테스트]: 개발자가 올린 AAB 확인 → 테스터 목록에 DODA 직원 몇 명 → 설치·로그인 확인.
- [ ] [앱 무결성] → **앱 서명 키 SHA-256** 을 개발자에게 전달 (상담 앱: 콘솔 앱 서명 키, [console-apps.md](console-apps.md) 5.).
- [ ] [프로덕션] 출시 만들기 → 국가: 대한민국 → 검토를 위해 전송. 상담 앱을 공개하고 싶지 않으면 관리 앱처럼 비공개(Managed Google Play) 로 만드는 방법도 있어요 (처음 출시 전에만 정할 수 있어요).
- [ ] 새 개인 개발자 계정이면 프로덕션 전에 "비공개 테스트 12명 14일" 조건이 붙어요. DODA 계정이 조직 계정이면 해당 없음.

## 5. 관리 앱 (Managed Google Play 비공개) / Admin app

- [ ] [console-apps.md](console-apps.md) 4. 순서 그대로 (조직 ID 를 **첫 출시 전에** 추가).
- [ ] Play 가 데이터 보안을 물으면 [console-desk-privacy.md](console-desk-privacy.md) 2. 같은 답.

## 6. 심사 후 / After review

- [ ] 승인되면 "수동 출시"로 공개. 팀장·작업자에게 설치 안내(문자로 스토어 링크).
- [ ] 심사가 끝나면 개발자에게 알려 데모 서버를 끄거나 `api demo clear` 로 심사 계정을 지워요. 실제 서버의 팀 앱 심사 로그인을 썼다면 개발자 콘솔에서 끄기 (`DELETE /v1/admin/setup/team-review`).
- [ ] 거절 사유가 오면 원문을 그대로 개발자에게 전달 (답변 초안은 개발자가 작성).
- [ ] 개인정보 라벨은 앱에 기능이 더해질 때마다 다시 맞춰요 (개발자가 이 문서들의 표를 고치면 스토어에도 다시 입력).

## 7. 참고: 개발자가 미리 해 둔 것 / Done by the developer

- 라벨·데이터 보안 답: [team-app.md](team-app.md) 1., [console-desk-privacy.md](console-desk-privacy.md) 1.–2.
- 심사 계정 명령 `api demo review-accounts` (데모 서버에서만 동작, 실제 서버에서는 거절)
- 개인정보처리방침 개정안 초안 (ko, en)
- 빌드 설정: `apps-expo/apps/team/eas.json`, `apps-expo/apps/console/eas.json` (staff·admin 프로필)
