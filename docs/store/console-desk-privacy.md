# 상담 앱 · 관리 앱 개인정보 라벨과 심사 준비 / Desk app and admin app: privacy labels and review prep

**문서만이에요. 아직 제출하지 않아요.** 앱 구성은 [console-apps.md](console-apps.md), 사장님 할 일은 [phase8-checklist.md](phase8-checklist.md).
Documents only, nothing is submitted. App layout: [console-apps.md](console-apps.md); owner steps: [phase8-checklist.md](phase8-checklist.md).

| 앱 / App | 앱 ID | 스토어 / Store | 이 문서에서 / Here |
|---|---|---|---|
| 상담 앱 / desk app (`APP_VARIANT=staff`) | `kr.co.uzipsa.console` | App Store + Google Play (공개 등록, 로그인 필요 / listed, login wall) | 라벨, 데이터 보안, 심사 계정 / labels, data safety, review account |
| 관리 앱 / admin app (`APP_VARIANT=admin`) | `kr.co.uzipsa.admin` | Managed Google Play 비공개 (DODA 조직만) / private to DODA's organisation | 데이터 보안 답만 (Play 가 물으면) / data safety answers only, if Play asks |

근거: 앱 코드(`apps-expo/apps/console`: 푸시 없음, 외부 분석·광고·오류 SDK 없음, 기기 권한 없음 `permissions: []`, Face ID 는 앱 잠금용으로 기기 안에서만) 와 서버 테이블.
Basis: the app code (no push, no analytics/ads/crash SDK, no device permissions, Face ID only unlocks the app on the device) and the server tables.
추적(광고용 결합)은 **하지 않아요** / **No tracking**.

## 1. Apple App Privacy (상담 앱 / desk app)

수집 = 앱 사용자(직원)에게서 받아 우집사 서버에 저장하는 것. / Collected = taken from the app's user (staff) and stored on the Uzipsa server.

| Apple 분류 / Category | 데이터 / Data | 근거 / Source | 사용자에게 연결 / Linked | 추적 / Tracking | 목적 / Purpose |
|---|---|---|---|---|---|
| Contact Info · Name | 직원 이름 / staff name | `staff.name` | 예 / Yes | 아니요 / No | App Functionality |
| Contact Info · Email Address | 로그인 이메일 / sign-in email | `staff.email` | 예 / Yes | 아니요 / No | App Functionality |
| Identifiers · User ID | 직원 계정 ID / staff account id | `staff.id` | 예 / Yes | 아니요 / No | App Functionality |
| User Content · Customer Support | 고객·팀과의 채팅 답장 / chat replies to customers and crews | `chat_messages` | 예 / Yes | 아니요 / No | App Functionality |
| User Content · Other User Content | 상담 메모, 전화 주문으로 직원이 입력한 고객 정보(이름·전화·주소) / counselor notes, customer details typed in for phone orders | `call_memos`, `bookings`, `users` | 예 / Yes | 아니요 / No | App Functionality |
| Usage Data · Product Interaction | 직원 작업 기록(누가 무엇을 바꿨는지, 보안 감사) / staff action log (security audit) | `audit_log` | 예 / Yes | 아니요 / No | App Functionality |

수집하지 않음 / Not collected: 위치, 연락처(주소록), 사진·동영상, 오디오(통화 녹음은 상담 PC 에만 있고 앱이 다루지 않음), 건강, 금융 정보, 검색 기록, 진단, 광고 데이터.
Location, contacts, photos/videos, audio (call recordings stay on the desk PCs; the app never touches them), health, financial info, browsing/search history, diagnostics, advertising data.

비밀번호와 2단계 인증 값(TOTP 시드, 패스키 공개 키)은 로그인 보안용 자격 정보예요. Apple 분류에 해당하는 항목이 없어 넣지 않아요 (비밀번호는 해시로만 저장).
Passwords and second-factor values are sign-in credentials, not a label category (passwords are stored hashed only).

## 2. Google Play 데이터 보안 / Data safety (상담 앱, 관리 앱 / desk and admin app)

| 질문 / Question | 답 / Answer |
|---|---|
| 데이터를 수집·공유하나요? / Collect or share? | 수집 예, 공유 아니요 / Collect yes, share no |
| 전송 중 암호화 / Encrypted in transit | 예 (HTTPS 만, work 호스트) / Yes (HTTPS only) |
| 삭제 요청 방법 / Deletion | 계정은 회사(관리자)가 만들고 지워요. 앱 안에서 계정을 만들 수 없어요. 퇴사 시 관리자가 콘솔 [직원]에서 비활성·삭제. 직원은 `privacy@` 주소나 관리자에게 요청 / Accounts are created and removed by the company (admin); no account can be made in the app. Staff ask their admin or the privacy e-mail |
| 수집 항목 / Types | 개인 정보(이름, 이메일 주소, 사용자 ID), 메시지(기타 메시지: 채팅 답장), 앱 활동(앱 상호작용: 작업 기록; 기타 사용자 생성 콘텐츠: 상담 메모·전화 주문) / Personal info (name, email, user IDs), Messages (other in-app messages), App activity (app interactions; other user-generated content) |
| 목적 / Purpose | 모두 "앱 기능", 작업 기록은 "사기 방지, 보안 및 규정 준수" 도 / all App functionality; the action log also Fraud prevention, security and compliance |
| 필수·선택 / Required | 모두 필수 (직원 업무 앱) / all required (staff work app) |

