# 만든 것 한눈에 · What is built

우집사(uzipsa.co.kr)에 지금 들어 있는 기능을 분야별로 짧게 적었어요. 3.6~3.11 에서 무엇이 들어왔는지, 무엇이 꺼져 있는지도 적었어요.
An executive summary of Uzipsa by area, what each version 3.6–3.11 added, and what is switched off.

- 한국어: [아래](#한국어) · English: [below](#english)
- 자세한 변경: [../../CHANGELOG.md](../../CHANGELOG.md) · 스위치: [../GO-LIVE.md](../GO-LIVE.md) · 매일 쓰는 법: [우집사-운영-가이드.md](우집사-운영-가이드.md)

---

## 한국어

### 분야별 기능

| 분야 | 들어 있는 것 |
|---|---|
| **고객 앱 (iPhone, Android, 웹 `/app/`)** | 디자인 v1.9 (파란 색, Pretendard 글꼴, 새 우집사 아이콘). 홈(묶음, 추천 서비스, 내 쿠폰함, 배너, 최근 후기, 우집사 소식), 서비스 상세와 예상 금액, 입주·이사·집 전체 청소의 질문 3쪽과 견적, 전국 주소 검색, 희망 날짜·시간 고르기, 상담 채팅, 확정 견적 카드로 결제, 예약 상세(준비물 체크, 방문 요청사항, 취소), 내 예약 달력, 후기, 더보기(쿠폰, 결제 내역과 환불 상세, 주소 관리, 계정, 내 데이터 내려받기, 회원 탈퇴, 약관). 한국어로 열리고 한 번에 영어로 바뀌어요. |
| **상담과 결제** | 모든 예약이 상담으로 시작해요: 상담 요청 → 상담원이 금액·날짜를 정해 결제 요청 → 고객이 48시간 안에 결제 → 예약 확정. 토스페이먼츠(카드, 계좌이체, 간편결제, 가상계좌, 저장한 카드)로 받고 라이브 키가 켜져 있어요. 쿠폰이 전액이면 결제 없이 확정. 금액은 언제나 서버가 정해요. |
| **콘솔 (직원용)** | 상담함, 예약 일정(목록과 결제 완료 달력), 서비스 가격, 배너가 앞에 있고 나머지는 더보기에. 검색·명령 창(Ctrl K). 예약 상세에서 완료 처리, 취소·환불. 고객 상세, 견적 데스크, 재무와 세무(월별 CSV), 활동 기록, 시스템 상태, 오픈소스 라이선스. 한국어/English. |
| **가격과 상품** | 서비스별 예상 가격, 옵션, 견적 질문과 산정식, 판매 스위치, 상품 묶음, 시간대별 수용량, 취소 정책(수수료와 결제 기한), 서비스 아이콘(기본 그림 또는 직접 올리기). 웹사이트 가격 카드도 콘솔에서 정해요. |
| **홍보** | 쿠폰(가입하면, 후기를 남기면, 배너에서 받기, 직접 주기), 배너와 배너 쿠폰, 공지·청소 팁·자주 묻는 질문, 후기, 웹사이트 전후 사진(위치 정보 지움). |
| **웹사이트와 검색** | 첫 화면, 서비스별·지역별 검색 페이지(`/c/…`), 영어 페이지(`/en/`), 사이트맵, 네이버·빙에 바뀐 페이지 알림(IndexNow), 앱 스토어 버튼, 공유 미리보기 그림. |
| **직원과 보안** | 직원 초대(상담원·관리자), 계정 관리(로그인 허용, 계정 삭제, 임시 비밀번호), 비밀번호 재설정(서버 코드, 문자 링크), 2단계 인증·패스키, 유출 비밀번호 확인, 접근 점검, 앱 PIN·지문 잠금, 회사 금고. 비밀번호를 다시 묻는 동작은 모두 활동 기록에 남아요. |
| **사무실과 팀** (꺼져 있음) | 전화 주문, 기재사항 링크와 계약 동의, 고객 문자, 예약금·입금 확인, 홈페이지 상담 신청, 050·키폰 상담 전화와 상담 데스크 앱(Windows), 팀 앱(팀장·팀원 작업, 근무, 사진, 검수 사인, 현장 정산)과 배정 보드. |
| **옛 시스템 옮기기** (꺼져 있음) | 상담 프로그램 → CLEANUS → brain 순서로 미리보기, 사장님 승인, 확정, 되돌리기. 전환 체크리스트, 전환 보고서 승인, 예전 주소 12개월 이동, 비상 정지. 계좌번호는 끝 4자리만 옮겨요. |
| **서버와 운영** | 매일 자동 백업과 외부 백업, 비밀 키 사본, 자동 업데이트(서명 확인, 실패하면 저절로 되돌림), 이전 버전으로 되돌리기, 시스템 상태와 사장님 알림(결제 실패, 문자 실패, 백업, 디스크), 점검 모드. |
| **스토어** | 고객 앱 App Store·Google Play 등록 문구(한국어·영어), 화면 업데이트(OTA) 서명 준비, 팀 앱·상담 데스크 앱 스토어 준비(아직 안 냄). |

### 버전별로 들어온 것

| 버전 | 주요 내용 |
|---|---|
| **3.6** | 로그인 방식·앱 잠금, 계정 관리와 임시 비밀번호, 유출 비밀번호 확인, 회사 금고, 접근 점검과 오래 안 쓴 계정, 자동 채우기, 매일 자동 업데이트, 상담 프로그램 가져오기. CLEANUS 가져오기 준비(태그, 문자, 계좌번호 가림). |
| **3.7** | brain 가져오기, CLEANUS 팀장·계약서·브랜드, 새 고객 웹앱(`/app/`), 바로 결제 쿠폰·포인트, 시스템 전환 체크리스트, 전환 보고서 승인, 예전 주소 이동. |
| **3.8** | 앱 안 기재사항, 예약 진행 상황, 예전 예약번호 찾기, 팀 앱 탭 정리, 가져오기 속도와 안전한 되돌리기, 스토어 심사 준비, 개인정보 처리방침 개정안(초안). |
| **3.9** | 디자인 v1.9 (파란 색, 새 아이콘과 로고, 고객 앱과 콘솔 화면 전체), 토스 심사 변경 되돌리기(상담 먼저, 부터 가격, 견적 서비스 다시 판매), 모든 앱 한국어로 열기와 영어 전환, 서비스 아이콘, 웹사이트 전후 사진, 콘솔에서 정하는 웹사이트 가격 카드, 스토어 문구, 운영 시작 안내(GO-LIVE), 매뉴얼 34~36장. |
| **3.10.0** | 비밀번호 재설정 링크(문자), 정책대로 자동 환불 스위치, 쿠폰 창(주는 때 4가지), 재무 결제 요청 만료와 세무 표, 샘플 데이터 지우기, 로그인 허용·계정 삭제, 예약 화면 디자인. |
| **3.10.1** | 지역별 검색 페이지, 영어 페이지, IndexNow, SEO 안내. 토스 테스트 키 → 라이브 키 저장 고침(지금 라이브로 운영 중). |
| **3.10.2** | 배너에서 쿠폰 받기, 전국 주소(서울 밖 고객도 예약), 하루 안 남은 결제 요청은 가상계좌 막기, 전액 결제 문구, 저장 카드 결제 알림, 화면 업데이트 서명 점검. |
| **3.10.3** | `/app/` 화면이 "Butler Woo" 대신 우집사로, 고객 앱은 언제나 한국어로 열기, 빌드 검사 빠르게. |
| **3.11.0** (준비 중) | 인계 문서(이 폴더), 매뉴얼 보완(주소, 배너 쿠폰, 언어, 라이브 키). 함께 준비 중: 예약금 방식 설정(처음 값 전액), 대표색과 버튼 채움 나누기, 서비스 지역 화면, 운영 서버 상태 확인, 보안 점검. |

### 꺼져 있는 것

새 기능은 꺼진 채로 설치되고 개발자가 [GO-LIVE.md](../GO-LIVE.md) 순서대로 켜요. 서버 스위치 28개가 처음에 모두 **꺼져 있어요** (지금 상태는 개발자 콘솔의 스위치 카드에서 봐요):

- 보안: `staff_mfa`, `account_control`, `breach_check`, `access_review`, `company_vault`, `native_passkeys`, `autofill_links`, `sign_in_choices`
- 사무실: `phone_orders`, `intake_link`, `sms.customer`, `office_money`, `leads`, `call_desk`, `password_link`, `auto_refund`
- 팀: `team_app`, `sms.worker`
- 고객: `customer_web_expo`, `pay_now_discounts`, `booking_timeline`, `app_intake`
- 옛 시스템: `cutover_tools`, `import.counselor`, `import.cleanus`, `import.brain`, `alias_lookup`, `legacy_admin_off`

**켜져 있는** 것: 상담 먼저 받기, 토스페이먼츠(라이브 키), IndexNow.
**아직 없는 것 (V1 밖):** 파트너 앱과 파트너 정산, 상담 데스크 앱 영어, 결제 요청 문자(알림톡 템플릿 승인 필요).

---

## English

### Features by area

| Area | What is there |
|---|---|
| **Customer app (iPhone, Android, web `/app/`)** | Design v1.9 (blue, Pretendard, new Uzipsa icon). Home (groups, recommended, my coupons, banners, recent reviews, news), service pages with estimates, three question pages and an estimate for move-in, move-out and whole-home cleaning, nationwide address search, wished date and time, consultation chat, payment from the quote card, booking detail (checklist, visit notes, cancel), bookings calendar, reviews, More (coupons, payments and refund detail, addresses, account, data export, leave, legal). Opens in Korean, English in one tap. |
| **Consultation and payment** | Every booking starts with a consultation: request → the consultant sends a payment request with price and day → the customer pays within 48 hours → confirmed. Toss Payments (card, transfer, easy pay, virtual account, saved card) on live keys. A coupon covering the price confirms without a charge. The server always sets the amount. |
| **Console (staff)** | Inbox, schedule (list and paid-visit calendar), prices and banners up front, the rest under More. Search/command window (Ctrl K). Booking detail with mark done and cancel/refund. Customers, quote desk, finance and tax (monthly CSV), activity log, system status, open-source licences. Korean/English. |
| **Prices and catalogue** | Estimates, options, quote questions and formula, sale switch, groups, time-slot capacity, cancel policy (fees, pay deadline), service icons (built-in or uploaded), website price cards. |
| **Marketing** | Coupons (on sign-up, after a review, taken from a banner, given directly), banners with banner coupons, notices, tips, FAQ, reviews, website before/after photos (location data removed). |
| **Website and search** | Home, per-service and per-region search pages (`/c/…`), English pages (`/en/`), sitemap, IndexNow pings to Naver and Bing, store buttons, share preview image. |
| **Staff and security** | Invites (consultant, admin), account control (sign-in allowed, delete, temporary password), password reset (server code, SMS link), two-step sign-in and passkeys, breached-password check, access review, app PIN and fingerprint lock, company vault. Every password-confirmed action is logged. |
| **Office and team** (off) | Phone orders, booking details link and contract consent, customer texts, deposits, website leads, 050/keyphone call desk and the Windows desk app, team app (jobs, shifts, photos, inspection signature, daily settle) and the assignment board. |
| **Old system move** (off) | Counselor program → CLEANUS → brain: dry run, owner approval, commit, undo; cutover checklist, report sign-off, 12-month redirects of old addresses, emergency stop. Only the last 4 digits of bank accounts move. |
| **Server and operations** | Daily backup and off-site copy, secret key copy, signed automatic updates with automatic rollback on failure, manual rollback, system status and owner alerts (payment, text, backup, disk), maintenance mode. |
| **Stores** | Customer app store texts (Korean, English), over-the-air update signing ready, team and desk app store preparation (not submitted). |

### By version

| Version | Main items |
|---|---|
| **3.6** | Sign-in choices and app lock, account control and temporary passwords, breached-password check, company vault, access review and stale accounts, autofill, daily automatic update, counselor program import. |
| **3.7** | brain import, CLEANUS leaders, contracts and brands, new customer web app, coupons and points at pay-now, cutover checklist, report sign-off, old-address redirects. |
| **3.8** | Booking details in the app, booking progress, old booking number lookup, team app tabs, faster and safer import undo, store review preparation, privacy policy draft. |
| **3.9** | Design v1.9 everywhere (blue, new icon and logo), Toss review changes rolled back (consultation first, "from" prices, quote services on sale), Korean-first apps with an English switch, service icons, website before/after photos, console-driven price cards, store texts, GO-LIVE guide, manual chapters 34–36. |
| **3.10.0** | SMS password reset link, automatic refund switch, coupon window, finance lapsed requests and tax table, sample data delete, sign-in allowed and account delete, booking screen design. |
| **3.10.1** | Regional search pages, English pages, IndexNow, SEO guide; Toss test → live key save fixed (live now). |
| **3.10.2** | Banner coupons, nationwide addresses, no virtual account with under a day left, full-payment wording, saved-card payment notices, OTA signing checks. |
| **3.10.3** | `/app/` shows 우집사 (not "Butler Woo"), customer app always opens in Korean, faster CI. |
| **3.11.0** (in progress) | Handover documents (this folder) and manual updates (addresses, banner coupons, language, live keys). Being prepared alongside: deposit mode setting (starts at full), brand colour vs button fill, service-area screen, live server checks, security review. |

### Switched off

Every new feature installs off; the developer turns them on in the [GO-LIVE.md](../GO-LIVE.md) order. All 28 server switches start off (the developer console's switch card shows the live state): the list in the Korean part (security, office, team, customer, old-system groups). On: consultation first, Toss Payments on live keys, IndexNow. Not in V1: partner app and partner payouts, English in the desk app, a text when a payment request is sent (needs an approved AlimTalk template).