계정 삭제 정책: Apple(가이드라인 5.1.1(v))과 Google Play 의 앱 안 계정 삭제 요구는 **앱에서 계정을 만들 수 있는 앱**에 적용돼요. 상담 앱·관리 앱은 계정을 회사가 발급하므로 해당하지 않는다고 심사 메모에 적어요 (아래 3.). Play 의 "계정 삭제 URL" 칸이 필수로 나오면 `https://<도메인>/delete-account.html` 을 넣어요.
Account deletion: the in-app deletion rules apply to apps where users create accounts; these accounts are issued by the company, which the review note says. If Play still asks for a deletion URL, use `https://<domain>/delete-account.html`.

## 3. 심사 계정과 심사 메모 / Review account and notes

심사관은 **데모 설치**(데모 자료만 있는 별도 서버)에 로그인해요. 실제 서비스 서버에는 심사 계정을 만들지 않아요: 상담원은 실제 고객 정보를 보기 때문이에요.
Reviewers sign in to a **demo install** (a separate server holding only the demo kit), never the live server: a counselor sees real customers.

1. 빈 데모 서버에서 / On an empty demo server: `api demo load` → `api demo review-accounts`
2. 출력되는 상담 앱 이메일·비밀번호와 팀 앱 번호·코드를 심사 메모에 붙여 넣어요 (저장소에 적지 않아요). / Paste the printed desk e-mail/password and team phone/code into the review notes (never into the repo).
3. `review-accounts` 는 데모 자료가 있고 실제 고객·예약·결제가 하나도 없을 때만 동작해요. 실제 서비스 서버에서는 아무것도 쓰지 않고 멈춰요. 다시 실행하면 새 비밀번호·코드가 나오고, 팀 앱 코드는 14일 뒤 꺼져요. `api demo clear` 가 상담 계정을 지워요.
   It works only when the demo kit is loaded and no real customer, booking or payment exists; on a live server it stops and writes nothing. Running it again prints new secrets; the team code expires after 14 days; `api demo clear` removes the desk account.
4. 상담 앱 심사 계정은 **상담원**(관리자 아님)이라 직원·설정 화면은 보이지 않아요. 데모 서버의 로그인 정책이 상담원에게 2단계 인증을 요구하면 심사관이 막혀요: 데모 서버는 기본(비밀번호) 정책 그대로 두세요.
   The desk reviewer is a consultant, not an admin. Keep the demo server's sign-in policy at the default (password) for consultants, or the reviewer is stopped at a second-factor set-up.
5. 앱은 빌드 때 정한 서버(`EXPO_PUBLIC_API_BASE`)에 묶여요. 심사용 빌드는 데모 서버 주소로 따로 만들거나, 데모 서버를 실제 work 호스트의 심사 기간 대체로 쓸지 개발자가 정해요 ([phase8-checklist.md](phase8-checklist.md) 2단계).
   The app is tied to the server set at build time; the developer decides whether the review build points at the demo server (checklist step 2).

### 심사 메모 원문 (상담 앱) / Review note text (desk app)

> 우집사 상담 앱은 청소 회사 DODA 의 상담 직원 전용 업무 앱이에요. 계정은 회사가 발급하며 앱에서 가입할 수 없어요. 심사용 상담원 계정: 이메일 `<DESK_EMAIL>`, 비밀번호 `<DESK_PASSWORD>`. 이 계정은 예시 자료만 있는 데모 서버에 연결돼 있어요. 로그인 후 [상담] 목록, 고객 채팅, 예약 화면을 볼 수 있어요. 앱에서 계정을 만들 수 없으므로 앱 안 계정 삭제 기능은 없고, 직원 계정은 회사 관리자가 삭제해요.
>
> Uzipsa Desk is a work app for the counselors of the cleaning company DODA. Accounts are issued by the company; nobody can sign up in the app. Review counselor account: e-mail `<DESK_EMAIL>`, password `<DESK_PASSWORD>`. It is connected to a demo server holding sample data only. After signing in you can open the enquiry list, customer chat and bookings. As accounts cannot be created in the app there is no in-app account deletion; staff accounts are removed by the company's admin.

Apple 은 특정 회사 직원만 쓰는 앱을 공개 등록 대신 **Unlisted 배포**로 안내할 수 있어요. 거절되면 Unlisted 요청서를 내요 (체크리스트 참고).
Apple may steer a single-company staff app to **Unlisted distribution**; if rejected, file the Unlisted request (see the checklist).
