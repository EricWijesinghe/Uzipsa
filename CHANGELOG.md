# Changelog

All notable changes to this project are documented here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). Server releases are git tags `vX.Y.Z`
(see [docs/DEPLOY.md](docs/DEPLOY.md#2-releases-and-channels)). Entries up to 1.4.0 were reconstructed
from the release branches; no tags existed for them.

## [Unreleased]

## [3.12.1] - Unreleased

### Changed
- Customer app 3.2.0 for the stores, with live blur and Liquid Glass built in, and new release notes in Korean and English (smoother screens, glass design, text fixes). Phones on 3.1.0 keep getting their screen updates as before.

### Fixed
- Phone apps already installed from the store (3.1.0) take this update safely: they have no live blur or Liquid Glass built in, so their bars, tabs, headers and sheets keep the frosted see-through look instead of failing to open.

## [3.12.0] - Unreleased

### Added
- Flowing motion in every app: screens slide in like iOS with the page behind drifting aside, swipe-back works from anywhere on the screen and follows the finger, and sign-in springs up as a sheet. On the web a tapped service tile or recommended row grows into the service page's picture and shrinks back into it on 뒤로, and other page changes cross-dissolve.
- Customer app: a new tab bar whose pill glides to the chosen tab with a little stretch, icons that fade from outline to filled, and pages that cross-dissolve with a slight shift. Home sections, service tiles and booking rows rise in one after another; tiles, cards and rows give way under the finger and spring back; loading shows softly breathing placeholder rows instead of a spinner.
- Console: the dashboard figures count up when they appear and roll to the new number when the period changes.
- Website: cards blur the background behind them like the apps' glass, cards in a row appear one after another as you scroll, and moving between pages cross-dissolves in browsers that support it.
- Glass on older iPhones (before iOS 26) now blurs what is behind the bars, sheets and dialogs. Android keeps the lighter frosted look, and lists never blur, so scrolling stays smooth.

### Changed
- Customer app glass (`customer_glass`) is now on from the start. Turning the switch off still brings back the flat design v1.9 look.
- Team app glass is now on from the start. 투명 효과 in 내 정보 still turns it off for bright sunlight, and the phone remembers that choice.
- Reduce motion turns every movement into a plain fade, and reduce transparency still shows the solid look.

### Fixed
- On phones in English, counts such as "5 coupons", "1 booking" and "3 stars" now read as words instead of the raw `{n, plural, ...}` text: the apps carry the English and Korean plural rules themselves, since the phone engine has none.
- A list row's label (such as "Coupons" on the More screen) keeps at least 40% of the row and wraps between words; a long value on the right is capped at half the row and ends in an ellipsis. Applies to every list row in the customer, console and team apps.
- A test renders every message in Korean and English (apps and desk app) with sample values and fails if any brace, plural keyword or bare key reaches the screen.
- Customer web app: moving to a new screen no longer freezes for four seconds and then cuts; every screen change (rows, cards, tiles, back) now slides in while the old screen drifts aside, tabs and the 전체/내 쿠폰함 switch cross-dissolve instead of blinking white, and a bottom sheet's dim fades over the whole screen while only the sheet springs up.
- Customer app glass: sheets, dialogs, the tab bar, the upcoming-booking card, the banner and the segment switch are now see-through glass like the reference, and the active tab pill always fits its label.
- Customer app screens: the 진행 상황 and 기재사항 sections keep the 20 px side margin; an unknown booking shows "can't find this booking" with a way back; the payment screen in a browser no longer shows a developer message; window cleaning asks its own questions; a failed chat load keeps the conversation's title; bookings opened from a link show their footer and pay action; 결제 요청 has a 결제하기 button; the progress steps show the right step; English category names, dates, times, review counts and coupon dates read correctly; cancel buttons are red; list rows, sheets, error, loading and empty states line up the same way on every screen; sign-out asks first; the desktop web app keeps a readable column width.
- Console: menu taps change the section in place with a cross-dissolve instead of reloading the whole page; the search palette is glass with no black focus box; tables on a phone scroll sideways instead of wrapping word by word; the call desk, system status, cutover report, coupon table and price matrix no longer show internal codes, Korean in English, "undefined" or the wrong off message.
- Team app: the tab bar is the floating glass bar with the gliding pill, its tabs no longer squeeze into the left half with clipped labels, tab changes cross-dissolve over the page colour instead of flashing grey, a 작업 card grows into the job's detail, back slides away, and the header floats as glass over the scrolling page. A team leader reloading /jobs or /settle stays there, and the bar no longer jumps from four tabs to five.
- Team app screens: chat shows the office's update text instead of "사진", the composer stays at the bottom when chat fails to load, 요청 취소 and 정산 보내기 ask first, 근무 빼기 is gone from a day the worker turned down, the worker's 수락 / 거절 are big buttons, days off show the weekday, the leader's name card no longer says 팀장 twice, 내 정보 offers 다시 시도, the lock screen has a title, a clear PIN button, a way to cancel and a sign-out, the 공동현관 비밀번호 dialog has one close button, the job list and detail show the same status, 추가금 takes digits only and says when a reason is missing, the signature draws one continuous line, and English plurals and wording read naturally. The team app's web and release builds read the server address correctly.
- Console: opening a thread, booking or customer is now a step in the browser's history, so back returns to the list instead of leaving the section; on a phone the detail slides in and slides away, side by side on a wide screen it dissolves in. Signing in dissolves into home instead of cutting to a blank page, and login and first-run carry the house mark.
- Console screens: the team stats table has column headers and scrolls sideways on a phone, the booking search keeps its width with the filters wrapping under it, the finance partner table shows its last column, a photo that cannot load shows a placeholder, team phones show formatted numbers, the phone type and the console's date form, the settings page shows the review phone formatted and drops the "confmKey" jargon, 정산 and 정기 청소 구독 have the right subtitle, and the customer list says "no customers yet" before anything is searched. The web builds always start from a clean bundle.
- A booking that no longer exists says so at once instead of showing placeholders for seconds: the apps stop retrying answers the server meant (not found, no access) and retry only dropped connections and server errors. The console's page header is bar glass like the top bar, and a chat photo shows a picture placeholder until it loads or when it cannot.

## [3.11.6] - Unreleased

### Fixed
- The Korean website pages ask browsers not to auto-translate them (Chrome turned 우집사 into "Butler Woo"); the English site at /en/ stays the place for English readers.

## [3.11.5] - Unreleased

### Security
- Server sign-in tokens: the token library moves to jsonwebtoken 12.0, which brings rsa 0.10.0 (fixes the Marvin timing attack, GHSA-c38w-74pg-36hr / RUSTSEC-2023-0071) and newer elliptic-curve code (crypto-bigint 0.7, curve25519-dalek 5.1). The three accepted advisories for the old versions (RUSTSEC-2023-0071, RUSTSEC-2026-0387, RUSTSEC-2026-0620) are removed from `backend/deny.toml`. An empty HMAC signing key is now refused by the library as well. `THIRD_PARTY_NOTICES.md` and the console's open-source licence list show the new crate versions.
- The old rsa 0.9.10 still appears in `backend/Cargo.lock` only as an entry for sqlx's MySQL driver, which the server never builds (we use PostgreSQL only); the Dependabot alert is closed as not used.
- Expo apps (test tools only): every copy of glob moves to 14.0.7 (GHSA-c6wh-w8c3-cv3g, an `ignore` rule dropped when the folder path has braces), and the old test-exclude 6 that needed glob 7 is replaced by 7.0.2.
- Counselor desk (installer tools only): glob 7 moves to 14.0.7 for the same advisory. The Windows NSIS installer does not run the old tools' glob walk; `pnpm-workspace.yaml` says why.

## [3.11.4] - Unreleased

### Changed
- Website: the phone in the app download section now shows the customer app's home as it looks today (DODA design v1.9: the 전체 / 내 쿠폰함 switch, the blue look), in Korean and in English. Each picture comes as webp with a png for older browsers, both under 40 KB.
- The English home page (`/en/`) gets the same download section in English instead of a plain line of store links: the Download on the App Store and GET IT ON Google Play badges, "Book on the web, no app needed", the scan code on a computer, the phone with the app, and a Welcome coupon ticket. Each badge shows only when the console has that store's link (an https address); with neither, the badges and the scan code are left out. The English ticket on the main website now reads Welcome coupon too.
- The download section's styles moved out of `site.css` into their own file, `download.css`, which both pages load.

## [3.11.3] - Unreleased

### Changed
- Website: the app download section is redesigned. Text and buttons sit on the left, and on the right the customer app's home screen shows on a tilted phone, with the app icon and a floating 첫 예약 쿠폰 ticket over soft glass. On phones the two halves stack.
- The store buttons are now the standard black badges, both the same size: the Apple logo with App Store, and the four-colour Google Play logo with Google Play. Each one shows only when the console has its store link (an https address). The old 곧 출시 placeholders are gone.
- Booking on the web is a white pill with an arrow under the badges (앱 없이 웹에서 바로 예약), instead of the big yellow button.
- On a computer the section also shows a QR code for the website's own address with `?download`, drawn in the browser. A phone that opens that address goes straight to its store when the console has the link, otherwise to the download section.
- The phone and coupon float gently and the badges lift on hover. With reduced motion turned on, nothing moves. The English page uses the English app screenshot and badge text.

## [3.11.2] - Unreleased

### Changed
- Console glass now follows the owner's reference board on the web. The page has a soft cool grey-blue backdrop so the glass has something to show over. The main button is a glossy capsule: a bright band over its top, a darker lower half, light pooling at the bottom, a thick bright rim and a blue glow under it. Other buttons and chips are clear glass with a crisp white rim, a grey-blue line inside it, a light streak at the top and a small rainbow glint at one end. Cards are thick glass slabs: a bevel that is light along the top and left and darker along the bottom and right, a frosted body a little brighter than the page, rainbow only at two corners instead of along the whole border, and a deeper shadow.
- Console 홈: the system strip shows small glass pills whose status dots glow. The quick actions are glass buttons, the first one the page's main button. The period tabs (오늘, 이번 주, 이번 달) are one glass pill whose chosen tab, faintly tinted and lit from inside, slides across. The figure tiles are frosted.
- Glass switches turn green when on, and the knob is a glass bead with a highlight.
- 투명 효과 끄기 and the system's reduce transparency still show the solid look, unchanged. Reduce motion still turns off the hover lift, the press and the sliding tab. The customer app does not change while `customer_glass` is off.

### Fixed
- Console 홈: the server version in the system strip showed 3.0.0 (an internal build number) instead of the running release. It now shows the same version as `/health`, on both servers.
- Console 직원 and 내 계정: the developer's account was tagged 소유자 and 관리자. It now reads only 개발자 · 최고 관리자 (Developer · Super User), taken from the rank the server now sends with the staff list and 내 계정 (`rank`: developer, admin or staff, on both servers). The account's stored role, owner flag and permissions are unchanged, and other accounts keep their labels. A lower rank never sees buttons for the developer's account, even while the console is still loading.

## [3.11.1] - Unreleased

### Added
- 개발자 콘솔 › 유리 미리보기 (`/glass-preview`, developer only): every glass control on one page, laid out like the reference board, for review on the web and on a phone.
- Server switch `customer_glass` (default off): the customer app's buttons and toast in the same glass, without Liquid Glass. Off, the customer app is exactly design v1.9. It is on the developer switch card and in GO-LIVE.md.
- Console 홈: a summary dashboard is the new first menu row and where signing in lands. It shows what waits now (chats waiting for a reply, payment requests sent with the ones due within 24 hours, today's and tomorrow's visits, refund requests for admins, unassigned bookings while the team app is on, failed texts and notices with the place to send them again), today / this week / this month against the same days of the period before (new consultations, payments, sales, refunds, average payment, consultation-to-payment rate, new customers, coupons used) with 14-day bars, the next 7 days of visits by day, the latest reviews with the average rating, shortcuts (new phone order when on, coupons, banners, service prices) and, for admins, a status strip (Toss live or test, Solapi connection and balance, last backup, server version). Every card opens the screen behind it, already filtered. Consultants see the work and the counts; money and the status strip are for admins only. Days are Seoul days.
  - 운영 규칙 → 사업장 → 콘솔 첫 화면 (`console_home`): 홈 대시보드 (default) or 상담함, as DODA's design v1.9 had it; with 상담함 the 홈 row is not listed.
  - Server: `GET /v1/admin/dashboard?view=home` adds the figures in one call, kept 30 seconds per rank; the plain dashboard (the sidebar badge) is unchanged apart from `console_home`. Both servers answer the same. Migration 9880 adds an index on customers' sign-up time (built without locking the table).
  - 예약 일정 opens with a stage (`?stage=`) or a day (`?day=`) from a link.
  - 결제 완료, 매출 and 환불 on 홈 leave out tips (they go to the partner) and payments made with Toss test keys. The refund request row opens the oldest booking waiting for a decision.
- Counselor desk (Windows app): English as a second language. The desk still opens in Korean whatever the Windows language is; 설정 › 프로그램 › 언어 switches it to English (and back) at once, without a restart, and remembers the choice on that PC. The call alert window and the tray icon menu follow the same choice.
  - Every screen text is in one string table with Korean and English side by side; a check fails the desk build when a Korean text has no English, when an English text is left over, or when a text with a value in it is written so it cannot be translated.
  - Server error messages, quote options (신축 입주, 아파트 …), dates and times (11/3, 6m 18s, ₩120,000) also read in English.
  - Kept in Korean on purpose: the greeting and the copied quote text (both go to the customer), the connection log files, and the Windows installer and shortcut names.

### Changed
- Console and team app glass now looks like thick liquid glass: frosted and blurred bodies, a bright light along the top edge and a softer one at the bottom, a thin bright rim with a faint rainbow fringe, layered depth, and a coloured glow under tinted controls (primary buttons glow in the button fill, the success switch green, warning toasts amber). Buttons, switches, tabs, cards, toasts, dialogs, sheets, the header and the side rail all use it. Press shrinks a control to 97 % and dims its light, the pointer lifts it on the web, the switch knob and the tab marker spring across, toasts and dialogs spring in and fade, and a card catches a sweep of light when it gets focus. Everything moves on transform and opacity only.
- Liquid Glass on iOS 26, background blur on the web, and a frosted look with the same lights elsewhere. 투명 효과 끄기 and the phone's reduce transparency show today's solid look; reduce motion turns the springs off. Text on glass keeps AA contrast.
- Clear glass is now see-through at its edges, with a white band behind its label so text keeps AA contrast even over black; the cut edge shows as a white rim with a grey-blue line inside it, the sides bend the backdrop darker, the bottom lip catches the light, and rainbow glints sit on the corners (a conic rainbow ring on the web). Tinted buttons get a glossy top and lighter colour pooling at the bottom. Cards, where text can sit anywhere, stay frosted all over.
- The public website opens in the white theme only, as DODA decided (design v1.9): the dark mode and its button are gone.
- Store listings rewritten so the app is found by more search words (`docs/store/listing-uzipsa-ko.md`, `listing-uzipsa-en.md`). Korean: name `우집사 - 입주청소·이사청소·에어컨청소 홈클리닝` (also the Google Play title), subtitle `에어컨·매트리스·소파·화장실 청소, 방역·소독 상담`, a full 100-character keyword field with no word repeated from the name or subtitle (입주 and 이사 alone so spaced searches match too; no 가사도우미, which promises cooking and laundry), and a description with the main services in its first lines. English (U.S.): `Uzipsa - Home Cleaning Korea`, `Move-in, Aircon, Mattress Pros`, romanized brand spellings in the keywords.
- `docs/store/keywords.md`: every search word, where it is used (App Store, Google Play, website), why, and how to measure it in App Store Connect, Play Console, Search Console and Search Advisor.
- `check_listings.py` accepts an optional Google Play title row (30), and refuses filler keywords (앱, 무료, app, free) and the Toss-era promises in the Uzipsa listings.
- Service pages (`/c/{service}`, `/c/{service}/{region}`, `/en/c/{service}`): each service has a short guide with the phrases people search ('입주청소 가격', '이사청소 비용', '아파트 입주청소', '원룸 청소 업체', '에어컨 청소 비용', '매트리스 청소 업체', '청소대행', '집청소 업체'; 'move-in cleaning', 'aircon cleaning', Korea) and 2-3 real questions with answers, also in the FAQPage data. The Korean text is the same on both servers (`SeoGuide.java`, `seo_guide.rs`; a test checks it). Korean titles read `… 가격·비용 상담 예약`, English ones `… in Korea - price and consultation booking`.
- The home page intro (Korean and English) names price and long searches in two more sentences.


## [3.11.0] - 2026-12-05

### Added
- 운영 규칙 → 결제 방식 (`deposit_mode`): DODA's open rollback item 8 is now one switch. 상담 후 전액 결제 (`full`, the default) is today's behaviour, unchanged. 예약금 먼저, 잔금은 작업 후 (`percent`) makes a consultant's payment request in chat ask for 예약금 비율 (`deposit_percent`, default 10%, 1–100) of the confirmed price, rounded to 100원; the rest is the 잔금. Each request keeps the share it was sent with (migration 9850, additive), so changing the setting never changes a request already sent.
  - After the work (staff completes it, the partner app completes it, or the next-day pass completes a visit with no partner), the customer gets a 잔금 결제 card in the chat (design v1.9 payment card) and the same request as a notice and text message (AlimTalk once a `booking.balance_due` template is approved, plain SMS until then). Paying it adds a 잔금 line to the chat.
  - Coupons apply to the whole price and come off the 잔금 first; only the part larger than the 잔금 lowers the 예약금. Points pay the 잔금 only (a 예약금 checkout with points is refused with a plain message).
  - Cancelling and refunding follow the cancel policy on what was actually paid: before the work that is the 예약금 only.
  - 재무: the summary lists payments by kind (전액 결제, 예약금, 잔금) and the console shows 예약금 and 잔금 tiles once there are any; the ledger export already names each payment's kind. A partner's settlement waits for the 잔금 as older quotes did.
  - Terms 제4조 on the website follows the switch: today's text in `full`, the 예약금 share, the coupon rule and the refund basis in `percent`. Switching to `percent` changes the terms text customers see, so announce it before switching.
- Console 설정 › 사업장 정보 (design x04): the 대표색 (text, links, borders) and the 버튼 채움 (button fill) can now be kept apart, as in DODA's drawing. Leaving 버튼 채움 empty keeps today's behaviour: buttons use the 대표색, so a business that saved only one colour sees no change. The form warns when the 대표색 is hard to read as text on white, or when neither white nor dark text reads on the 버튼 채움, and previews both.
- The customer and console apps paint buttons with the 버튼 채움 when it is set (`fill_color` in `/v1/brand`), else the 대표색 as before. The website does the same through two new page fields, `fill_color` and `fill_label` (`/v1/public/seller-info`); with no 버튼 채움 saved its buttons stay the 대표색 with white text.
- Console 서비스 가격 › 서비스 지역: DODA enters the service areas. Pick a 시·도, then add its 시·군·구 from the nationwide list (one button adds all of 전라남도 or 광주광역시), give each a Korean and an English name, switch it on or off and set the order; one 저장 saves the list. An area is never deleted, only switched off. Staff can read the list, only admins change it (`GET`/`PUT /v1/admin/service-areas`, Java server).
- Each area that is on gets its own search page and sitemap entry (`/c/{service}/jeonnam-naju-si` "나주시 입주청소", `/c/{service}/gwangju-nam-gu` "광주 남구 …"), and the search engines are told at the next IndexNow pass. With no areas the pages keep using the business address's province as before.
- The customer address flow uses the saved areas: an address outside them shows "아직 서비스 지역이 아니에요" and can still be saved for a consultation (no change while no area is saved: every address counts as served). Areas in 강원 and 전북 also cover addresses saved under the old 42/45 codes.
- 예약 일정: a 모든 지역 filter next to 전체 서비스 lists only the bookings in one area (`GET /v1/admin/bookings?area=`); it shows once an area is switched on.
- Migration 9860: an English name for each region (`regions.name_en`), additive.
- Live site check: GitHub opens uzipsa.co.kr every 30 minutes without logging in (`.github/workflows/live-check.yml`, `scripts/ci/live-check.sh`) and checks `/health` and its version, the home page price grid without the old "no extra charge" and "book in one minute" promises, `/app/`, `/en/`, `robots.txt`, a sitemap of at least 10 pages and one `/c/` page from it, and that the TLS certificate is valid for more than 14 days. A failure fails the run and GitHub emails it. Read-only; never runs on pull requests (docs/OPERATIONS.md section 8).
- Handover documents for the owner and DODA, Korean first with English after (`docs/handover/`): `우집사-운영-가이드.md` (the daily work from 상담함 to 결제 요청, 예약 일정 and 완료 처리, refunds, coupons and banners, prices, icons and photos, staff accounts, what every switch does, who to contact when something breaks, rolling back to the previous version, backups), `DODA-할-일.md` (what DODA still owes and why: the Toss webhook and security key, the deposit choice, the 6 design decisions and 33 open design questions, real before/after photos, service areas, the old systems' data and keys, search registration, store review, first reviews) and `what-is-built.md` (every feature by area, what 3.6 to 3.11 added, what is switched off).

### Security

- The team app's sign-in code check (`/v1/team/auth/verify`) counts in the same per-address sign-in budget as the customer and partner code checks, on top of its per-number lockout. The waiting phone's approval check keeps the general budget.
- Service icons, the logo and the brand files are served to anyone without a signed link, so the console now accepts only pictures uploaded by staff for them: a customer's chat photo or a team's completion photo can no longer be made public by pasting its link (`icon_unknown`, `invalid_brand_asset`, `invalid_logo`).

### Changed
- Manual: 12.8 (moving the Toss card to live keys: same-merchant move with test payments still on the gateway, hidden test billing keys cleared, the lock hint, test payments refused at once after the move), new 22.11 (the coupon window and putting a coupon on a banner), new 35.6 to 35.8 (nationwide addresses, taking a coupon from a banner, the language switch), Korean and English.

## [3.10.3] - Unreleased

### Changed
- CI: a pull request or a `master` push runs only the jobs its files can affect (`scripts/ci/changes.sh`): a docs-only change runs the quick checks, a website-only change skips the Java, Android, iOS and install jobs, a Java server change skips the app builds, an app change skips the Java database tests unless the API contract changes, and the macOS iOS build runs only for iOS-relevant files. Tags (releases), manual runs and a new nightly run at 03:00 KST still run every job, so a release checks exactly what it did before. `java-expo.yml` and `e2e.yml` gain the nightly run; `ci.yml`'s weekly run becomes nightly.
- CI: a new push to `master` no longer cancels the running `master` checks (java-expo cancelled them before), so the release gate does not wait for a rerun; only an older run of the same pull request is cancelled.
- CI: Gradle steps rerun up to 3 times when a download fails (Maven Central or the Gradle plugin portal answering 429 or 5xx); a test or compile failure still fails at once.

### Fixed

- The /app/ web app loading screen shows 우집사 again: an English browser translated the Korean page and showed the brand as "Butler Woo". The customer web pages now tell the browser not to translate them; the app has its own English.
- The customer app (phones and /app/) opens in Korean whatever the phone or browser language and shows English only after the user picks it. The "use device setting" choice is gone from 더보기 → 언어, and a phone or browser that had it saved now opens in Korean.

## [3.10.2] - Unreleased

### Added
- Customer app: a banner that hands out a coupon (배너에서 받기) now has a 쿠폰 받기 button, and 내 쿠폰함 on the home screen lists those coupons under 받을 수 있는 쿠폰. A guest signs in first; each customer gets the coupon once (the server's existing claim route), and an already-taken or finished coupon says so.
- Console banner editor (k09a): 이 배너에서 받는 쿠폰 lists the switched-on 배너에서 받기 coupons; picking one links the banner to it, 없음 takes it off. The server now accepts '-' in an in-app banner link, so the link `coupon/<id>` saves (before, the server refused every coupon id because of its dashes).
- `docs/store/ota.md` (Korean and English): installed 3.0.0 apps already carry the update address `https://uzipsa.co.kr/v1/app-updates/manifest` and the signing certificate, so screen updates can reach them without a new store build once the owner enters the three `store` values; the 3.1.0 store build carries the same; what to do if the private key is lost or leaked.

### Changed
- Console 오픈소스 라이선스 (x05): the table is now built from THIRD_PARTY_NOTICES.md every time the console is built (`apps-expo/scripts/licenses-from-notices.mjs`, checked by its test), so the note "목록은 빌드할 때 자동으로 만들어져요" is true.

### Fixed
- Filter chips in the console and the apps: the touch area is a real 44 pt on the web too (the web ignored the old touch margin); the chips look the same.
- The `app-update` workflow (screen updates over the air) names each missing or wrong value of the `store` environment and where it goes (`API_BASE` and `UPDATES_CERT_PEM` as variables, `UPDATES_PRIVATE_KEY` as a secret), refuses plain http, a certificate or key that is not PEM and a private key also saved as a plain variable, and shows the certificate's SHA-256 in the run summary so it can be compared with the one installed apps trust.
- The English 3.1.0 store release notes are 497 characters, under Google Play's 500 (they were 501 and the listing check failed).
- Payment requests: 가상계좌 is refused when less than a day is left to pay (409 `virtual_account_too_late`, "결제 기한이 하루도 남지 않아 가상계좌는 쓸 수 없어요"). A virtual account stays open 24 hours, so a deposit could arrive after the request was cancelled at its deadline, and Toss cannot refund a deposited virtual account without the customer's own account, so the money stayed stuck at Toss. Card, transfer and easy pay are unchanged. Same rule in the Rust build.
- Deposit link: the text and the pay page say 결제 금액 / 결제하기 when the request is paid in full (consult-first), instead of 예약금. A phone order paid in two parts keeps 예약금. `GET /v1/pay-links/{token}` answers `full`.
- Paying a request with a saved card, or confirming one a coupon covers in full, now tells the customer like a Toss window payment does: 결제가 완료됐어요 after a charge, 예약이 확정됐어요 when nothing was charged (push and AlimTalk/SMS). Same in the Rust build.
- Addresses outside Seoul: the customer app's district list showed only Seoul's 25 구, so nobody in 나주시, 광주 or anywhere else could add an address or book. The district now comes from the road-address search (시·도 and 시·군·구, e.g. 전라남도 나주시, 광주광역시 남구) with no list to pick from; the server checks that the road is in that district's 시·도 and names its 시·군·구, and Seoul addresses saved before keep their rules. A search result outside the console's service regions shows "아직 서비스 지역이 아니에요" and still saves, so the customer can ask for a consultation. The console's bookings list and the home feed's "booked in your district" line name any district; a made-up Seoul district code is refused. No database change.

## [3.10.1] - Unreleased

### Added
- Search pages that do not need partners: `/c/{service}` for every active service and `/c/{service}/{region}` for each region in the console's region list (the business address's province when the list is empty, e.g. 광주). Each page has its own title and description with the search words (e.g. "광주 입주청소 가격·상담 예약 | 우집사"), the console's service text, the price as 부터 or 방문 견적, the consultation steps, questions and answers, app links, links to the other services and regions, and structured data (business with its areas, service with the from price, questions). The Seoul partner pages are gone.
- English pages `/en/` and `/en/c/{service}` (home cleaning, apartment cleaning, move-in and move-out cleaning, Uzipsa), each linked to its Korean page both ways (hreflang).
- IndexNow: when services, prices or regions change, the server tells Naver and Bing which pages to read again, at most once an hour, and serves its key file. Setting `seo.indexnow` under 운영 규칙 › 사업장 한도, on by default only for a server with a public https address. Each call is logged.
- docs/SEO.md: why the site was not found, and what the owner does once (Search Console, Search Advisor, sitemap, indexing requests, Naver Smart Place, Google Business Profile), how long it takes, and how the app stores rank.

### Changed
- Home page: title "우집사 - 입주청소·이사청소·아파트 청소, 홈클리닝 상담 예약", a description and steps for the consultation flow (no more "1분 만에 예약"), a visible paragraph with 아파트 청소, 원룸 청소, 입주청소, 이사청소, 거주청소, 에어컨·매트리스·소파 청소, 방역, 청소업체, 홈클리닝, and links to every service page that work without JavaScript.
- sitemap.xml lists every page with its last change and follows services and regions at once; the app manifests and the business description in the page data no longer say "1분".
- The search pages close their head once (they had a stray second `</head>`).

### Fixed
- 결제 연결 (토스페이먼츠): the owner can move the card from test keys to live keys of the same merchant. Only payments made in the new keys' mode are compared (a live key cannot see test payments), so the move goes through with test payments still on the gateway; another merchant's keys, and live keys back to test keys while money is on the gateway, are still refused. Each payment now records whether test or live keys made it (`payments.provider_mode`, migration 9970, additive; filled before the saved keys change mode).
- 결제 연결: automatic-payment (billing) keys saved earlier with test keys, which the console does not show, no longer block the save with "테스트 키와 라이브 키를 섞을 수 없어요": a save that moves the card to the other mode clears them, and the console sends the clear itself.
- A test payment looked up or refunded after the move to live keys is refused at once with "테스트 결제라 실제 환불이 없어요" instead of failing at Toss on every retry; a queued refund of one goes to staff review.
- 결제 연결 card: while the card is locked, typing shows "잠금을 먼저 풀어 주세요 (비밀번호 확인)" next to Save; a refused save keeps its reason on the card (not only a toast); a successful save shows the new mode (실거래) at once.

## [3.10.0] - Unreleased

### Added
- 비밀번호 재설정 (k01a): **비밀번호를 잊었어요** on the console sign-in now opens a page that takes the staff account's email and sends a reset link that works once, for 30 minutes. The server has no mail sending, so the link goes by SMS to the phone on the account. The answer is the same whether the email has an account or not, one account gets at most one link a minute and five a day, and setting the new password signs the account out everywhere. The owner keeps the server-code reset, and **인증번호가 있어요** still leads to the code page. Switch `password_link`, off until turned on.
- 정책대로 자동 환불 (k08d) on 서비스 가격 › 취소 정책. Off (the start), a customer's cancel in the app cancels the booking and the policy refund waits as one refund request for an admin. On, the refund goes out at once as before. Switch `auto_refund`; admins set it on the tab, the developer on the switch card.
- 쿠폰 (x07, x07a): the coupon list with 할인 · 주는 때 · 기한 · 쓴 수 / 준 수, and 새 쿠폰 or a row opens the coupon window. A coupon is given 가입하면 (when sign-up completes), 후기를 남기면 (after the customer's review), 배너에서 받기 (the customer takes it; the server route is ready, the customer app does not offer it yet) or 직접 주기 (to phones or all customers). Each customer gets a coupon once, and a coupon that is off gives nothing. The 기한 is a day or a number of days from the giving.
- 재무 (x03) shows 결제 요청 만료: payment requests that lapsed unpaid in the period.
- 재무 › 세무 (x03a): the last twelve months with 과세 매출 (부가세 포함), 공급가액, 부가세 추정 (a tenth of the supply value), card and transfer amounts, 환불 and 현금영수증, read only, and 엑셀 받기 per month (CSV, after the password). The VAT, withholding and tax-invoice tools stay below it.
- 샘플 데이터 지우기 (k08e) in 서비스 가격 › 고급 설정 for admins: it shows how many sample bookings and customers there are and, after a confirm and the password, deletes only what the sample load made. It is written to the audit log.
- 계정 관리 (x02b): 로그인 허용 (off signs the account out at once) and 계정 삭제. A deleted account is switched off for good, its email and phone are free for a new account, it leaves the staff list, and its records stay. Never the owner or oneself; an admin account is the developer's.

### Changed
- Customer app, design v1.9 for the request steps: 주소 추가 / 주소 수정 are one column of fields (주소 opens the address search, 상세 주소, 평수 with its unit, and a name chip 집 · 회사 · 부모님 댁 · 기타; the district comes from the address, its chips show only when it cannot be told); 희망 날짜·시간 shows the service time, the wished day and hour with 변경, and picks them in a calendar sheet (from tomorrow) and an hour sheet (open hours under 오전 / 오후, the latest start for the service's length); 상담 요청 접수 lists 희망 일시 between two lines; 예약 상세 before payment (상담 중) shows 희망 day and hour, two plain lines in place of the box, two steps (예약 확정, 서비스 완료), a 준비물 체크 with the count, the address with its size and a 방문 요청사항 row, with 요청 취소 and 상담 열기 at the bottom. 요청 취소 asks once and cancels at once (nothing was paid), then opens 내 예약.
- 방문 요청사항 is its own screen from 예약 상세: one text up to 500 characters (the server now takes 500) with chips that add a ready sentence. The old separate parking line is shown in that text.

## [3.9.0] - Unreleased

### Added
- 운영 시작 안내 (`docs/GO-LIVE.md`, Korean and English): the safe order to turn every switch on, and for each one what it changes, what must be ready (self-tests, DODA data, store builds), how to turn it back off and the risks, with the import and cutover sequence counselor program → CLEANUS → brain. A check in the build fails when a switch is missing from it or from the developer console's switch card.
- Manual book chapters 34 (importing the old systems and switching over), 35 (what is new in the customer app and web) and 36 (the team app), in Korean and English, as a new part 10 of the book. The English book now also has account control, access review, autofill, sign-in choices and app lock, temporary passwords, the breach check and the company vault, as the Korean book does; chapter 26 covers the daily automatic update.
- Service icons in the console: the new service window, the service price window and the service group window have an Icon field. Pick one of the pictures the customer apps already carry, or upload your own (PNG or WebP, square, at least 192×192, up to 512 KB; SVG and JPG photos are refused, and the server checks the file again). A small tile shows how it will look on the customer home. Admins and above only; every change is in the audit log.
- The chosen icon shows in the customer app (home tiles, service lists, Recommended, the service screen), its web version, the older web app at /app/ and the website's service cards. A service without one keeps its usual picture. An uploaded icon is served on a public link with a new name per upload, so a change shows at once.
- Website before/after photos: the "차이를 직접 밀어서 확인하세요" slider now shows real photos of one home, dusty and clean, with the same drag left and right (also by arrow keys and touch), photo alt texts and a caption. An admin uploads the pairs under 배너 in the console (JPEG, PNG or WebP, 3 MB each at most, same shape); the server checks each photo by its contents, removes location (GPS) and camera data, and records every upload, change and delete in the audit log. Several pairs switched on rotate per visit; with none, the drawn example stays. Manual 22.10 (Korean and English) says how, and to use only real DODA job photos with the customer's consent and no faces or addresses visible.
- Store texts for the live 우집사 customer app (`docs/store/listing-uzipsa-ko.md`, `listing-uzipsa-en.md`): app name, subtitle, keywords, promotional text, descriptions and release notes for App Store Connect and Google Play that describe the consultation flow (상담 신청 → 금액·날짜 안내 → 결제) and every service, an English (U.S.) version so English searches such as "cleaning" can find the app, and `docs/store/aso-checklist.md`: why a new app ranks low at first and what DODA does next (paste the texts, add English, ask early customers for ratings, Apple Search Ads for the brand name, Play listing experiments).

### Changed
- New look from DODA's design handoff v1.9 (2026-12-03), first part: the customer app and the console now use the logo blue instead of teal. Buttons and selected controls are #2F6BE3 with white text, links and emphasis #1F4FD1, selected rows and chips light blue, the 결제 요청 pill blue, and error and cancel text #B42318. Every service and menu picture is the blue version (same 294 files and names), and the app icon, Android icon background (#3575E8) and launch logo are the new 우집사 ones in the customer app and the console. Text in both apps uses the design's font (a Pretendard subset, loaded before the first screen; if it cannot load, the phone's font stands in). Shared pieces follow the design sizes: 1 pt borders on secondary buttons and chips, a light blue selected row, a larger amount on the payment card, dialog title 17 and text 13, console cards with radius 20, table rows 52 tall, a grey off-switch, and messages at the bottom that go after 2.5 seconds. After the update the owner must set 설정 › 사업장 정보 › 대표 색상 to #2F6BE3, or buttons stay teal.
- New look from DODA's design v1.9, customer chat, payment and bookings (c14-c26): the chat room has the team's avatar and name with the reply hours, a 예약 보기 button, the day with 상담이 접수됐어요 in one grey pill, ready answers above a round composer, the 상담 요청 card without the blue band (희망 일정 · 유형 · 예상 금액), and the 확정 견적 card with the 48-hour line; after payment its button is a grey ✓ 결제 완료, and a cancelled or replaced card has a grey border, a faint amount and 취소된 요청이에요. 새 상담 opens an empty 일반 문의 chat with a greeting (it is listed once it has a message), and a cancel reads 예약이 취소됐어요 instead of the status name. The coupon sheet shows each coupon's end day and a check on the chosen one, and the amount check has a line above 결제 금액. 예약 상세 after payment shows the service picture, the visit hours and duration, two steps, a 준비물 체크 list, the address, amount and visit notes on lines, the emergency numbers and the customer centre, and 예약 취소 · 상담 열기 at the bottom; a paid cancel asks in a dialog with 결제 금액, 취소 수수료 and 환불 금액 (and says the coupon comes back), then opens 내 예약. A finished visit asks for the review on one line with a star; a cancelled booking shows the reason from the chat and 다시 신청하기. 내 예약 shows the month with dots on paid days only, today in bold blue, the picked day's visits and 다가오는 예약 with 희망 until payment; a payment request opens its chat. Home ends with 최근 후기 (average, count, this month's homes), three promises and 소식, and the new 후기 screen lists every review by service. The public review lists now include each review's service (`service_code`).
- Website price cards (필요한 청소만, 투명한 가격으로) now come fully from the console: which services show, their order, card name and description in Korean and English, icon (a bundled icon or an uploaded picture) and every price. The server writes the same cards with their prices (부터, or 방문 견적 for the on-site estimate services) into the page itself, so visitors without JavaScript and search robots see them too, and a save in the console shows on the site at once (at most a minute). The card name and description fields are in the console's service price dialog; the eight launch services keep their current texts, now stored with the service instead of in a website file.
- Toss review changes rolled back on DODA's request (the version before is kept as tag `toss-review-2026-12-03`):
  - Prices read "부터" again (website cards, `{price}~` in the apps) and the on-site estimate services show 방문 견적; the search pages (`/c/`) show the price range again, have pages for 입주·이사·집 전체 청소 again, and the site text says "욕실부터 이사 청소까지" again.
  - 입주청소, 이사청소 and 집 전체 청소 are listed in the apps, on the website and on the search pages again (whether they are on sale is still the 서비스 가격 switch in the console).
  - The website FAQ has the move-in quote question again, terms 제4조 says quote services are confirmed with a deposit and the balance is paid after the work, a same-day cancel is checked by 상담팀 again, and the consult page is 상담 신청 again with its estimate line and is searchable again. The seeded move-in FAQ says 견적 again (migration 9927, only where the text was not edited).
  - "결제 후 추가 금액이 발생하지 않습니다." is removed everywhere (website, pay pages, search pages, both customer apps).
  - 결제하기 is the sky-blue full-width button at the bottom of the design again: the dark pinned pay bar and its note are gone from the website pay pages, the customer web app and the phone app.
  - Every booking starts with a consultation again: the consult-first switch is on by default again, and migration 9926 removes the "off" that 3.4.1 stored, so options and the consultant's payment request come before payment. The owner can still turn it off in the console; pay at booking then works as before.
  - Help and guest texts say 상담 again (상담으로 문의하기, 상담팀에 문의하기, chat tab 상담, 첫 청소 견적 보기, the guest steps).
- Every app opens in Korean whatever the phone or browser language is, and switches to English in one tap: the customer app (더보기 → 언어, 한국어 / English), the console (the 한국어 / English row at the bottom of the menu; phone builds now remember it too), the team app (내 정보 → 언어), the website (header picker, remembered in the browser) and the previous customer web app at /app/ (더보기 → 언어; a fresh install no longer follows an English phone). The switch applies at once and is remembered on the device. Text messages, notifications and the sign-in code SMS stay in Korean, whichever language the app shows. The build now fails when a Korean line in the app copy or on the website has no English. The counselor desk (Windows) stays Korean only for now.
- New look from DODA's design handoff v1.9 (2026-12-03), first part: the customer app and the console now use the logo blue instead of teal. Buttons and selected controls are #2F6BE3 with white text, links and emphasis #1F4FD1, selected rows and chips light blue, the 결제 요청 pill blue, and error and cancel text #B42318. Every service and menu picture is the blue version (same 294 files and names), and the app icon, Android icon background (#3575E8) and launch logo are the new 우집사 ones in the customer app and the console. Text in both apps uses the design's font (a Pretendard subset, loaded before the first screen; if it cannot load, the phone's font stands in). Shared pieces follow the design sizes: 1 pt borders on secondary buttons and chips, a light blue selected row, a larger amount on the payment card, dialog title 17 and text 13, console cards with radius 20, table rows 52 tall, a grey off-switch, and messages at the bottom that go after 2.5 seconds. After the update the owner must set 설정 › 사업장 정보 › 대표 색상 to #2F6BE3, or buttons stay teal.
- Customer app 더보기 screens follow DODA's design v1.9 (m01–m09): the menu shows the name and phone, a picture in front of each row, and three groups (쿠폰 · 결제 내역 · 주소 관리 · 계정정보, 공지사항 · 자주 묻는 질문 · 서비스 범위, 약관·개인정보 처리방침 · 버전 정보); the theme menu, 청소 팁 and 문의하기 rows are gone (tips are under 공지사항, questions go to the 상담 tab), and 사업자 정보 stays. A payment row opens 결제 상세 (amounts, method, time, order number, link to the booking) or, for a cancelled booking, 환불 상세 (paid, fee, refund, refund time). Deleting an address asks first ("이 주소를 지울까요?", red 삭제) and says "주소를 지웠어요"; the last address has no 삭제. 내 데이터 내려받기 lists what the file holds and hands it over with one button. 회원 탈퇴 is its own page: what leaving means, a check box that turns the button on, then "정말 탈퇴할까요?". 공지사항 opens 우집사 소식 (notices and tips in one list with 전체 · 공지 · 청소 팁 chips, text opens in place), and 약관·개인정보 처리방침 lists 서비스 이용약관, 개인정보 처리방침, 마케팅 정보 수신 안내 and 오픈소스 라이선스, each read inside the app from the console's legal texts (slugs terms, privacy, marketing, licenses). The picked chip on 서비스 범위 is light blue instead of black.
- Console from DODA's design v1.9, sign-in to 예약 일정 (k00a–k05a): the side menu is 상담함 · 예약 일정 · 서비스 가격 · 배너 with everything else under 더보기 (배정 and 현장 정산 now there too, still hidden while the team app is off; the developer's screens at the end of 더보기), a 검색 · 명령 row on top, and page titles with their hint on one line. New 검색 · 명령 window (the row or Ctrl K): finds bookings by number, name, phone or address and menus by name, ↑↓ and Enter open the row. 상담함: the list shows service, name and phone, the last message as a sentence (a new request reads 상담이 접수됐어요), time and unread count; threads without a service are 일반 문의 with the speech-bubble picture; the empty side says 상담을 고르세요 in two lines. The booking summary is a band above the chat: 희망 일시 and 예상 금액 until a payment request is sent, then the visit and the price with 결제 요청 · day · price · hours left; 결제 요청 보내기 is the one filled button (with its picture), 금액·날짜 바꿔 다시 보내기 and 보내기 are outlined, 예약 열기 sits beside it. Replies now go with Ctrl+Enter (Enter starts a new line), as the box says. The 결제 요청 window: a line saying the card goes to the chat and the hours to pay, customer answers and the calculated estimate for question services only, day and hour side by side (the hour as a list under its field), 최종 금액 with the coupon note, and a refusal such as a full time slot shown inside the window. 예약 일정: the list is 460 wide on the left with search and 전체 서비스 on one line, which opens the service list under it (a picked service shows as a chip with ✕), 지난 예약 포함 and the status filters as chips, grey day bands, each row with its service picture, district, 희망 time and 예상 price before a payment request, and the paid-visit calendar on the right with a note on what it counts.
- Console screens of DODA's design v1.9, prices, banners and the 더보기 screens: 서비스 가격 has underline tabs, the prices as a table (pricing type, estimate, duration and a 판매 switch per row), a price dialog with option rows or the seven questions, 새 상품 with home group, pricing type and preparation (made switched off), 상품 묶음 as a table, capacity by morning/afternoon/evening, the drawn cancel table with the payment deadline, and 고급 설정 in place of the tabs. 배너 numbers banners as 홈 배너 n / total and fades switched-off ones as 꺼 둠, with the drawn edit and delete dialogs. 예약 상세 is one block under hairlines with 완료 처리 asked once more and 취소 · 환불 prefilled from the cancel policy. 고객 opens a customer detail with their bookings; 직원 초대 picks the role with what it sees; 견적 데스크 is a read-only table of answer-priced requests that opens their chat; 쿠폰 · 콘텐츠 and 재무 have underline tabs, posts are a table with a 보임 switch.
- Design check of every screen against DODA's design v1.9, the remaining differences: in the customer app the sign-in code step reads 인증번호를 입력해 주세요 with 남은 시간 counting the code's three minutes beside 다시 받기; 주소 선택 is headed 방문할 주소를 골라 주세요 with each address on a thin-lined row (name, address and size, 수정, a round choice) and an outlined 주소 추가; 준비물 안내 shows the tools as outlined chips and the 예상 금액 beside 다음; the review sheet asks 청소는 어떠셨나요? with the rule line under it, larger stars, a 0 / 1000 count and an outlined 사진 추가 with 최대 5장. In the console the sign-in page has the line 직원 계정으로 로그인하세요., labelled fields and one 비밀번호를 잊었어요 (the code page links on to the owner's server-code reset); 직원 shows roles as faint text instead of coloured pills; 재무 shows the twelve drawn figures (총결제액 to the card, easy-pay and virtual-account totals) with 부가세는 추정치예요, while the payout trend and the partner table wait for the team app; the side menu ends with 오픈소스 라이선스, a page listing the main open-source parts. The unused pastel service tints are gone from the shared colours.
- Console and team app accessibility: the selected menu item in the console and the inactive tab names in the team app are now dark enough to read on every background (WCAG AA), the console's 더보기 heading is easier to tap (44 pt, same look) and so are the filter chips in the phone apps (the web console does not widen them), the console shows a focus ring when moved through with the keyboard, and the setup progress bar no longer slides when the device asks for reduced motion. Screen tests now fail when a button has no role, no label, a label left as an untranslated copy key, or a stated size under 44 pt.
- New 우집사 app icon and logo from DODA (blue, approved 2026-12-03) in the customer, team and consultation apps, the Android icon background (#3575E8), the white iPhone launch screen with the blue wordmark, the website tab icon, home-screen icons and header mark, the web apps' icons, the customer web app's loading screen, the link preview picture shown when the website is shared (KakaoTalk and others), and the Play Store icon file (docs/store). Phones show the new icon after the next store build; the old teal icon and the website's house mark are gone from the builds.
- New look from DODA's design v1.9 for the customer app's first screens (c01–c07): home has 전체 / 내 쿠폰함 (the coupon list, or a sign-in prompt for a guest, opens in place), plain group icons, every 추천 서비스 pick, the open booking as a card with 상담 열기, banners on light grey and 우집사 소식 with the latest notice and cleaning tip. 내 예약 for a guest shows the five Version 1 steps. Sign-in asks the number with 모두 동의 and no longer asks the overseas transfer consent (still in 동의 관리 for app alerts). Service lists show every service with its 예상 price, question services included. A service page shows the picture beside the title, 예상 금액 and time between thin lines, what is included and 알아 두세요; option services pick with round choices or + − with the estimate in a bottom bar. 입주, 이사 and 집 전체 청소 open three question pages (no building question) and an estimate page with the answers and 답 바꾸기 before 상담 신청.

### Fixed
- The developer console's switch card now lists 예약금 · 입금 (`office_money`) and 계정 관리 (`account_control`); before, neither could be turned on from the console.
- 운영 규칙 has a 시스템 전환 tab again, so the developer can switch a switched-over system off as the emergency stop from the console; turning one on still works only from the cutover checklist.
- Turning on the company vault before its self-test now says to do the vault test (create, show, rotate keys) instead of the temporary-password one.
- Manual: the team app's 공용 계정 is under 더보기 (it said 내 정보), and the unused-accounts setting is under 서버·알림 기준.
- A balance paid partly with points in the app now earns completion points on the money paid only, not on the points used, the same as every other completed booking.
- A consultant cancelling a booking a coupon paid in full (nothing to refund) now gives the coupon back to the customer, as an admin's cancel does. A cancel with a refund of 0 still keeps the coupon used.
- Pictures used by services and service groups are no longer removed by the nightly clean-up of unused uploads.
- The chosen icon also shows on the service screen's option tiles and Recommended rows of the older web app at /app/, and on the price option rows of the customer app; the website shows a picked built-in picture when it has that picture.
- The website's App Store and Google Play buttons stayed on 곧 출시 and the app's update screen had no store to open, because the store links were never set. The server now fills both links (id6838343157 and kr.co.uzipsa.customer) when they are empty; links the developer already set are kept.
- The store listing check now also refuses an iOS keyword that repeats a word of the app name or subtitle, or another keyword (Apple already searches those, so it wastes room), and release notes longer than Google Play's 500 characters.

### Tests
- Whole-flow checks on a live server: a phone order from the desk through the booking details link, the deposit, the team leader's day (start, photos, inspection signature, done), the daily settle and the admin's confirmation into the payout list; a payment request paid now with a coupon and points, cancelled by the customer (card, points and coupon back) and by the desk (the refund waits for a second person); and an import that cannot be taken back once its old system is switched over.

## [3.8.0] - Unreleased

### Added
- Booking details in the app (switch `app_intake`, off; the booking details link switch must be on too): a signed-in customer whose office sent a booking details link sees the same form and contract consent on the app's booking screen (phone and web), with the same checks, the same privacy notice and the same consent record. Once a team is assigned the form only reads; a stopped or expired link shows nothing.
- Booking progress in the app (switch `booking_timeline`, off): the booking screen lists team assigned, on the way, arrived, cleaning started, inspection and done with their times, and the before and after photos of the completion report. No amounts, team names or messages are shown.
- Find an old booking (switch `alias_lookup`, off): a signed-in customer enters a booking number from the old CLEANUS or order system and the account's mobile number and sees that booking's day, address and new number. Only a booking on the customer's own account is found; every wrong pair gets the same "no booking matches" answer, five tries a minute.
- The developer console lists the three new switches.
- Store preparation for the team app and the desk app (nothing submitted): privacy labels and Play data safety answers (`docs/store/console-desk-privacy.md`, `docs/store/team-app.md`), the owner's step-by-step list for App Store Connect and Play Console (`docs/store/phase8-checklist.md`), review notes, and the iOS privacy manifest in both apps' build settings.
- Privacy policy update draft for DODA's review, Korean and English (`docs/legal/privacy-policy-draft-3.8.*.md`): team app (phones, device binding, photos, signatures), call desk (call logs, recording file names, 050 numbers), company vault, the move from CLEANUS, brain and the counselor program (sources, retention, deletion of the old dumps) and the breached-password check (only 5 characters of a hash leave the server). Effective date left blank; the live policy is unchanged.
- `api demo review-accounts`: on a demo install only (demo kit loaded, no real customer, booking or payment) it makes the store reviewers' sign-ins, a desk-app counselor with a fresh password and the team app's demo crew with a fresh 6-digit code (14 days). On a live install it stops and writes nothing; `api demo clear` removes the desk account and turns off the team review login it made (a review login the developer set on another number stays).

### Changed
- Committing an import of the old systems (orders, CLEANUS, the counselor program) needs far fewer database round trips: the undo record and the list of what came from where are written a thousand rows at a time instead of one statement per row, the size steps of a price row in one go, and existing customers are looked up once for the whole import. The result and the undo are exactly the same as before.
- The import check reads the staged rows page by page, so a large import needs less server memory.
- The server's memory is sized from the container's memory limit: the same 208 MiB under the standard 512 MB limit, and more when the limit is raised, without changing any setting.
- Stopping the server (`docker stop`, an update or a restart) gives it 45 seconds to finish open requests and the running job pass instead of 10, and a stop that comes during start-up also ends cleanly with exit code 0. The install test now checks that exit code.
- Team app: the bottom bar keeps at most five tabs. Team leaders see 작업, 근무, 채팅, 더보기 and 내 정보; workers see 근무, 채팅, 더보기 and 내 정보. 정산 (leaders only), 통계 and 공지 moved under 더보기. A worker who opens a leader's page by its address lands back on the first tab.
- Team app: 공용 계정 moved from 내 정보 to a 더보기 row, shown only to team leaders and pool workers and only while the company vault switch is on (the server answers off or not allowed, and the row stays away). With nothing shared, the page says so.
- Console: 팀 앱 기기 and 작업자 have their own menu icons (a phone and a person) instead of sharing them with 직원 and 파트너.

### Removed
- The unused 소유자 지정 strings (oaClaim, oaClaimTitle, oaClaimBody, oaClaimDone) from the app copy; nobody can claim the developer role from a screen.

### Fixed
- Undoing an import no longer throws away the office's work: it is refused when a booking from that import has been changed in Uzipsa since (`import_revert_edited`), or when the office has added something to a booking the import created, such as a note, a deposit link, a refund request or field photos (`import_revert_in_use`). The office's change stays; undo it first if the import really must go.
- Undoing an import is refused once that old system has been switched over (`import_revert_after_cutover`): Uzipsa is then its only live copy. Turning the cutover switch off again allows it.
- A CLEANUS dry run without the CLEANUS key, or with a key that opens no customer phone, can no longer be approved (`cleanus_key_missing_or_wrong`). Before, such a run imported no order at all yet looked balanced, and marked the orders an earlier run brought in as gone.
- Table names read from an old system's dump are quoted safely before they are counted.

## [3.7.0] - Unreleased

### Added
- 오더 관리 시스템(brain) 자료 가져오기 (switch `import.brain`, off until the developer turns it on): the old order system's orders come in as phone bookings with their old order numbers, following one fixed table for every combination of its ticks (deleted, settled, 잔금 paid, leader set, form filled, 예약금 paid). A deleted order that was already settled or paid is not guessed: the check report stops until DODA decides.
- The old price table comes over: one price row per region and cleaning type, priced at the smallest size band, with each band as a size step and its exact multiplier, and the estimate options as add-ons. Bands with a gap or an overlap stop the check report.
- Worker wallets become a read-only closing list (balance, what the history adds up to, open and refused withdrawals). Nothing is paid out from it; the office settles every balance in the old system before the switch goes on.
- Job photos stay in Google Drive: each BEFORE/AFTER photo is listed on its booking for 3 years after the visit, then the list entry is removed automatically.
- CLEANUS 자료 가져오기 (switch `import.cleanus`, off until the developer turns it on): an approved CLEANUS import can now be committed only with this switch on; dry runs and reverts work while it is off.
- CLEANUS team leaders come across as team leaders in Uzipsa with their CLEANUS member id kept as an alias. No password is copied: they sign in to the team app with a code sent to their phone. Office members (owner, managers, staff) are listed in the report to be invited to the console by hand; a leader whose phone already belongs to a partner is left out and flagged.
- Each imported booking now carries its brand (from the CLEANUS 브랜드 tag), its contract and its assigned team leader. CLEANUS contracts come across as contracts.
- Inspection signs and contract files are listed with their place in CLEANUS's file storage; the files themselves are copied once DODA gives read access. The report says how many wait for that.
- Subcontracted orders still open at the freeze stay in CLEANUS until they are done and are counted apart in the report.
- A team leader brought over earlier who has since left CLEANUS (or is no longer a leader there) is suspended by the next CLEANUS import, and an import never lifts a suspension the office set in Uzipsa.
- 새 고객 웹앱 (switch `customer_web_expo`, off until the developer turns it on): the web server now also carries the new customer web app (Expo, served under `/app/`). With the switch off `/app/` stays today's Flutter web app, unchanged. The developer first presses `새 고객 웹앱 확인` in 개발자 설정 (the server opens the new app's first page and health page inside the web server); only a check passed within 24 hours lets the switch go on. Turning it off brings the old web app back with the next request; a server that cannot answer which app to show (an older server) also gets the old web app. Payments go through the same Toss payment page in both (client key only in the browser, confirmed by the server).
- 바로 결제 쿠폰·포인트 (switch `pay_now_discounts`, off until the developer turns it on): in the phone app's pay-now step the customer picks a coupon (or none) and can use points up to the programme's limit, always leaving at least 1 won for the card. Every amount shown comes from the server's price, the checkout must match the price shown (otherwise 가격이 바뀌었어요 and no payment page opens), and Toss charges the final amount. A coupon that covers the whole price confirms the booking without a payment method. Off, the step pays the full price as before.
- 시스템 전환 (developer console): one checklist for each old system (counselor program, CLEANUS, brain). Tick that the switch-over was announced, tick that new entries in the old system have stopped, run the final import, have the owner approve its report, then switch over. The switch-over button refuses until the final import is newer than the "entries stopped" tick and the owner approved exactly that import. A newer import or an undone import cancels the approval.
- The cutover switches (feature.cutover.counselor, .cleanus, .brain) can no longer be turned on from the settings screen; only the checklist turns them on. Turning one off from settings still works as the emergency stop. Uzipsa starts texting a system's customers only after that system is switched over, as before.
- 전환 보고서 승인 (admin console, switch `cutover_tools`, off): the owner reads the final import report of each old system and approves it with the password; every approval is kept in the audit log.
- 예전 주소 이동 (switch `cutover_tools`, off): the developer lists the old systems' web addresses and the Uzipsa page each one should open. After that system is switched over, visitors to the old address are sent there (permanent redirect) for 12 months; the screen shows the end date. The server gets a certificate for those addresses only while the redirect is live.

### Security
- Issuing a staff temporary password counts in the same per-address limit as sign-in, for every staff account.

## [3.6.0] - Unreleased

### Added
- 로그인 방식·앱 잠금 (switch `sign_in_choices`, off until the developer turns it on): under 운영 규칙 > 로그인, the office sets the lowest sign-in each role must use. Consultants: password or authenticator code (an admin decides). Admins: password, authenticator code or passkey (only the developer decides, and only to a step the developer's own account already has). Someone below it sets up the authenticator app at their next sign-in.
- 앱 잠금: the console app on a phone and the team app can be locked with a 6-digit PIN, and fingerprint or face on top. It asks when the app opens and after a minute away. Five wrong PINs sign that phone out. The PIN never leaves the phone; the server only knows which lock a phone uses.
- 팀 앱 잠금 필수: the office can require the lock on every team phone; a phone without one sets a PIN before it shows any work.
- 내 계정 > 로그인 방식 shows your minimum, lets you choose which step is asked first, and lists the phones signed in to the console app; any of them can be signed out from there. 계정 관리 shows an account's phones, and an admin signs one out without touching the others (admin accounts stay the developer's).
- The developer turns the switch on only after setting an app lock on their own phone and meeting the admin minimum.
- 계정 관리 (switch `account_control`, off until the developer turns it on): an admin opens 계정 관리 on a consultant's card to see whether the account is locked, waiting for a new password, when it last signed in and on how many devices, and to issue a temporary password, sign it out on every device, lift a sign-in lock or reset its two-step sign-in. Admin accounts stay the developer's, and only the developer changes a role.
- 임시 비밀번호: shown once after the admin enters their password again, never kept anywhere readable, never texted. The staff member signs in with it within 24 hours and must choose their own password right away (추천 비밀번호 suggests one); every earlier sign-in ends. The account holder gets a text that a temporary password was issued; on an admin account the owner gets one too. Every step is in the audit log, without the password.
- The developer turns the switch on only after trying it once: issue a temporary password to a test consultant, sign in with it and set its new password.
- 유출된 비밀번호 확인 (switch `breach_check`, off until the developer turns it on): a new staff password is checked against lists of passwords leaked elsewhere and refused if it is on one. Only the first 5 characters of a scrambled form of the password leave the server; if the check service does not answer within 2 seconds, the password is let through.
- Staff cannot reuse any of their last 5 passwords while the switch is on.
- A sign-in with a leaked password marks the account (계정 관리 shows 유출된 비밀번호) and asks for a new password before the sign-in finishes; accounts with a second sign-in step choose it after that step.
- The developer turns the switch on only after 유출 확인 시험 shows the check works.
- 회사 금고 (switch `company_vault`, off until the developer turns it on): shared logins, one-time codes, notes and documents in one place in the console. Admins add items and share each one only with ranks below them (consultants, team leaders and workers, or single people); consultants see what is shared with them, team leaders and workers see shared logins in the team app under 공용 계정.
- Every item is locked with its own key, and documents are encrypted before they are stored. Showing or copying a password asks a consultant or admin for their password again, is recorded in the audit log (never the password itself), hides again after 30 seconds and is limited to 30 per hour per person. A one-time code item shows only the current 6-digit code, never the key behind it.
- The developer can rotate the vault keys from the vault screen; the stored content stays as it is. The switch turns on only after the developer has created a test item, shown it once and rotated the keys.
- 접근 점검 (switch `access_review`, off until the developer turns it on): under 직원 > 접근 점검 an admin sees every account below them — role, switched off or not, how it signs in, waiting for a new password, number of devices, last sign-in — and downloads the list as CSV after entering their password again (logged).
- 오래 안 쓴 계정: with a number of days set under 운영 규칙 (0 = never, the default; otherwise 30 or more), staff accounts with no sign-in or use for that long are switched off once a day and signed out everywhere. Never the developer; admins only when the developer allows it; team members are only listed. 미리 보기 shows who would be switched off before anything changes, and the developer turns the switch on only after a preview in the last 24 hours. An admin switches a wrongly closed account back on from 직원.
- 비밀번호 자동 채우기: every sign-in, password and code field tells browsers and phones what it is, so saved passwords and texted codes fill in. With the switch `autofill_links` on, the desk, admin and team apps can use the passwords saved for this address.
- 매일 자동 업데이트: the server's automatic update can now run every day at a chosen time (`dahae update-schedule daily@04:00`, or 매일 / Every day on the console's 서버 업데이트 screen), so a beta released mid-week arrives the next morning instead of the next Monday. The default stays Monday 04:00, and the same checks still run before every automatic update: a skip mark skips it, pending jobs delay it, a version the server rolled back to is kept until a newer one is out, and the stable channel still waits 24 hours after a new version first appears.
- 상담 프로그램 자료 가져오기 (switch `import.counselor`, off until the developer turns it on): the old counselor program's data moves into the Uzipsa call desk from its database dump — brands, 유입 경로, regions, quick tags, keyphones, 050 numbers, the call log with each call's rings, memo and recording names, and the price table (brand × region × source, 입주청소) with its size bands and multipliers.
- The dry run report lists every table of the old program as moved or left out with the reason, counts per table, and anything to check (calls Uzipsa already has, memos longer than 2000 characters, calls answered on a mobile). A brand, region, quick tag, keyphone or 050 number Uzipsa already has is joined, not doubled. A later run brings only what changed, keeps what the office changed in Uzipsa since, and a run can be undone.
- Staff accounts are not copied: calls, memos and keyphones link to the staff member with the same name, so invite the counselors before the import. Keyphone Centrex passwords are never copied; the admin enters each one again and issues a new ring callback address. Recording files stay on the desk PCs; only their names come over.

### Fixed
- Test builds: the Android test apps install their native toolkit with retries before building, so one broken download no longer fails the build, and a server image build no longer fails when its build cache cannot be saved.

### Changed
- 2단계 인증 초기화 of a consultant can be done by an admin (with their password again) while 계정 관리 is on; admins' factors stay the developer's.
- A password set by SMS code, owner reset or 내 계정 clears a pending temporary password. Staff sign-ins record 마지막 로그인.
- An admin's 2단계 인증 초기화 of a consultant texts that consultant, as a temporary password does. When either text cannot go out (no phone on file, texts not set up), the audit log says so (`staff.temp_password_notice_skipped`, `staff.mfa_reset_notice_skipped`).
- 계정 관리 actions write their audit row in the same step as the change, so a change is never kept without its record.
- Turning on 유출된 비밀번호 확인 or 접근 점검 before its self-test now says which self-test to do, instead of the temporary-password one. Trying an admin action on your own account says where your own phones and password are handled.
- The release checks no longer stop on the list of letters used for temporary passwords; it is a character set, not a secret.
- 클린어스 이관 준비: 예약을 옮길 때 추가금, 시간대(오전·오후·사이·무관), 진행 단계, 입금자명, 평수, 법정동 코드, 기재사항 제출 시각, 계약서 동의, 잔금 요청 시각과 잔금 받은 쪽(팀장·사무실)까지 함께 옮겨요. "사이" 시간대 주문도 이제 점검에서 막히지 않아요. The CLEANUS import now carries every booking detail Uzipsa already has a place for, and orders booked for the "between" slot no longer stop the check.
- 클린어스의 두 단계 태그(예: 브랜드 › 지판단)를 태그 묶음과 순서를 지닌 채로 옮기고, 예약에 붙은 태그도 함께 붙여요. 같은 이름의 값은 묶음이 다르면 따로 둘 수 있어요. CLEANUS two-level tags arrive with their group, colour, order and who may see them, and stay on their bookings.
- 방문 안내·계좌 안내 문자도 보관함으로 옮겨요. 검수 사인은 검수 사인 자리로 옮길 준비를 했고, 고지 문구 없이 받은 옛 사인에는 "(CLEANUS 기록: 고지 문구 없이 받은 사인)"을 붙여요. Visit-guide and bank texts are archived too; old inspection signs taken without a notice get a fixed note.
- 이관 점검 보고서에 사장님이 정할 항목(지운 주문, 계좌, 문자 속 계좌 번호, 정산, 문자 문구, 지역 목록)의 현재 선택을 함께 보여 줘요. The import report lists the owner's open choices with the default each one uses.

### Security
- 계좌번호는 이관할 때 통째로 옮기지 않아요. 은행, 예금주, 끝 4자리만 남기고, 보관하는 문자와 메모 속 계좌번호처럼 보이는 숫자도 끝 4자리 말고는 가려요. Bank account numbers are never copied whole: only the bank, the holder and the last 4 digits are kept, and account-like numbers inside archived texts and notes are masked.

### Upgrade notes
- The console and team phone apps need a new store build for the app lock (new fingerprint module). Going back to 3.5.x ignores the minimums and the lock records; phones keep their local lock until the app is updated back.
- Going back to 3.5.1 or earlier leaves a temporary password working as a plain password with no forced change; ask that person to change it.
- The vault is locked with the server's data key: keep the backup copy of `DATA_KEY` safe, losing it loses the vault. Going back to 3.5.x leaves the vault tables unused and unreadable from the console.
- Going back to 3.5.x ignores the new access columns; accounts the stale-accounts job switched off stay off until an admin switches them on.

## [3.5.2] - 2026-12-02

### Fixed
- 문자(Solapi) 연결 확인이 권한 부족을 "키가 올바르지 않아요"로 잘못 알리던 문제를 고쳤어요. 키·시크릿·허용 IP가 맞고 권한만 빠진 경우 "키는 맞습니다. 솔라피 콘솔 › API Key › 권한에서 {권한} 권한을 추가해 주세요."라고 빠진 권한 이름(예: cash:read)을 알려 줘요. The Solapi check no longer calls a key "rejected" when only a permission is missing; it names the permission to add.
- 잔액 조회 권한(cash:read)이 없어도 문자는 보낼 수 있으므로 확인은 통과하고, "잔액 조회 권한이 없어 잔액은 표시되지 않습니다."라는 안내만 보여 줘요. 발신번호 목록 조회 권한이 없을 때도 통과하고 발신번호는 확인하지 못했다고 알려 줘요. 마지막 발송이 발송 권한(message:write) 때문에 거부됐다면 그 권한도 함께 알려 줘요. 확인 중에 실제 문자는 보내지 않아요.

### Security

- The staff desk app and the phone apps now use patched versions of the helper libraries that GitHub flagged (process launching, file-pattern matching, archive unpacking and the websocket connection). Nothing changes for users; this only closes the open security alerts.

## [3.5.1] - 2026-12-02

3.5.1 closes the gaps found while checking the website for the Toss Payments review: a customer always sees the final amount before paying, pays it at once, and nothing is added later.

### Fixed
- Quote services (이사·입주 청소 and the other services priced by staff) can no longer be booked while 모든 서비스를 상담 신청으로 시작 is off. The 이사·입주 tile then opens its fixed-price service (원룸 청소) straight away, recommendation cards for quote services open nothing, and the server refuses such a booking too. Staff cannot put a first price on an open quote request from before; one already priced can still be re-sent or re-priced, so no customer holding a payment card is left without a way to pay.
- Checkout on the website and in the app: a customer with no saved card now has card payment picked for them, so the button reads "{금액} 결제하기" and opens Toss in one tap. 결제수단 still lets them pick another way to pay.
- Service pages for search engines say "표시된 금액이 최종 결제 금액이며, 결제 후 추가 금액이 발생하지 않습니다." under the price and in the price answer, in place of "최종 금액은 예약 전 앱에서 확인할 수 있어요".
- The cancellation rules in the app and on the terms page say same-day cancellations go to 고객센터 instead of 상담팀.
- The website's inquiry page is no longer listed by search engines, and reads 문의 instead of 상담 신청. Existing links to it and to booking-detail pages keep working.

## [3.5.0] - 2026-12-05

3.5.0 brings the call desk for DODA's counselors (calls in the console and a Windows desk app), the console apps for phones, and the last screens of the previous console: settlements and payouts, finance, quotes, subscriptions and renewals, server updates and the setup wizard. It also gives the developer their own console on their own address. The call desk and the app passkeys stay off until the developer turns them on under 개발자 설정; the console apps are ready for store review but not yet submitted.

### Added
- Call desk (상담 전화): calls to DODA's 050 numbers and rings on the office keyphones come in from the phone companies (Delphicom 050 and LG U+ Centrex). Staff see the calls ringing right now, a searchable call log with memos (an earlier memo is kept, and two people saving at once cannot overwrite each other), numbers by desk, source, brand, 050 number and hour with a CSV download that asks the password again, and which orders from CLEANUS followed a call. Call records follow the retention rules and are erased with a customer's other personal data.
- Keyphones and 050 numbers (키폰·050, admins): which keyphone sits at whose desk, what each 050 number stands for (brand, source, region) and the phone company keys. Only the developer can set a keyphone's Centrex password.
- Counselor desk app for Windows (상담 데스크): a ring card pops up for calls on the counselor's own keyphone with the caller's earlier calls; memos save on their own after two seconds or on leaving the field, and brand and who answered can be corrected. Quick tags, the quote lookup and the booking board come from the server. A keyphone's Centrex password goes only to that seat's counselor, and every hand-out is logged for a year. The app installs per user, so updates need no administrator, and installs only an update whose signature checks out; admins choose the update it gets.
- Console apps for phones: 상담 앱 for staff (iPhone and Android) and 관리 앱 for admins (Android, through Managed Google Play). With 앱 패스키 on, they sign in with the same passkeys as the web console; the developer first enters both apps' signing key fingerprints. The staff app carries no admin screens and neither app carries the developer's.
- Settlements and payouts (정산, admins): settlement lines by state with hold and release, payout runs per day, Toss sending, manual bank transfer with the account number shown only on request and recorded, Toss checks, failures with a reason, retry, payee tax type and Toss seller registration. Every money step asks the password again.
- Finance (재무, admins): the finance report, the tax tools and the tax invoice queue, next to the payout account approvals.
- Quotes desk (견적 데스크), regular cleaning subscriptions (정기 청소 구독, admins) and the renewal calendar (갱신 일정, admins).
- Server updates and the setup wizard for the developer (서버 업데이트, 설정 마법사): update now, update channel and schedule, skip, backup, restart, rollback, the sealed key copy and the update log; setup progress, store build, heartbeat, app links, domain move with a DNS check, former addresses, the move checklist, the work address and split, and the Toss payout switch. Every server job asks the password first.
- Developer console and developer address: the developer's screens now live in their own console at /dev/, and the /admin console no longer has them. Once the developer sets a developer address (from the console, or `sudo dahae devhost`), /dev/ opens only there and only from the developer's own network (Tailscale).
- 이전 콘솔 끄기 (close the previous console): turned on only from the developer address. From then on the previous console shows the website's 404 page and developer actions work only through the developer address; it can be turned off again from any address.

### Changed
- Confirming the store build in the previous console now asks for the developer's password again.
- The previous console is only needed for 파트너 (partners) now.

## [3.4.1] - 2026-12-02

결제 흐름에서 상담 단계를 없애고 바로 결제: as Toss Payments asked in its merchant review, a customer now sees the final price of the service and pays it right away on the website and in the apps. No consultant sets or changes the price, and nothing is added after payment.

### Changed
- Booking pays at once (상담 우선 off): after the last booking step the customer lands on checkout with the final amount, 결제 후 추가 금액이 발생하지 않습니다 and the 결제하기 button that opens Toss. The 상담을 신청할까요? dialog is gone from the booking flow.
- The consult-first switch (상담 우선, Rules) is now off on every server, including ones that had it on; the owner can still turn it back on in the console. Fresh installs start with it off.
- Service pages show the final price (금액, VAT 포함) instead of an estimate, and the guest 예약 steps read 서비스 선택, 결제, 방문, 후기.
- Help that is not about price says 문의하기 (for example 준비물이 궁금하면 문의하기로 물어보세요), and the 방역·소독 note no longer offers to adjust the price in chat.
- Home leaves out a service group with nothing bookable (such as 이사·입주 while its quote services are switched off).
- The customer app (iPhone, Android and web) follows the same switch: with it off, the last step shows the final amount and goes to Toss.
- A customer with no saved card whose only way to pay is the Toss card window sees {금액} 결제하기 straight away, and the button opens Toss.
- Requests already waiting for a price when the switch goes off can still be priced and resent from the console; they are paid in full as before.
- The switch is stored off even on a server that never saved it and still seeds it on from its .env.
- With the switch off, home and the recommendations leave out quote services, whose price would come later.
- The chat tab reads 문의, the menu item 문의하기, and the guest button 첫 청소 예약하기.

## [3.4.0] - 2026-12-03

3.4.0 brings the team app (우집사 팀) for DODA's team leaders and workers, and the console screens that go with it. The team app parts stay off until the developer turns on the team app switch under 시스템 상태. It also fixes one order of power across every app (developer, admin, staff, team, customer) and makes the critical settings the developer's alone. The team app is ready for store review but not yet submitted.

### Added
- Team app sign-in: a team leader or worker signs in with their phone number on one phone at a time. A sign-in on a new phone waits until the office (console, 팀 앱 기기) or the old phone approves it, and the old phone is then signed out. A lost phone can be cut off from the console; after that only the office can let the person sign in again. App reviewers get a demo team leader who sees demo jobs only.
- Jobs in the team app: today's, tomorrow's and this week's jobs with time, service and address; the customer's phone and address show from 18:00 the day before the visit, and the door code on the visit day only. Jobs stay readable without signal (stored encrypted on the phone and removed after the job), and 도착 (arrived), 작업 시작 (started) and a memo for the office are kept and sent once signal returns. The assignment board in the console shows each team's step live, and the time recorded is the server's, not the phone's.
- Worker pool (작업자, in the console and the 근무 tab): admins add workers with a base day wage. Team leaders see their crew for each day, ask the office for workers or propose a free one, and take a worker off a day; the office approves or declines. Workers accept or turn down offered days (an unanswered offer is accepted at 23:00), mark days off for the next two weeks and get a reminder at 19:00 by push, or by text when they have no app notifications.
- On-site work for team leaders (현장 진행 and the 정산 tab): before and after photos, the customer's inspection signature, extra charges (추가금), the visit guide text and the balance request (잔금) to the leader's own verified account, and a daily settle that an admin confirms or reopens under 팀장 정산 in the console. With the team app on, a crew job is paid out only after the admin confirmed that day's settle; a changed extra charge reopens the leader's settle. Job photos and signatures are kept like other booking records, and a deleted customer's signer name and extra charge reasons are erased.
- Team stats, chat and notices (통계 · 채팅 · 공지 tabs, and 팀 in the console): a team leader sees their own jobs, revenue, ratings and on-time arrivals, and a worker sees their own days and pay; the office sees the same per leader with totals for 7 days, this month or last month. Each team leader and worker has one chat with the office, and admins post notices for leaders, workers or both, sent as a push.

### Changed
- One fixed order of power everywhere: developer, then admin, then staff (consultants), then team (team leaders and workers), then customers. Nobody can act on an account of their own level or higher: an admin cannot create, switch off, reset or change another admin or the developer, and nobody can grant a role equal to or above their own. Changing your own password and sign-in factors is still yours.
- The developer lock is permanent. It used to be a switch (개발자 보호); now it is always on and no screen, setting or server value can turn it off.
- Only the developer, with the password asked again, can change the critical settings: every connection key (payments, texts, push, Apple, Kakao and other sign-ins, address search, backups), domains and app links, server updates, rollbacks, backups and other server jobs, feature switches, maintenance mode, the backup and disk alerts, demo data and data imports. Admins still see their status, with the note 개발자만 바꿀 수 있어요. Prices, services and other business settings stay with the admins.
- The developer role cannot be claimed from the console any more. It moves only when the developer hands it to another admin, with the password and that admin's email typed out; a lost developer account is recovered on the server with `sudo dahae owner-reset`, which also names the first admin the developer on an install that has none.
- The team and customer apps cannot open any office (console) address, including the console's chat view.
- The alert settings (alert phone, quiet hours and which alerts are on) are the developer's too, so nobody else can silence the backup, disk or security alerts. Admins still see them.
- The lowest app version people must update to, the App Store and Google Play links, and the Google and Naver site ownership codes are the developer's. Admins still edit the rest of the business profile.
- Taking the sealed key copy and confirming it is kept off the server now ask for the developer's password again.

### Fixed
- Saving a phone-quote price row with a broken address no longer answers with a server error before the sign-in check.
- Wrong passwords typed by someone else for a staff email no longer lock that account for 15 minutes. Only the address the guesses come from is held back, so nobody can keep the developer or an admin out of sign-in or the password check, and the sign-in answer no longer shows whether an email belongs to staff.
- The server reset code from `sudo dahae owner-reset` now works for a developer with no phone number on file.

## [3.3.2] - 2026-12-01

### Changed
- The 결제하기 (Pay) button is larger, dark with white text for strong contrast, and stays fixed at the bottom of every checkout screen: the website pay pages, the web app at /app/ and the phone apps.
- "결제 후 추가 금액이 발생하지 않습니다." (No additional charges after payment.) shows next to the prices and directly above the pay button.

## [3.3.1] - 2026-12-01

### Changed
- The customer apps (iPhone, Android and the web app at /app/) show each service's options at fixed prices instead of a "~" starting price, and on-site quote services are not listed.
- The search pages for each service and district, and the home page's data for search engines, show fixed option prices with no "부터", no price ranges and no quote wording.

## [3.3.0] - 2026-12-02

3.3.0 brings DODA's office work into the console: phone orders, deposits and bank refunds, the customer intake link, office texts to customers, the assignment board for team leaders, and the consult request pool with a price list for phone quotes. Each part has its own switch under 시스템 상태 and stays off until the developer turns it on. Payout account approvals work right after the update: from then on a new or changed payout account waits for a second admin before payouts use it.

### Changed
- Website prices are fixed: each service lists every option at its own price (for example 욕실 1곳 39,000원 · 2곳 52,000원), with no "부터" and no on-site quote products. The quote FAQ is gone and the terms say every service is sold at its listed price.

### Added
- Phone orders (전화 주문): staff book a phone call as a booking. The customer is found by phone number (+82 010 numbers work too) or added as a guest who has not signed up yet; when that guest later signs in, the account opens as a new sign-up. Every booking gets an office panel with a brand, where the customer came from, tags and staff-only notes. Two staff saving the same booking at once cannot overwrite each other: the second is asked to check the fresh details first. Admins keep the brand, source and tag lists; switched-off items stay on old bookings. Office notes are erased with the customer's other personal data.
- Deposits and bank refunds for phone orders (예약금 · 입금): from a booking, staff text the customer a deposit payment link (Toss), or an admin confirms a bank transfer by the name on it. A refund to a bank account is asked for by one admin, approved by another, and marked as sent once; after that its account number is never shown again. App bookings still pay in the app.
- Payout account approvals (지급 계좌 승인, under 재무): a new or changed payout account for a partner, team leader or worker must be approved by an admin other than the one who typed it, and payouts use it 24 hours after approval. Admins can enter accounts for team leaders and workers, who have no partner app.
- Customer intake link (기재사항): from a booking, staff make a link (valid 7 days; a new one stops the old) and text it to the customer. The customer opens it without an app or account, finds the address through the road-name address search (or types it), adds the home size and state, a preferred date and time, the depositor name, parking notes, requests and the building door code, reads the privacy notice and the contract, and agrees. The door code is stored encrypted and never shown in the console. The page can be changed until a team is assigned or the visit day passes; after that it shows no personal details. Staff see what came in on the booking and under 기재사항, and can turn a link off at once. A submit marks the booking as filled in only once its deposit is in. An address typed by hand instead of picked from the search is flagged for the office to check. The page allows 20 opens and saves per hour from one address, and the customer's data export includes what they sent and agreed to.
- Office texts to customers: eight ready Korean templates (deposit guide, balance request, visit notice and others) that admins can edit with a live preview, and a send panel on each booking that shows the exact text before it goes out, with a log of what was sent. Bank details only come from the assigned team leader's approved account, and never sooner than 24 hours after a change; a template or text that holds an account-like number is refused, and the log shows the number masked. The same text goes to the same customer at most once in 15 minutes. Texts go out only while 고객 문자 is on.
- Assignment board (배정, with the team app switch): a day view of paid jobs against team leaders. Staff assign and unassign several jobs at once, swap two leaders' days, and give workers to a leader for a day. If anyone else moved a job after the board was opened, the change is refused and the board reloads. Every change is logged on the booking, and team leaders and workers hear about it in their app.
- Consult requests (상담 신청) and a quote price list (견적 단가): a public consult page for call-back, text-estimate, commercial, curtain/blind and internet-bundle requests. Curtain/blind and internet requests ask for a separate consent to pass the details to the outside partner, and only those requests go into the partner file. Staff take requests from a shared pool, set their status and notes, and link them to a booking. The price list (size bands, multipliers and add-ons, kept by admins) gives every staff member a quote for a phone call, with brand and source on the quote card. Requests are limited to 20 per hour from one address, a request that never became a booking is deleted after a year, and the customer's data export lists their requests. The privacy policy now covers the consult form, its one-year retention and the two partners.

### Changed
- With the team app on, a booking needs a team leader before it can move to team assigned, and the leader named there is assigned like every other pro: the schedule clash check applies and the leader is told about the job. Moving a booking back to paid takes its DODA team leader off, logs it and tells them.
- The deposit payment page forgets its link once the deposit is paid.

## [3.2.0] - 2026-12-01

3.2.0 gets the console and the server ready for DODA's own crews and office work: two-step sign-in for staff, team leader and worker roles, the groundwork for office records, app updates without a store release, and a new console look. Two-step sign-in and the team app stay off until they are switched on; everything else works right after the update.

### Added
- Two-step sign-in for the console (로그인 보안 under 내 계정), off until someone turns it on: any staff member can connect an authenticator app; the developer and admins can also add a passkey on their browser. The first one comes with 10 one-time recovery codes. Once on, sign-in asks for the app code, a passkey or a recovery code after the password, and sensitive actions confirm with the code or passkey instead of the password. A developer setting (관리자 2단계 인증 필수, off by default) makes it mandatory for the developer and every admin; an admin without it connects the app at the next sign-in. Only the developer can reset someone's two-step sign-in. Signing in with a recovery code opens 로그인 보안 straight away so a lost authenticator can be replaced; the developer needs the authenticator app before turning the setting on, because a passkey only works on the address it was made on.
- Roles for DODA's own crews: a pro is now a partner, a crew or the shared worker pool, and the admin pro list shows which. Team leaders and workers have their own permissions, checked against one role table; partner-only screens, job matching, coverage pages and preferred partners take partners only, so a pool worker can never complete a job. Switching a crew or the pool on or off asks for confirmation again.
- Team app access for team leaders (a developer switch, off until turned on): a team leader sees their jobs, but the customer's details only from 18:00 the day before the visit until 2 hours after it is done (or the end of the day after the visit if it is never marked done), and the door code only on the visit day. Every look is recorded in the audit log.
- Groundwork for office records: a change history on every booking so other screens and devices stay in step, brands, where customers came from, regions by legal district, tags, contracts, the office stage and remaining balance on bookings, settlement types where cash a team leader collected is kept out of payouts, and approval of payout bank accounts.
- Tamper-proof audit log: audit records are sealed in a chain every hour so a changed or deleted record shows. A daily check verifies the chain and copies new sealed records to the offsite backup, which old-backup cleanup never deletes; the owner is alerted if either fails.
- App updates without a store release: the developer uploads an update of the customer app made by the build pipeline, publishes it, and can roll it back. Phones pick it up on the next start; every update is signed, and an update older than one already served is refused.
- New console look: a see-through top bar, side menu, drawer and dialogs. They follow the device's reduced-motion setting, and 투명 효과 끄기 turns the see-through effect off.

### Changed
- The web console keeps its sign-in in a secure cookie the page cannot read instead of browser storage; the phone apps are unchanged. Consoles signed in before the update move over on their next token refresh.
- When a customer's personal data is erased, the depositor name on their payments and the text of their message history are erased too.
- Database updates that touch busy tables wait at most 5 seconds for a lock and try again later, so an update never holds up bookings.

## [3.1.0] - 2026-12-01

3.1.0 prepares the move of DODA's old company systems into Uzipsa and puts the critical settings in the developer's hands. The developer guard and the admin web address protection stay off until they are switched on; the refund queue and the personal-data reveal audit work right after the update.

### Added
- Text message (Solapi) connection check with the real cause: the settings card now says why texts fail (this server's IP not on Solapi's allowed list, sender number missing, not approved or blocked, balance too low, or Solapi's own error code in Korean), shows the server IP to allow and the balance, and once the check passes the owner can send the failed texts of the last 3 days again.
- Developer guard (개발자 보호, off until the developer turns it on): integration keys, server settings and jobs, maintenance mode, demo data and feature switches become the developer's only; admins can still view them. Switching off an admin or resetting an admin's password also needs the developer.
- Refund approval queue: when a consultant cancels a paid booking, the refund becomes a request (취소 · 환불 요청). The console lists pending requests; an admin approves with the password or rejects, and the customer is told.
- Personal-data reveal audit: every time someone opens a customer's hidden personal details, the audit log records who and when.
- Admin web address protection (off until configured): the console and staff screens can move to their own work address and be closed on the public address, with sign-in and admin rate limits. Technical detail: Work host and host split (`dahae workhost`, `dahae edge console|off`, console server jobs `workhost-set` and `edge-split`): the console and staff API can move to their own host (`WORK_HOST`) and be closed on the public and former domains, with a 302 from the public `/admin`. The API checks the same with the `X-Edge-Site` stamp Caddy sets and the issuing site recorded in each sign-in token. Edge rate limits come on with the split: sign-in by address in Caddy (caddy-ratelimit), the admin API per signed-in person in the API. `/v1/config` carries `work_base` while the split is on; `all` (partner and team API) is refused until those apps follow it. The console's Domains card sets the work host and turns the console split on and off. A work host that repeats the service address (or its `www.`) is refused, and `dahae update` turns off a split left without a work host. With neither set, which is the default and what an automatic update leaves, everything behaves as before.
- Automation guard for imported bookings: bookings brought in from the old systems never trigger texts, notices, job offers, scores or rewards, and bookings an old system still runs stay with it until that system's cutover switch is turned on. Imported message history is kept for reading only and is never sent again; it is erased with the customer's other personal data.
- Import tool for the old company systems (brain, CLEANUS, counselor), developer only: load a copy of the old data, read a trial report, approve exactly that report, then import it in one step; a wrong import can be undone, and a later copy brings over only what changed. Imported bookings stay hidden from customers.

## [3.0.2] - 2026-11-30

### Changed
- Customer app: picking an address from the search results collapses the list, and the picked address stays shown in bold, so it is clear the pick took.
- Console chat (상담함): Enter sends the message and Shift+Enter starts a new line. The Enter that finishes a Hangul syllable while typing does not send.

## [3.0.1] - 2026-11-30

3.0.1 brings the console (`/admin/`) closer to the previous console and retires the partner app. The server, the database and every `dahae` command are unchanged.

### Changed
- Console layout: inline sidebar rows with hover and selected tint, a round unread badge, the selected 더보기 row kept in view, one page width, one compact primary button style, staff cards laid out like list rows, chip rows that wrap on wide screens, and page hints that keep to one line.
- Console details: the paid calendar counts every paid visit of the month, content items show a 숨김 pill and an 전체 filter, English visit and activity times read naturally, and multiline fields are padded like single-line ones.

### Removed
- The partner app is retired in Uzipsa (owner decision, 2026-11-29): staff assign partners by hand in the console. The Flutter partner app (`app/apps/partner`), its store build choice and secrets in `store-apps`, its CI test and golden jobs, release kit and MSIX entries, partner-only icons, store listings and review notes, the website's partner app download buttons and the manual's partner app chapters are gone. Partner records, partner management and assignment in both consoles, and the server's partner API (dormant, unchanged) stay. If DODA asks for it again, the partner app comes back from Dahae with the full Dahae features.

## [3.0.0] - 2026-11-29

3.0.0 runs the same Uzipsa server on Java 21 instead of Rust. The API, the database, the image name
(`ghcr.io/ericwijesinghe/uzipsa/malkkeum-api`), the signer, the installer and every `dahae` command stay the same, so
a server on 2.0.0 receives 3.0.0 as an ordinary update.

### Added
- The Java 21 server (`backend-java/`) replaces the Rust server in the API image. The parity suite sends the same 316 operations to both servers and finds 0 differences. It reads and writes the same database with the same migrations, keeps console and app sessions signed in across the switch, and keeps the same `api` subcommands, health checks, backups and host jobs.
- The API image keeps the 512 MB memory cap of the 2.0.0 stack (G1 collector; 2-hour soak with 1,000 connections: no restart, no full collection, at most 423 MiB in use).
- `deploy/api-impl` (one line, `java` or `rust`) picks the server the release builds into the API image; the Rust server stays buildable from `backend/`. Release images are built for linux/amd64 and linux/arm64 and signed exactly as before.
- The install end-to-end test runs on the Java image and moves Java -> Rust 2.0.0 (built from the v2.0.0 release tree) -> Java on the same database, rolls back to Rust 2.0.0, and checks that rule D7 still refuses a Dahae image once Version 1 bookings exist. A release also waits for the Java tests, the parity suite and the Expo app builds.
- The former Flutter console stays reachable at `/admin-legacy/` (same sign-in) for screens the Expo console does not have yet: 정산, 재무, 구독, 갱신, 서버 업데이트와 되돌리기, the setup wizard, the domain and offsite-backup settings. The Expo console links to it from its sidebar, from the 서버 screen and from every 준비 중 page, and the installer's messages name it.

### Changed
- The console at `/admin/` is the Expo web console (`apps-expo/apps/console`), built into the web image from the lockfile on a digest-pinned Node image. Owners and staff who are signed in stay signed in: it reads and writes the same browser storage as the Flutter console.
- `/admin/` has its own Content-Security-Policy: scripts and API calls from the server's own address only, no payment gateway, no frames.
- The Expo customer app and console carry version 3.0.0 (store builds through EAS), so they sort above any 2.0.0 build of the same bundle ID.
- `release-images-check` (run by hand) builds both release images for linux/amd64 and linux/arm64 exactly as the release does, without pushing. The Java image builds its jar once on the builder's platform; only the trimmed runtime is made per CPU.

### Fixed
- `dahae heartbeat` waits until the restarted API answers again, as `dahae applinks` does.
- `dahae domain` writes the pending-domain note readable for the API, so the new domain gets its certificate and the move goes through.
- An owner password reset with the reset code also clears the sign-in lockout, so the new password works at once instead of answering 429 for up to an hour.
- The Flutter end-to-end tests (`app/apps/*/integration_test`) follow the current apps: the customer app opens guest-first and signs in from 더보기 with the signup consents, the partner phone screen holds the number and the code, and the console's bookings section is 예약 일정.
- When an update to a new server image fails its health check, the installer goes back to the previous image also when that image is Dahae 1.6.x: the Version 1 rollback guard counts only bookings that are not marked `pre_v1`, and treats a database the new image never migrated as having none (it used to stop with exit 7 and leave the broken image running).
- A release with a lower version than the newest stable tag (for example v2.0.0 finishing after v3.0.0) no longer moves the `:stable` and `:latest` image tags.

### Security
- The Java server's embedded Tomcat is 11.0.29 (the Spring Boot 4.1.3 default 11.0.27 has two critical and several high advisories).
- Signing out one device (sign-out, or removing a session) ends that staff member's step-up tokens at once, the reusable 5-minute one too, on both the Java and the Rust server. The staff member's other devices refresh their sign-in on their next request and ask for the password again before an owner action.
- `POST /v1/uploads` checks the daily quota before it reads the file and receives at most 8 uploads at once (a 15 s wait, then 429 `rate_limited`).

### Upgrade notes
- `/admin/` is now the Expo web console. Signed-in owners and staff stay signed in. Screens it does not have yet are in the former console at `/admin-legacy/` (same sign-in), linked from the new console's sidebar. A rollback to 2.0.0 brings the Flutter console back to `/admin/`.
- How a server gets 3.0.0: the normal update (automatic about a day after the release, or at once with `sudo dahae update` or 이전 콘솔 `/admin-legacy/` › 서버 › 지금 업데이트). It backs up first, verifies the signed image and waits for health; if the Java server does not answer, the 2.0.0 server comes back by itself (exit 3).
- Rolling back to 2.0.0 is allowed: `/admin-legacy/` › 서버 › "이전 버전으로 되돌리기", `sudo dahae rollback` or `sudo dahae update v2.0.0`. The database schema is the same, so nothing is converted either way. Rule D7 is unchanged: no rollback to Dahae (below 2.0.0) once Version 1 bookings exist.
- No new migrations in this release.

## [2.0.0] - 2026-11-29

2.0.0 is the first release of the Uzipsa (우리집사) stream: Version 1 consultation-first bookings, Toss Payments only,
no AI chat and no second factor. It is published to its own delivery repository (`EricWijesinghe/Uzipsa-install`),
signed by this repository's release workflow and pulled from `ghcr.io/ericwijesinghe/uzipsa/malkkeum-*`. No Dahae
server receives it by itself: a server moves to it once, through the "업데이트 판 (Edition)" card that Dahae 1.6.6
shows only on uzipsa.co.kr, the demo and scratch.uzipsa.co.kr. A fresh install with this repository's installer
follows the Uzipsa stream from the start. The version is above every Dahae 1.6.x, so the channel and downgrade checks
accept it on a server that ran Dahae.

### Added
- Edition table (`deploy/editions`, baked into the delivered installer and covered by the signed `SHA256SUMS`): the `uzipsa` row is the default and is offered only on its listed domains; the `dahae` row is kept so a Dahae 1.6.6 server reads the same table, and is never offered. An installer run without `EDITION` keeps its image and signer defaults and writes nothing.
- Rollback rule D7: "Roll back to the previous version", a `dahae update` to an older tag and the automatic revert after a failed update all refuse (exit 7) to go back to a Dahae image (below 2.0.0) once a booking with a payment deadline or in consultation exists, because Dahae cannot read the Version 1 states. The count is read from the database; if it cannot be read, the rollback is refused too. Rollback inside the Uzipsa stream is not limited.
- CI runs the update-path check (Dahae 1.6.5 -> Dahae 1.6.6 -> Uzipsa) on every push.
- `dahae version` shows the edition (`edition: uzipsa` after a switch from Dahae, and on a fresh Uzipsa install).
- Uzipsa edition, Version 1 booking rules (server). Every service starts as a consultation request (상담 신청): nothing is charged and no seat is held, and only move cleans still need their answers. Staff send a payment request (결제 요청) in the chat with the final price, visit date and start hour; it can be sent again with a new price or date, and only the newest card can be paid. The customer may put one coupon on it (`POST /v1/bookings/{id}/coupon`) and pays the whole rest at once, by saved card or Toss checkout; a coupon covering the price confirms with no charge. The payment is recorded as a `full` payment and there is no balance after the visit. Paying up front (`kind: booking` checkouts) answers `consultation_required`, and the customer no longer moves the visit in the app (`reschedule_closed`).
- A minute job (`booking_lifecycle`) cancels unpaid payment requests at their deadline through the normal cancel path (coupon back, chat line `pay_request_expired`, notifications), closes unpriced requests the day after their wished date (`request_expired`) and completes paid visits without a partner the day after the visit. Staff can also complete such a visit from 결제 완료 directly.
- Uzipsa edition, Version 1 screens. Customer app: every service ends in a 상담 신청 confirmation instead of a checkout; prices read as 예상 금액 until the consultation; the date step asks for the 희망 date and time; the chat payment card shows the visit slot staff set and the real payment deadline, takes one coupon (largest first, or none), confirms the amount and charges the price less the coupon in full (no method step when the coupon covers it); a cancelled or expired request's card is closed; bookings read 상담 중 / 결제 요청 / 결제 완료 / 서비스 완료 / 취소 with 희망 before an unpriced date; the calendar marks paid visits only; reschedule and subscriptions are hidden; the before/after photo promise and the team step are gone from the timeline. All of it follows `booking.consult_first` from `/v1/config`.
- Console: the front menu is 상담함 · 예약 일정 · 서비스 가격 · 배너 with every other screen folded under 더보기 (the dashboard is off the menu), page titles with a one-line hint, light mode first. The chat summary has 결제 요청 보내기 (price, visit date, hour within the owner's visit hours, note; no partner quotes) and 금액·날짜 바꿔 다시 보내기 after a send. 예약 일정 lists from today by day with stage chips, a 지난 예약 포함 switch, and a month calendar counting paid visits (pick a day to list it). A paid visit is completed (서비스 완료) or cancelled from its detail; team assignment is hidden. Banners have their own page; Prices keep four tabs with the rest under 고급 설정; the deposit ratio is hidden. Rules and job labels for the consult-first settings.
- `GET /v1/admin/bookings?stage=consult|requested|paid` filters by consult stage. While `consult_first` is on, partners are offered no jobs: the partner feed is empty and jobs cannot be claimed or quoted (a job already given to a partner stays theirs).
- Design: owner-settable fill colour (`fill_color`, buttons and selected items) separate from the brand text colour, with a readable label colour picked automatically; flat icons from DODA's set (console menu included); the customer home header carries no logo or name.
- Owner settings in Rules (business group): `consult_first` (on), `payment_request_hours` (48), `max_open_quote_requests` (3, now counting every open request), `visit_hour_start`/`visit_hour_end` (7 to 20) and `auto_complete_visits` (on). `/v1/config` carries them under `booking`. `CONSULT_FIRST=0` seeds the flow off.

### Changed
- Slot capacity counts paid bookings and payment requests that can still be paid; a consultation without a price no longer takes a seat. Migration 9002 adds `bookings.pay_due_at` and gives requests already priced a 48-hour window from the upgrade.
- Points cashback and referral rewards treat a coupon chosen at payment as settled (the amount owed is the price less the coupon).
- A payment request's deadline never runs past the visit start, and a request whose visit has started cannot be paid: the saved-card payment is refused, a Toss payment landing then is refunded, and the minute job cancels the request. A price sent without a deadline (by an older release during a rollback) gets one on the next pass. Only visits paid through a payment request complete by themselves the day after; older bookings stay with staff. Any start hour within the visit hours is valid; its seats are its `slot_capacity` row, and an hour without one has no limit. While `consult_first` is on, the waitlist is closed (`consultation_required`) and freed seats are not offered.
- Staff sign-in has no second factor any more: admins and consultants sign in with the email and password. Accounts that had an authenticator set up sign in the same way; nothing to do.
- Sensitive and owner-only actions ask for the password again instead of an authenticator code. A password entered for an owner-only action works once (migration 9004 records each spent step-up); for other sensitive actions one entry covers that device for five minutes. Wrong passwords count toward the sign-in lock, and the token ends with sign-out everywhere. Changing the owner password needs only the current password.
- The server approval code is gone: domain moves, rollbacks and pinned updates run on the owner check alone, and each still texts the owner's alert phone. A job an older server held for approval is cancelled when the server updates.
- `dahae owner-reset` now makes a one-hour, one-time code to reset a forgotten owner password. Enter it on the console sign-in screen under "비밀번호를 잊으셨나요? 서버 코드로 재설정" with a new password; every session ends. The reset is refused, and the code kept, until the owner has a sign-in or alert phone.
- Every payment method in the catalogue goes through Toss Payments while its card is on (사용); with it off, customers see no payment method. Saved cards are Toss 자동결제 cards only. Rows an older release left on PortOne are never charged or looked up at Toss: such a saved card is declined (the customer adds it again), its refunds stay queued for staff, and deleting it erases it here (delete it in the PortOne console). Migration 9001 makes Toss the default gateway of new rows.
- Sign-up: the overseas-transfer consent now covers only app push (Google FCM) and is optional. A customer who leaves it off signs up normally and gets alerts in the app inbox instead of push; it can be turned on later in Consent settings.
- Owner-power changes (make or reactivate an admin, owner transfer, owner reset, marking a payout as not sent) are refused with `owner_phone_required` until the owner has a sign-in or alert phone, so the owner text always has somewhere to go.
- Bookings that exist before the upgrade are marked `pre_v1` (migration 9003). They keep their own deadline: the Version 1 rules do not cancel or close them, and a priced request whose visit has already started loses the new 48-hour window instead of being cancelled.
- Old AI chat data: the replies the AI wrote, and their usage rows, are purged after 180 days; human messages in the same thread stay.
- Product name 우리집사 in the web manifests, the installed console app (우리집사 관리자 on Android, iOS and Windows) and the placeholder brand. The chat quote fallback no longer assumes a fixed 10% rate.
- The self-update path replaces the AWS deploy workflow (`deploy-aws.yml` is deleted): a release reaches a server only through its own update, never pushed from GitHub.

### Fixed
- The home page carries the saved Google Search Console and Naver Search Advisor verification tags, and the Naver verification file is served as plain text.
- Sample data no longer uses the old brand in a team name.
- A pre-release tag (`v2.0.0-beta.1`) without its own changelog section takes its release notes from the release it leads to (`[2.0.0]`), and the release guard checks the notes before anything is built.

### Removed
- Uzipsa edition: the AI chat is gone. No automatic replies, no AI card in Setup, no AI switch or usage line in the console, no AI label in the apps, and `/v1/config` no longer carries an `ai` flag (an older console that still sends it is answered normally). Chat between customers, partners and staff works as before. The business-hours card, which only the AI used, is gone too.
- The privacy policy, store notes and manual no longer name Anthropic. Old AI tables stay in the database because earlier migrations made them; nothing writes to them.
- Uzipsa edition: Toss Payments is the only payment gateway. PortOne is gone: its Setup card, channel keys, webhook (`/v1/webhooks/portone`), daily diff leg, test-channel check and alert, PASS identity check (`/v1/me/identity*` and the app screen), the PortOne cash receipt flow (`/checkouts/{id}/cash-receipt`, the console receipt list and the app receipt step; Toss issues cash receipts in its own window) and the PortOne pages (`/pay/`, `/pay/billing.html`, `/pay/identity.html`). The CSP no longer allows `cdn.portone.io` or `*.portone.io`; the privacy policy lists Toss Payments only.
- Authenticator enrolment, recovery codes, the `/auth/staff/mfa/*` routes, `/admin/me/recovery-codes`, `/admin/host/jobs/{id}/approve`, `dahae host-approval` and the `STAFF_MFA_REQUIRED` setting (an `.env` that still sets it keeps working).

### Security
- An admin can no longer see or route a password reset code for a set staff account: a reset goes only by SMS to the number on file. Only a pending invite may be handed over by copy.
- Owner-power changes text the owner on the sign-in phone and the alert phone: keys bundle download and check (now also audited), owner transfer, new or reactivated admins, first save of a money card, the payout switch, the review fixed-code login, app links, and owner password change or reset.
- The forgotten-password reset checks the server code before hashing the new password, off the async workers, so a wrong code answers as fast as an unknown email.

### Upgrade notes
- How a server gets 2.0.0: Dahae 1.6.6 first (stable channel), then the owner picks Uzipsa in Console › 서버 › 업데이트 판. The switch backs up, checks that the Uzipsa channel serves a signed version newer than anything the server ran, pulls and verifies the images against this repository's signer, and waits for health; if the new version does not answer, the old values come back (exit 3). `.env`, `DATA_KEY`, the database, uploads, backups, domains, certificates and the store app ids stay as they are.
- Update the console and the server together: an older console cannot pass the new password check and is refused safely until it is updated. Sign-in keeps working.
- Staff sign in with email and password only. Admins who had an authenticator keep their password; nothing to enrol.
- Roll back to Dahae 1.6.6 only before the first Version 1 booking (rule D7 above). An open consultation (status 상담) already counts, so close or clear open consultations before the switch if the rollback option should stay open. After a rollback to 1.6.6 an admin enrols an authenticator again at the next sign-in (9000 cleared the old one), and the server approval code is asked again for 1.6.6 jobs.
- Every migration in this release is in the 9000-9999 band and additive; Dahae's 0503-0511 are never renumbered or edited. Dahae 1.6.x ignores the 9000 rows (missing migrations are ignored), so a rollback before D7 keeps starting. Drilled on scratch databases: Dahae 1.6.5 -> 1.6.6 -> Uzipsa -> 1.6.6 -> Uzipsa, every `/ready` 200 and both smoke tests passing on each side.

| Migration | What it does | Why Dahae 1.6.x keeps working |
|---|---|---|
| 9000 | clears the staff second-factor columns and recovery codes (data only, no column dropped) | 1.6.x sends an admin with no TOTP to enrol again instead of asking for a code |
| 9001 | `tosspayments` as the default gateway of new checkouts and saved cards | every release since 0500 names the gateway on insert |
| 9002 | nullable `bookings.pay_due_at`; requests already priced get a 48-hour window | 1.6.x never reads it |
| 9003 | `bookings.pre_v1` (true on existing rows, false on new ones); a pre-V1 request whose visit started loses its window | 1.6.x never reads it |
| 9004 | table `stepup_burned` (spent owner step-ups) | 1.6.x never reads or writes it |

### 한국어 요약
- 우리집사(Uzipsa) 판의 첫 정식 버전이에요. 모든 서비스가 상담 신청으로 시작하고, 직원이 채팅으로 결제 요청(금액, 방문 날짜·시간)을 보내면 고객이 쿠폰 하나를 고르고 한 번에 전액 결제해요.
- 결제는 토스페이먼츠만 써요. AI 채팅과 2단계 인증(인증 앱, 복구 코드, 서버 승인 코드)은 없어요. 직원은 이메일과 비밀번호로 로그인하고, 사장님 전용 작업은 할 때마다 비밀번호를 다시 넣어요. 사장님 휴대폰으로 알림 문자가 가요.
- 다해 서버는 이 버전을 저절로 받지 않아요. 다해 1.6.6 의 콘솔 › 서버 › "업데이트 판" 카드에서 Uzipsa 를 고를 때 한 번만 바뀌어요. 설정, 키, 데이터, 사진, 백업, 도메인, 인증서, 앱 ID 는 그대로예요.
- 되돌리기: 첫 V1 예약(상담 중인 예약 포함)이 생기기 전까지만 다해 1.6.6 으로 돌아갈 수 있어요. 그 뒤에는 서버가 되돌리기를 거절해요 (종료 코드 7). 우리집사 안에서의 되돌리기는 그대로 돼요.
- 데이터베이스 변경(9000-9004)은 모두 추가만 해요. 기존 예약은 `pre_v1` 로 표시돼서 새 규칙(자동 취소·마감)을 받지 않아요.

## [1.6.5] - 2026-11-24

### Added
- Updates check free disk space first and stop, with nothing changed, when the disk is too full.
- CI refuses a migration that drops or renames something unless it carries a contract marker.

### Security
- Payments: a PortOne payment can back only its own checkout. A payment made with another checkout's id is refused, and a payment already recorded or held by another checkout is never refunded automatically; a staff case is opened instead.
- Staff: only the partner assigned to a booking can read its door code, on the visit day; the staff route is removed. Re-issuing an admin invite or switching an admin back on needs the owner code. Only admins can invite staff. Setting the tax type and registering the Toss seller ask for a fresh second code.
- Privacy: deleting a partner clears their photo, bio, emergency contact and verification checklist and removes their uploads; their payee number can no longer be shown. Closed bookings drop the team memo with the other personal fields.
- Server: the job runner moves an approval file into its own folder before reading it and reads job files with a time limit, so a stuck file can no longer hold the server's update and backup lock. Private API answers are sent with `Cache-Control: no-store`. The database no longer logs statement text.

### Changed
- Updates: a build that was rolled back automatically is held and not retried every week, and a server pinned to a version rejoins its channel once the channel reaches it. Release images are built without a cache.
- Website: Korean lines break between words, and whole-home cleaning has a description.

### Before going live
- Owners who kept an AAAA (IPv6) record, as older manual pages said, should delete it now on every name that points at the server (the domain, `www.`, and an old domain that still answers), even if it points at this server. IPv6 visitors are not served yet: they all arrive from Docker's gateway address and share one sign-in limit. No check warns about a record that was already there (manual chapter 5, 5.3).
- The database container's settings changed, so the first `dahae update` after this release restarts Postgres once (a short pause while the update runs). Later updates do not.

## [1.6.4] - 2026-11-24

The 1.6.3 tag was never published: a test script failed the release check. 1.6.4 is 1.6.3 with that test fixed; everything below ships in 1.6.4.

### Added
- Website: an unknown address shows the website's own "page not found" page (sent as 404) instead of the home page.
- Website: `/favicon.ico`, `/apple-touch-icon.png` and `/apple-touch-icon-precomposed.png` point to the brand icon, so browsers and phones that ask for them directly get it.

### Changed
- Customer app: the design's line icons (bottom bar, menu, booking choices, air-conditioner types, chat, coupons, news) are painted in the theme's ink colour, so they show on the light screen and in dark mode instead of white on white; on a selected choice the icon takes the same colour as its label. The partner app keeps its own colour tab icons.
- Customer app: a service without a photo shows its own art on its colour instead of a grey "photo goes here" box, and the 기본 서비스 band appears only when it has something to list. On a narrow phone the 전체 / PICK toggle shrinks its text to fit, and the logo drops its name when even that is not enough. The guest line in More is shown at full size under its label, and long English group names get a third line.
- Apps: Korean text wraps at the spaces between words instead of splitting a word across lines.
- Console: in English the title leads with the brand's English name; a brand with no English name goes after the title ("Operations console · 다해").
- Website: the service grid shows every service with its name, art and "from" price, including whole-home, window and disinfection cleaning and per-item (counts) prices; a service added later gets a generic name and picture instead of its code, and prices line up at the bottom of each card.
- Legal pages and the website footer show "준비 중" for a business detail the owner has not entered yet (for example "통신판매업 신고 준비 중") instead of a bracketed placeholder such as `[상호]`.
- Server: the API and web containers may hold 65,536 open files (Docker's default 1,024 would stall at about 1,000 connected apps), and the web container's memory cap is 384 MB (was 256 MB). The caps add up to 1,664 MB, which still fits a 2 GB server.
- Server backups: after a backup whose photo archive reached the offsite storage, local photo archives older than 3 days are removed; otherwise they are kept 14 days. Database dumps are still kept 14 days. This stops photo archives filling a 50 GB disk. When a restore finds no local photo archive it points to `dahae restore-offsite`.

### Fixed
- Website: error pages carry the same security headers as the rest of the site, and the website's own test files are not served.
- A server with demo data can still create its owner in setup: the inactive sample staff that `demo load` adds no longer count as an owner. A real owner, even a deactivated one, still closes setup.
- The apps show AI 상담 only while the owner's AI switch is on and an AI key is saved, so a customer never opens a chat that cannot answer. The console still shows the owner's own switch.
- A guest (not signed in) no longer asks the server for consent records, which answered 401; analytics stay off for guests.
- Server jobs from the console were sometimes refused as "from the future" when the job runner picked them up in the same second they were queued; the "kept off the server" confirmation of the key copy was the one most often hit. Job times are now compared to the millisecond, with 2 seconds of leeway.
- The server's compose file is written to a new file and then renamed, so a full disk can no longer leave a half-written one.

### Before going live
- Servers get the new container limits, photo retention and job-runner fix with the next `dahae update`, which also refreshes the host tools. Servers that load images themselves (no delivery address) run the install line once more instead.

## [1.6.3] - 2026-11-24

Tagged but not published (see 1.6.4).

## [1.6.2] - 2026-11-23

### Added
- First console sign-in now asks the owner to type one recovery code back, confirming the codes were saved before they are needed.

### Fixed
- The web apps can read a picked image (the app CSP allows `blob:`), so the console logo/photo upload and the customer chat and growth photos work; a logo the console cannot read shows a message instead of silently keeping the old one.
- Finance and privacy CSV exports ask for the authenticator code instead of failing; a step-up code sent after the access token expired renews the sign-in and goes through.
- A second console tab on one login no longer signs both tabs out.
- An address can be typed when address search fails or a road name has no district; several console messages, colour swatches, empty states and confirmations are clearer; a server job the host agent never picks up says so after 3 minutes.

## [1.6.1] - 2026-11-23

### Fixed
- Customer and partner apps: a saved server address (found after a domain move) that stops answering for this install at cold starts at least 24 hours apart, while the build's own address answers with the same `install_id`, is dropped, and the app starts on the build's address; offline, or when the build's address answers with a parking page or another install, the saved address stays. Both addresses are probed at once (one 4-second wait at most), only a JSON `/v1/config` with the install's id counts as an answer, and a move back to the build's own address clears the saved value.
- Windows apps: the window title and the exe's ProductName, FileDescription and CompanyName come from the brand at build time (`scripts/store_brand.py`, also run by `build-msix.ps1 -ApiBase`); 다해 is only the default. The title is written as `\u` escapes, so it no longer depends on the build machine's code page.
- Money: disconnecting a payment card is also refused while that gateway has checkouts that expired within the last day (a late payment still settles on them, `gateway_in_use`) or payments from the last year that can still be refunded (`gateway_has_refundable_payments`, new console text); before, clearing the card made those refunds and late payments fail.
- A PortOne payment or saved card on a TEST channel raises its own owner alert (rule `payment_test_channel`, "PortOne 테스트 채널로 결제가 들어왔어요", console label in Korean and English) and its own status check `test_channel`, instead of the stuck-payment alert and the `payments` check.
- Store builds: the partner iOS app takes its own Google iOS client id (new secret `PARTNER_GOOGLE_IOS_CLIENT_ID`) instead of the customer app's, which belongs to another bundle id and made its Google button fail; a partner build without Google sign-in warns in the build log, since App Review signs in to the partner app with Google.
- Money: a PortOne payment or saved card on a TEST channel whose key this server does not hold (channel keys are public, so any client can pick one) reads as failed and books nothing, and the saved card is refused (`portone_test_channel`); before, it was booked as paid with no money moved. The test-channel alert now says both causes, that testing with test keys is fine, and to delete the store's test channels in the PortOne console.
- Docs: OPERATIONS lists all 18 owner alert rules; the payments guide explains the test-channel alert.
- Money: a payment card in use cannot be re-saved onto another account (`gateway_account_changed`): another PortOne store, or a Toss secret key that cannot read that MID's newest payment. A new key of the same account still saves. Disconnecting PortOne while the server's env also holds PortOne keys is guarded unless the env names the same store, an open subscription charge blocks a disconnect, and demo payments no longer do.
- Docs and CI: the rebrand checklist no longer says the Windows window title and exe info need hand edits; `check-native.py` fails when the partner app could take the customer's iOS Google client id; the store review notes say both OSes need `GOOGLE_SERVER_CLIENT_ID`.
### Added
- `dahae update <tag>` (and channel updates) also replaces the host tools (CLI, job agent, systemd units, cron, compose) with that release's install.sh from the delivery repo, used only when it matches the release's cosign-signed SHA256SUMS; any mismatch stops the update before the backup. `dahae rollback` puts the previous version's tools back too and keeps the payout double-pay guard (now exit code 4 with its reason in the console).
- AWS template: a private S3 bucket for offsite backups (block public access, versioning, SSE-S3, 35-day lifecycle, kept on stack delete); the server role may only put, get and list in it, and backups and photo backups go there with no keys to type. The console backup card shows "AWS S3 (automatic)".
- The API signs offsite backups with the EC2 instance role (IMDSv2 token, session token signed, credentials refreshed before expiry) when no backup keys are saved and `BACKUP_S3_BUCKET` is set; the template's metadata hop limit is 2 so the container reaches it.
- AWS template: the system-check alarm e-mails the stack's Email through SNS (one "Confirm subscription" click), next to the auto-recover action. No disk alarm: the server has no CloudWatch agent.
- Console recovery card (System status > Server update): one-click rollback to the previous version (owner code, then the server approval code) and a secret key copy download (owner code; one download, recorded as kept off the server once the owner confirms it).
- `deploy/aws/launch.sh` runs from Git Bash on Windows: the AWS CLI gets Windows file paths and reads the Korean template as UTF-8. `--admin` now updates policies that already exist.
- Host tools: the rollback copy of the installer moves only when the images really change, so a weekly auto-update with no new release no longer makes the next rollback re-run the current tools, and an install-line re-run keeps the record one version back.
- Host tools: the installer and agent.sh are verified against the SHA256SUMS signed at exactly that tag; a channel is read as the tag it points at (its VERSION) and refused when older than the newest version the server ran. An installer without tools mode is never run as a refresh.
- Host tools: agent.sh is fetched and verified with the installer and kept beside it, so a rollback does not download it again (a moved `beta` branch no longer breaks it); in tools mode the agent is checked before anything is written.
- A tools refresh or tools rollback that fails after the app answers now ends with exit code 5 and a reason in the console instead of a bare failure or a false "ok"; a rollback with no previous version ends with exit code 6 and says so; other rollback failures point at `dahae logs`.
- After a rollback the weekly auto-update holds the rolled-back version until the channel moves to a newer one (`host/rollback-hold`); a manual update ends the hold.
- The console's key copy download no longer records the copy as kept: the owner confirms "Kept off the server" after the file was saved (`POST /v1/admin/host/jobs/{id}/kept`), and the one-time download mark and its audit entry commit together.
- `dahae keys-backup` seals only DATA_KEY and JWT_SECRET (what keys-restore reads) instead of the whole `.env` with the database superuser password.
- The idempotency record stores a DATA_KEY HMAC of the request body instead of a plain SHA-256, so the key copy passphrase cannot be guessed from the database or a dump.
- AWS backup bucket: the server role may only create objects (PutObject requires `If-None-Match: *`, which the API sends on role uploads), so a taken-over server cannot overwrite or delete existing copies.
- AWS template: `ExistingBackupBucket` (`launch.sh --backup-bucket`) lets a replacement stack read and keep using the retained bucket of a lost server.
- A role refusal (401/403) on the automatic AWS bucket reports `no_instance_role` instead of "wrong key".
- Console recovery card: the rollback approval shows the target version; closing the approval dialog, a job still running after the wait, and a job old server tools do not know each get their own message.
- `launch.sh` ends with the alarm e-mail confirmation step.

## [1.6.0] - 2026-11-22

### Security
- `url` 2.5.9 (RUSTSEC-2026-0592: stack overflow in `Url::origin()` on nested `blob:` URLs). Image builds always take the latest OS security updates (OpenSSL 3.5.9-r1 in the web image, glibc deb13u5 in the API image) instead of a cached upgrade layer.

### Added
- Domain move from the console. New server jobs `domain-check` (admin) and `domain-set` (owner code, then the server approval code), `heartbeat` and `host-approval-enroll` (owner; the server fills in the caller's id); `POST /v1/admin/host/jobs/{id}/approve` hands the approval code to the server, and `GET /v1/admin/host/jobs/{id}/output` returns a job's result (DNS check, enrolment address; capped at 64 KB). The new `dahae domain <new> [--yes]` backs up `.env`, sets `DOMAIN`, restarts api and web and checks `https://<new>/health` for up to 5 minutes; when the new address does not answer it restores `.env` and ends as rolled back (exit 3). Jobs the server cannot hold for approval now say why in their step text.
- Former domains keep serving: the API records the old domain as an alias when it starts on a new one, adds it to CORS, and answers Caddy's on-demand TLS question (`/internal/tls-ask`, never proxied). On a former domain every API, payment, app-link, sign-in, app and SEO path is served as before; only website pages get a 301 to the new domain. `GET /v1/admin/domains` lists the domains with the after-move checklist (values to copy), `PUT /v1/admin/domains/checklist/{id}` ticks an item and `DELETE /v1/admin/domains/{host}` (owner code) retires a former domain.
- App links take the store app ids: `android_packages` and `ios_bundle_ids` in `/v1/admin/app-links`. Empty lists serve the same files as before.
- Store builds read the home-screen name, launcher icons and colour from `{API_BASE}/v1/brand` (`scripts/store_brand.py`) and the app ids from the new variables `CUSTOMER_APP_ID` / `PARTNER_APP_ID`; `APP_LINK_DOMAIN` may list up to three hosts. The build stops when the server cannot be read (workflow input `brand_from_server` off skips it).
- Caddy: the web app manifests (`/site.webmanifest`, `/app/manifest.json`, `/admin/manifest.json`) come from the API, and the two app shells' `index.html` is templated (server-side includes), nothing else in the Flutter output.
- One-command AWS EC2 launch from AWS CloudShell: `deploy/aws/launch.sh` checks the release installer against its SHA256SUMS, pins it into the CloudFormation template, finds the default VPC's public subnet and creates stack `dahae-main`; `--admin` creates the two IAM policies for DODA's admin. Guide 10 starts with it.
- No domain yet: `launch.sh --domain auto` (template `Domain=auto`) opens the server on `<elastic ip>.sslip.io` with a real certificate; the owner moves to the real domain later in the console.
- Toss Payments as a payment gateway. PortOne and Toss Payments are both optional: an install may set up either one, or both, from the console, and customers (app, web, saved cards, subscriptions) are offered the methods of every gateway set up; with neither, payment stays unavailable. Each method goes to one gateway: PortOne when it has an API secret, a store id and that method's channel key, otherwise Toss Payments while its card is saved and its switch 사용: 토스페이먼츠로 결제 받기 is on (a card saved without touching it is stored on with live keys and off with test keys). New saved cards go to PortOne when it can save cards (`card_billing` or the `card` key), otherwise to Toss Payments when it has its 자동결제 pair. Off stops only new Toss payments and card saves. Only card is a saved-card tile (while a gateway saves cards); KakaoPay, NaverPay, Toss Pay and PAYCO are one-off payments on either gateway, and the web and Windows apps pay card in the window. Payments, refunds, saved cards and subscriptions always stay on the gateway their row names, and identity checks (PASS) stay on PortOne. The new console card 결제 (토스페이먼츠) takes the API 개별 연동 keys of the payment-window MID, an optional 자동결제 MID pair and an optional 보안 키; it has a test/live badge, the webhook address `/v1/webhooks/tosspayments` to copy, and an API key check per MID. The first save needs the owner code, like the PortOne card. The payments heading lists every gateway set up (결제를 받는 곳: …), PortOne first, with a test-keys mark per gateway; the two payment cards count as one setup step; Setup > Payment methods shows each method's gateway (card: where it is saved). A saved PortOne channel key can be cleared on its own (이 칸 지우기). A payment card with open checkouts, live saved cards or queued refunds cannot be disconnected (`gateway_in_use`). A PortOne payment or saved card on a TEST channel raises the stuck-payment alert (`portone_test_channel`). Setup steps: [payments setup §6](docs/guide/payments-setup.md#6-토스페이먼츠로-결제받기-단독-또는-portone과-함께).
- API: public `POST /v1/checkouts/{id}/toss-confirm` (called by the Toss success page), `POST /v1/webhooks/tosspayments`, `gateway` in the checkout intent, in `GET /v1/me/payment-methods/setup`, on each entry of `GET /v1/payments/methods` and `GET`/`PUT /v1/admin/payment-methods`, and `toss_payments_webhook_url` / `payment_gateways` in `GET /v1/admin/setup` (`payment_gateway` / `payment_gateway_mode` stay for older consoles). PortOne responses are unchanged apart from the added `gateway`. No migration. A method whose PortOne channel key comes from env without an API secret or store id is no longer listed; it could never be paid. `GET /v1/payments/methods` and `GET /v1/me/payment-methods/setup` take `?gateways=portone,tosspayments` (sent by current apps); without it Toss methods and Toss card saving are left out. Easy-pay methods now report `flow: checkout`. Saving a card when no gateway saves cards answers 503 `provider_not_configured` instead of trying PortOne.
- Privacy policy: 토스페이먼츠 is listed as a payment processor.

### Before going live
- Servers installed before this release: run the install line once more (same domain; browser SSH or AWS SSM Run Command) so the server gets the new job runner and `dahae domain`. Until then a domain move from the console ends as rejected. Then create the server approval code from the console.
- After a domain move, raise `min_app_version` only once store builds with the new `API_BASE` are live, and retire the old domain only after that. Naver's handling of several callback URLs and a PG's re-review of a changed site URL are not verified.
- Toss Payments: sign the 전자결제 contract (and 자동결제 for saved cards), then follow the console order in [payments setup §6](docs/guide/payments-setup.md#콘솔-순서): on a server that already takes payments switch 사용 off before the first save (test keys are stored off when it is left untouched, live keys on; with it on, every switched-on method without a PortOne channel key is offered through Toss at once), save test keys, leave on only the methods Toss approved, switch on and run the test-key checklist on Android, iOS and the web, refund the test payments, then replace all four keys with live keys and save with 사용 on.
- Older store apps (v1.5.1) open PortOne pages only, so the server offers them PortOne methods and PortOne card saving only. For store users to get the Toss methods, publish the new apps and raise the customer app's Minimum version.
- Servers that ran a pre-release build with the Toss Payments card: a card saved without touching 사용 is now on if it holds live keys (test keys: off). With 사용 on, methods that still have a PortOne channel key, and new saved cards while PortOne has a `card`/`card_billing` key, go back to PortOne. Right after updating check Setup › Payment methods and the Toss card: turn 사용 off, or clear those PortOne keys (이 칸 지우기).

### Changed
- Store app builds run on GitHub Actions (`store-apps`, manual: Android AAB on Linux, iOS IPA on macOS) instead of Codemagic; `codemagic.yaml` is removed. Setup: [guide 11](docs/guide/11-앱-직접-빌드.md).

## [1.5.1] - 2026-11-17

First published 1.5 release. The `v1.5.0` tag on the same code was never released (the release run stopped on a shell lint warning, fixed here); it contains everything below.

### Before going live
- Store app IDs are now `kr.co.dahae.customer`, `kr.co.dahae.partner`, and `kr.co.dahae.console` (were `com.malkkeum.*`), and the Naver iOS legacy callback scheme is `dahaenaver` (was `malkkeumnaver`). Set before the first store upload: the store app ID cannot change afterwards. DODA's Firebase apps must be registered with the new IDs.
- In the Toss sandbox, check that an EXPRESS payout comes back with `payoutDate` set to the day it was requested, and that Toss refuses a reused `refPayoutId` (the retry after a failed transfer relies on it).
- In the Toss sandbox, check the error Toss returns for a reused `refPayoutId` and for an `Idempotency-Key` replayed with a different body (neither code is in the docs; both are kept as "maybe sent", never as a decline, after a send without an answer), and whether `GET /v2/payouts/{id}` answers inside `entityBody` (both shapes are read). Also send one payout to a sandbox seller: the create body is now a list, as in the docs.
- After the first customer build that sends consents is published, set the customer `min_app_version` in the console business profile to that build.
- Ship the 1.5.1 partner app with this server and then set the partner `min_app_version` to 1.5.1: older partner builds do not send the reschedule request they showed, so the server answers their reschedule confirm with `reschedule_changed` until the pro updates.
- PortOne and Toss live keys are entered by the owner in the console setup screen (they are never shipped in the release).

### Added
- AWS deployment kit: `deploy/aws/dahae.cfn.yaml` launches one Seoul server from the AWS console (Elastic IP, encrypted disk, IMDSv2, daily snapshots kept 7, auto-recover alarm, GitHub deploy role), `deploy/aws/deployer-iam-policy.json` is the least-privilege policy for the client's deployer user, and guide 10 walks a non-specialist through it. Each release attaches `dahae-aws.yaml` pinned to its `install.sh`.
- Automatic AWS deploys: `.github/workflows/deploy-aws.yml` runs `dahae update <tag>` (or `dahae rollback`) on the client's server through AWS SSM after the stable release, approved in the `doda-aws` GitHub environment, then checks health and version. It uses OIDC (no AWS keys) and skips cleanly until the environment's variables are set.
- Easy cloud install (no terminal): the install page makes the setup code in the browser and shows it on screen before the server is created; it offers a `#cloud-config` form, a `#!/bin/bash` form for Lightsail, Google Compute Engine and Naver Cloud, and a one-line browser SSH form for providers with no paste field. The page also asks for Ubuntu 24.04 and the firewall ports before it makes the file. Installs can report success or failure to an optional ping URL (`MALKKEUM_NOTIFY_URL`). The page is published as `dahae-install-page.html` in the delivery repo.
- Console "지금 업데이트" (update now) button on the ops screen for the owner, with the owner code for each press; the recent server jobs and their state are listed under it.
- An expired setup code (right code, past its seven days) now says so in the console and asks the owner to ask the developer or installer for a new one (HTTP 410 `setup_code_expired`). A wrong code still says it is not right.
- Setup codes last seven days (was two hours), so the owner can finish DNS and signups first.
- Guide 9, 클라우드별 설치 (Install by cloud provider): paste field, firewall, static IP and click path per provider. Provider screen names not yet checked on a live console are marked 확인 필요 (to be confirmed).
- Follow-up, not done yet: `dahae domain` to change the domain, the console keys backup download (a developer still runs `keys-backup`), and a console roll back button (the API has no rollback job or approval step yet).
- Owner copyright notice: every app shows "다해 소프트웨어 © 2026 Eric Wijesinghe. All rights reserved." on its open-source licenses page (partner and console get the entry, console also shows the line under the menu), the Dahae license is in that page, the website footers credit the software, and the Windows and macOS copyright fields name the owner. Owner setting: none; the text follows NOTICE and is checked in `scripts/ci/check-native.py`.
- Cleaner verification: a pro can be approved as active only when the console checklist is complete (ID, tax type, experience, emergency contact), recorded with the audit row; the console person screen has an employee profile (photo, bio, employment type, encrypted emergency contact, hire date). The emergency contact is encrypted at rest and every view is logged. Not yet included: the partner app does not show the verification status or checklist.
- Owner account (내 계정) for the console: one owner per server, claimed or handed over with both authenticator codes; owner-only actions need a fresh code each time; recovery codes re-issue, SMS alert number, password change, sign out everywhere; server-issued one-time reset (`api owner-reset`) after a lost second factor.
- Home categories are server data: `service_groups` (moving, living, appliance, disinfection) with `services.group_code`. `GET /v1/service-groups` returns them in order with a derived HOT/N badge; the owner edits title, order, icon, members and chooser config through `PUT /v1/admin/service-groups/{code}` (audited). Quote answers carry the chosen `home_type` (원룸·투룸, 아파트, 빌라·주택), validated on input.
- Customer app counts services: 가전·가구 cleaning (aircon, sofa, mattress) and window cleaning pick an amount per option with −/+ steppers, and disinfection (방역·소독) picks each treatment once; the total and duration update live, two or more items get the multi-item discount, and checkout, booking detail and the booking confirmation list the counts (for example "벽걸이 1 · 스탠드 2").
- Customer app: move-in / move-out starts with the new-build or existing-build question and a home-size question (원룸·투룸, 아파트, 빌라·주택, each marked 예상 견적); the chosen home carries into the quote, whole-home asks the home first, the 견적 방식 page is folded into the review (six steps), the floor question appears only without an elevator, and required-question errors show only after "다음".
- Customer app: theme choice is a sheet with light, dark and system options and a check on the current one; phone numbers show as 010-1234-5678 through one shared formatter; notice rows and the notice detail show the posting date (server sends `created_at` on `/v1/content`).
- Customer app: the PICK tab shows popular services and the newest reviews, reviews have a full list (후기 전체 보기) with star icons and report in an overflow menu (`GET /v1/public/reviews`); the web splash goes once the home has data and never blocks taps, and the web build preloads the Korean font so date pickers show no boxes.
- Service scope (서비스 범위) covers whole-home, window and pest-control/disinfection services; new 3D icons for the three services; SEO keyword pages for whole-home, window and disinfection.
- Local database and photo backups are sealed with the offsite format (MKB1, AES-256-GCM from DATA_KEY) and no plaintext dump is left on the server disk once sealing succeeds (on a seal failure the plaintext is kept, the backup reports an error, and update, rollback and restore stop); restore opens them and removes the opened copies afterwards. Backup file writes are atomic (`.part` then rename). `dahae keys-backup` asks the owner to type a confirmation in a terminal that the sealed key copy is stored off the server (recorded as `KEY_ESCROW_AT`; `--yes` never records it). The console checkbox for this is not built yet. Safe default: the console has no live-payment switch yet, so the offsite gate before live payments is not enforced.
- Owner can queue server jobs (backup, update, update-skip, channel, restart, schedule) from the API: each accepted job is one file in the server job inbox with owner TOTP on the request and a double click queues one job; live state (queued, running, ok, failed) is read back from the server's status files as capped text (`/admin/host/jobs`).
- Renewal calendar (갱신 일정) in the console: domains, old-domain aliases, hosting, store and SMS accounts, storage, and the yearly keys check. The owner gets an SMS 30 and 7 days before each date; the keys check follows the last successful upload test.
- Server job runner (`deploy/agent.sh`, root) is installed and started by the installer on new installs and updates (systemd path, service and timer units). It runs schedule, update, update-skip, channel, restart and status jobs; a stable update waits 24 hours after a new digest is first seen; live progress is served read-only at `/ops-progress/<token>` for 10 minutes after a job ends; `dahae setup-code` expires after 2 hours (`--renew` gives a new code); `MALKKEUM_ANSWERS` installs without questions.
- Owner activity log (활동 기록): newest first, filter by person, kind and day; owner only (`GET /v1/admin/audit`).
- Keys bundle: the owner downloads DATA_KEY and JWT_SECRET sealed under a server-generated passphrase, and proves
  it opens with an upload test (owner TOTP on each request); `api keys-open` prints the two keys for restores.
- Maintenance mode is set in the owner's rules (점검 모드, message included) and read by the apps from `/config`. While it is on, the apps show a banner, customers cannot submit a new booking, and the API refuses new bookings only: direct and quote bookings, waitlist accepts, subscriptions and new booking checkouts. Cancellations and payments on existing bookings stay open. If the API is down, the website shows a static maintenance page instead of a bare 502.
- Owner settings registry: business limits, marketing cap, points cap, quality window and ops alert thresholds are read from the database (env is the seed), validated, and audited on every change.
- Owner console: app link values (Android signing fingerprints, Apple Team ID) can be saved and checked under the setup screen's "앱 링크" card. Saved values override the `ANDROID_CERT_SHA256` and `APPLE_TEAM_ID` server settings, which remain the fallback.
- Console "알림 문구" screen: edit the push and inbox text of each customer and cleaning-team notification in Korean and English, with a preview and restore to the built-in text. Only the placeholders listed for each notification (booking number, business name) can be used.
- Console: 탈퇴·개인정보 요청 screen. Staff find a customer by phone, download the customer's data as CSV, and see every request's outcome. Deletion is admin-only and needs the phone typed again; each request is recorded (migration 0157).
- Console setup: a PortOne cash receipt switch (off by default, saved value beats the env default). Changing Toss payouts needs the owner's TOTP in the same request. Services that need a developer's first-time help are badged, and guide cards reserve screenshot slots.
- Console catalogue: add a new service (code, name, fixed price or quote), archive one by switching it off, edit peak-hour surcharges and quality thresholds, edit a subscription's cadence, day and start time, and load or remove sample data (removal needs the owner's authenticator code).
- Customer app: guests see how a booking works on the Bookings tab and the FAQ and terms on the Chat tab (chat still asks for sign-in). The welcome offer and the referral amount show before sign-in, and a quote in progress is kept on the device across restarts.
- Public `GET /v1/public/offers`: welcome offer, sign-up coupons and referral amount for guests, cacheable for 5 minutes, no user data.
- Customer booking cancel sheet (quote and fixed-price bookings): shows the server's fee tier, fee, refund and payment method, a link to the cancellation and refund policy, an optional reason, and a confirm button that states the refund amount. Booking detail shows the full address with district; the calendar header shows the full year and an empty day says 이 날은 예약이 없어요.
- Console home tiles (상품 묶음): the four home groups (titles in Korean and English, order, picture, shown or hidden, member services, and the move-chooser questions) are edited in the catalogue under a new tab, stored in `service_groups` (migrations 0224 and 0225) and served at `GET /v1/service-groups`.
- Console catalogue: counted-pricing services (수량 선택) are edited as options with a display name, minutes and price, add, remove and reorder, a per-option maximum, a two-or-more discount, and a live price preview. Each option keeps a fixed id, so renaming it leaves its add-on art and add-on link in place.
- Console sidebar: each entry shows its own icon (the icons had shifted by one row).
- Server logs: Caddy writes a redacted JSON access log (14 files of 10 MB), container logs keep 14 files of 10 MB, and an optional Uptime Kuma monitor starts only with `COMPOSE_PROFILES=monitoring`. The edge rate limit on `/v1/auth/*` is not in place (the stock Caddy image has no rate-limit module); see docs/DEPLOY.md.

### Changed
- Peak surcharge can apply to fixed-price and subscription visits, matching quotes. Owner setting `apply_to_fixed` in the peak-pricing tab, default off, so no live price changes until the owner turns it on. When on, the surcharge is part of the list price and flows through three places: the coupon and subscription discount apply to the surcharged price (percent discounts also discount the surcharge, and coupon minimum spend sees it); partner payout gross uses the surcharged price; subscription MRR and recognized revenue keep the base plan price and do not include visit surcharges. Quotes always show the surcharge. Stored settings saved before the switch existed load with it off.
- Public write routes have their own per-IP budgets and body cap: error reports and analytics batches (120 requests a minute, 64 KB body), address search (120 a minute per IP, on top of the per-user cap) and the Toss webhook (120 a minute). Owner setting: none; the limits are fixed in code. A pro no longer sees the detail of a job another pro has already claimed. A cross-owner authorization test covers the bookings, chat, cases and partner job routes.
- Daily PortOne payment pull (`PAYMENT_DIFF_INTERVAL_SECS`, default 3600): runs after 03:00 KST, diffs the previous KST day's PortOne payments against checkouts and payments (window padded by one hour at each end), logs each mismatch, and raises the owner's `payment_mismatch` alert (on by default, toggleable in the console alert settings). Checkouts paid at PortOne but unfinished after 24 h now raise `payment_stuck` and get a fulfil retry; the retry stops after 30 days.
- Payment methods are offered to customers only when an admin has switched them on and their PortOne channel key is configured (a wallet without a key no longer appears in `GET /v1/payments/methods` or starts a checkout, and a checkout is never created with a missing key). The admin payment-method list cannot be saved empty (`payment_methods_empty`). A blank channel key counts as missing. The admin list reports `configured` per method, and the console marks a switched-on method that has no channel key.
- Tax-invoice requests are cancelled when their payment is refunded in full, in the app or in the PortOne console. An open request not yet exported is cancelled. A request already exported or issued stays in the owner queue and writes an audit row (`tax_invoice.refund_needs_cancel`); the owner must cancel it on 홈택스 (수정세금계산서). The console does not flag these yet. A partial refund leaves the request open. Owner setting: none (automatic, no default to change).
- Partner payee identifier for the 지급명세서 (주민등록번호 or 사업자등록번호): collected on the employee profile (`PUT /v1/admin/pros/{id}/profile`, field `payee_identifier`), stored encrypted with its own AAD (migration 0375), shown only masked, and revealed by `POST /v1/admin/pros/{id}/payee-identifier/reveal` with a fresh step-up, audited in the same transaction. Entered on the console profile tab (masked afterwards; the owner gets the consent wording in docs/guide). Collection at onboarding is deferred until the verification checklist (WP-18) lands. Owner setting: none; the base-of-withholding decision stays open until the accountant answer is recorded in docs/finance-tax.md (the current base is unchanged: payout amount after the platform fee).
- Per-person amounts CSV for an outside payroll service (`GET /v1/admin/finance/export/payroll`): one row per person with paid count, gross, income tax, local tax and net, plus a total row. Employees are included with their amounts; no payroll is calculated in the system. Owner setting: none.
- Partner quality: the score, status, five categories and up to three tips are readable by the owner (`GET /v1/admin/pros/{id}/quality`, score and status on each row of the console partner list) and by the partner (read-only card under More, `GET /v1/partner/quality`). No-show reassignment skips quality-paused partners and, when the training gate is on, partners missing a required module, and refuses with `quality_paused` or `training_required` when nobody else qualifies, and the console shows that reason in plain Korean. No owner setting added; the gate follows the existing quality pause and training gate settings.
- Business KPI alerts (OPS-2, OPS-8, OPS-14): three owner-toggleable rules (on by default) fire for confirmed bookings with no pro or team older than 24 hours, a same-day cancel rate over 30% with at least 5 bookings, and the quarterly VAT filing reminder 7 days ahead. Thresholds are in 설정 > 운영 (`unassigned_alert_hours`, `same_day_cancel_alert_pct`, `tax_deadline_remind_days`). The dashboard and status page show a 예약 흐름 card: median hours from booking to assignment, bookings with no pro for over 24 hours (visits from today on), today's same-day cancellations, and no-show rate per service over 30 days. A failed read shows the card as unavailable and does not block the page. The unassigned rule ignores past visits, and a failed business rule is logged and skipped so the other owner alerts still run. Open items: withholding (원천세) reminder not built; VAT dates are the corporate quarterly months (individual general taxpayers mainly file 1·7월), to confirm with the tax adviser before making the months a setting; per-pro cancellation counts (OPS-14) not built yet.
- Database point-in-time recovery (engineer path, optional): pgBackRest WAL archiving to S3-compatible storage with its own cipher (`deploy/wal`, `WAL_ARCHIVE_MODE` off by default), weekly full base backup script, `pg_stat_statements` loaded on every database, restore leg in `scripts/ci/backup-drill.sh` (`WAL_DRILL=1`). Recovery point objective is about 5 minutes once archiving is on, 24 hours before. Owner setting: none yet; the restore step belongs to the setup wizard.
- Customer signup collects the required consents (terms, privacy, overseas transfer) before the code is sent, and the server refuses to create a new account without them (`required_consent`). Each grant is stored with the policy version and time. Marketing is a separate optional tick. Safe default: required consents on, no settings to change. Social sign-up (Kakao, Naver, Google, Apple) asks the same required consents, and the social buttons stay off until they are ticked. Release gate: before this customer build ships, set the customer `min_app_version` in the business profile (console) to the first build that sends consents, so older builds are asked to update instead of failing signup with `required_consent`.
- Audit and consent records are append-only (migration 0320): the database refuses edits and deletes. Refunds, payout reveals and finance exports write their audit row in the same transaction as the action.
- Account deletion: a finished booking (completed or cancelled) loses its street address, answers, visit notes and household profile, keeping the district, size, dwelling type, amounts, dates and status for the 5-year record; open bookings are cleared by the hourly purge once they are completed or cancelled.
- Team members invited by a partner wait for the platform owner's approval before they see customer addresses or get jobs (new `pending_approval` state, `POST /v1/admin/team-members/{id}/approve`, approvals audited). Existing active members are unchanged. Owner setting: none; the approval is a console action.
- Server installer hardening: `ufw` turns on only after a confirmation (22, 80, 443 open), fail2ban bans SSH brute-force attempts for 1 hour, unattended security upgrades are on, and SSH password login can be turned off when a key is present. Owner decisions: firewall on or off (default off without a terminal answer), SSH password login off (default kept on until confirmed). A rising count of banned SSH addresses sends a failure ping to the heartbeat URL (`dahae alert ssh`).
- Partner app Windows store metadata uses the 다해 name: pubspec, `build-msix.ps1` defaults, and the executable's CompanyName and LegalCopyright all use the placeholder `Dahae` (publisher `CN=Dahae`) until the real Partner Center values are put in `scripts/store/msix.local.psd1`. Test certificates are now kept per publisher. The README now covers run, test, build and store steps. The app ID `com.malkkeum.partner` is unchanged pending the owner's decision.
- Owner console v1 distribution (proposed, owner sign-off pending): the console would ship as an installable web app at `/admin/` (Edge, Chrome, Android, iPhone). Install steps and offline test list in `docs/store/console-pwa.md`; device verification not yet run. No store listing or desktop shell yet. APPS-2 stays open until an Android install is tested.
- Consultation chat: customer and partner messages now push staff devices, at most once per thread per minute.
- Saved-card billing keys are stored encrypted at rest; existing cards are sealed at the next server start, and one card per key is enforced on a keyed digest.
- Payments: a cancellation made in the PortOne console now updates the booking's refunded amount from PortOne, and opens a staff payment-dispute case on the booking (once per provider transaction). Queued refunds ask PortOne to cancel only while the balance is still the amount.
- Partner job acceptance no longer waits on required training modules by default. Owner setting `training_gate_enabled` (운영 규칙, 파트너 품질, default off) turns the gate on; with it on, a published required module without completed progress blocks accept. Safe default: off, because partners have no way to publish or complete training yet.
- AI assistant: phone numbers and e-mail addresses from customers and staff are masked before the message goes to the model; a failed model call is recorded as an `error` outcome that spends no reply cap and opens no complaint case, but at most 6 per chat per hour and the shop's daily cap in total, and the console inbox shows an outage notice while calls keep failing; a reply that states a won amount (Arabic or Korean numerals, `₩`, `KRW`, `won`), refund or discount not found in the shop data or booking is replaced by the staff handoff line.
- Catalogue: counts pricing for aircon, sofa, mattress, window and disinfection (several units per booking, `counts` and `unit_counts` in the API, multi-item discount); whole_home quote; prices are placeholders the owner edits in the console; old mattress bookings and subscriptions move to counts (migrations 0230-0233)
- Console quote desk shows customer answers in Korean labels (home type, cleaning type, building, layout, floor, add-ons) instead of raw codes, and the estimate breakdown adds the peak surcharge and VAT lines so it adds up to the total; inbox card previews read 견적 카드 · amount and 예약 요청 카드. Staff inbox rows show the customer's name (or 이름 없음) and phone (010-1234-5678).
- Partner app: review reply button hidden until replies ship; sign-out asks for confirmation; version row reads the installed build (PackageInfo); job detail and job cards show aircon add-on counts for older bookings (e.g. 벽걸이 1 · 스탠드 2).
- Console payment cards lock after save: the owner unlocks with an authenticator code (5 minutes), the first save of the PortOne card needs that code, and saved secrets and channel keys show only a mask. Billing and cash receipts have their own channel slots (card billing, cash receipt). Existing installs keep working: billing falls back to the saved `card` channel key and cash receipts to the payment method's channel key until those slots are filled. Account deletion stops, with a retryable error, while a saved card cannot be revoked at PortOne because the API secret is missing.
- Finance has one revenue and fee definition: the VAT export and the console dashboard revenue tile now read the same aggregate as the finance summary, so held settlements are left out of VAT and refunds use the summary's cancel-date basis. Partner, service and payout-bearing finance series (summary, series, partners, services) are admin-only; consultants get 403. Dashboard revenue is the last 30 KST days including today.
- Completing a job requires the arrival check-in first; the owner can complete without one by giving a reason (audited as `check_in.override`), and team members check in and out on their own jobs (`/v1/member/jobs/{id}/check-in`, `check-out`). Check-out is allowed only on an assigned job on its visit day; the customer's app gets a live update on both. The no-show scan skips jobs with a member check-in. The partner app shows the check-in and check-out card on the team member's job, and asks the owner for a short reason (up to 200 characters) when completion is refused for a missing arrival.
- CI: PortOne webhook tests (valid, forged, tampered, stale, replayed) and Toss webhook test added; Dart files a pull request changes must pass `dart format`; install e2e also runs on backend changes.
- Staff invites and password resets now use a one-time 6-digit code sent by SMS (or copied by the admin), valid 24 hours, single use, locked after five wrong tries; consultants can invite consultants only.
- Customer app: guests see the quote price before the address step without signing up; sign-in is asked only when they book, and the service detail shows the price-first line.
- Customer app: guests get the sign-in sheet with a reason for each protected action (chat, account, booking), member-only menu rows show a sign-in hint, the notifications screen shows only notices, and a nameless new account opens the name step after signing in from the sheet.
- Release hardening: release tags must point into master, the image and delivery jobs run in protected
  environments, every action is pinned to a commit, and the installer's SHA256SUMS is cosign-signed. An
  ed25519-signed installer manifest and a cloud-init install page are published with each release.
  Not done yet: a dispatch-driven release that replaces `scripts/release/build-all.ps1` and its
  `PASSWORD.txt`, and an Android-signing environment. Both still run locally.
- Customer and partner apps take the business colour and logo from the business profile, keep the last good copy for offline start, and the console warns when white button text would be hard to read on the chosen colour.
- Server installer: stricter domain and email checks, and settings values can no longer split `.env` lines.
  A root job runner (`deploy/agent.sh`) checks queued server jobs before running a fixed command.
- API JWT library upgraded from jsonwebtoken 10.3 to 11.1; token formats, verification rules and the Apple client secret are unchanged.
- Customer bookings, notifications, wallet points history and payment history, and partner quotes
  page through their lists on scroll (with a bottom loader and retry on error) instead of showing
  only the first 50 rows; the points ledger has a paged `GET /me/points/ledger` endpoint.
- SMS and AlimTalk to customers, partners and reminders now go through the notification outbox: a provider outage is retried with backoff, and a text that fails 8 times is dead-lettered, counted on the console's outbox card and raised as an owner alert. OTP codes stay inline with one quick retry.
- Website seller details (상호, 대표자, 사업자등록번호, 통신판매업 신고번호, 주소, 연락처, 호스팅 제공자, 개인정보 보호책임자) are written into the HTML by the server (Caddy includes `/v1/public/seller-info`), so they are visible without JavaScript; the JavaScript fill and the `build_legal.py --brand` bake are removed.
- 정산 내역 CSV (`/admin/finance/export/settlements`) ends with a 합계 row; KST month edges and totals covered by tests.
- Hardening: new encrypted values carry a version prefix and are bound to their column (old values still read); login codes use `OTP_PEPPER` when set; no-show cases are unique per booking; reviews reaching the report threshold are queued for staff, not hidden; reading partner quotes no longer changes them (a timer closes stale ones); setup code kept out of the structured log.
- Partner schedule: accepting a job, or assigning it to a team member, is refused with `schedule_overlap` when it overlaps another live job of the same pro or member on the same visit date (window = start hour plus the estimated minutes, one hour when unknown). Claims per pro are serialized so two overlapping accepts cannot both win. The same check now covers no-show reassignment, preferred-partner auto-accept on subscription visits, and customer reschedules of an accepted job (refused with `schedule_overlap`, the move is rolled back); a job already taken by another pro reports `already_taken`. The partner app shows the conflict in Korean and English.

### Fixed
- Subscription visits: a visit moved to another arrival window tells the customer (`subscription.visit_moved`); a day with no free window tells the customer and staff (`subscription.visit_unplaced`, `subscription.capacity_full`). Notices are sent once, when the visit is planned.
- Tax-invoice CSV export (`/admin/finance/export/tax-invoices`) marks each request exported in the same transaction and skips requests already exported, so a second export is empty. A new owner-only `POST /admin/finance/export/tax-invoices/re-export?confirm=true` sends the same rows again without changing exported_at and writes an audit row.
- Cash receipts: a failed local write after a receipt is cancelled at PortOne is no longer discarded; the receipt is never cancelled at PortOne twice, and it is counted as needing a check in the ops status JSON. A provider refusal of a cancel is retried by the reconciler, up to five times with growing gaps. Cash receipts stay off until the owner enables them after the PortOne sandbox check. Console display of the new count is not built yet.
- Day-before visit reminders are claimed in SQL (oldest visit first), so a busy day no longer starves later bookings; advertising pushes that reach the notify path are held in the outbox 21:00-08:00 KST and sent at 08:00 (SMS campaigns are already gated by quiet hours at send time) (quiet hours are fixed by 정보통신망법, no owner setting).
- Checkout: the checkout and virtual-account deposit screens show the amounts the server computed (the price to show and the amount to deposit after points and coupons), and the deposit screen names the bank (for example 국민은행) instead of PortOne's bank code. The dev payment fake issues its virtual account at `KOOKMIN`, PortOne's real code, so demos show 국민은행.
- Rewards: referral, cashback and welcome points are worked out on the price after discounts.
- Subscriptions: charges settle, retry and hold capacity safely; a stored charge on a skipped or cancelled visit is settled and refunded; a paused subscription releases its planned seats; a failure shows the real reason (a slot that fills after the card was charged refunds it and says so, `subscription.slot_full_refunded`, owner-editable) and a visit with no retry left is marked missed; creating a subscription sends an idempotency key, so a retry cannot make a second one.
- Scheduling: quote deposits and pro-confirmed reschedules run under the pro's schedule lock with the overlap check, a deposit is refused for a pro whose offers are paused, and the partner banner shows the slot a reschedule asks for. A pro can no longer confirm a reschedule once the booking is cancelled or completed (`booking_closed`); the job stays where it was and the customer is not told it moved.
- Uploads: the purge keeps photos that completion reports, reviews, logos and content still name; an upload row is committed before its file is written, and a failed write removes both.
- Privacy: overseas transfer consent can be withdrawn in 동의 관리 (push and the AI chat stop with it, and staff chat pushes then carry no customer text). After a policy version change, a customer whose overseas consent was given for the older text is asked again (`reconsent_required`) instead of push and the AI chat quietly switching off. The data export covers every section that holds the customer's data, and a saved card's billing key is revoked at PortOne before the card is removed.
- Server operations: restore clears the schema first; re-running the installer with a stopped database updates it; the rollback image is kept; the update job has its own longer timeout and the job lock waits as long as an update may run; photo archives over 5 GiB upload in parts. A failed database or photo offsite upload shows on the status page and raises an owner alert (`backup_offsite_failing`, `backup_uploads_failing`, on by default). The previous release can still queue refunds and reset staff passwords after this release's migrations (0470, 0471). Migrations 0472 (`toss_ref`) and 0473 (`owner_not_sent_at`, `toss_memo`) are not understood by 1.4: rolling back while a Toss payout is failed with the owner's not-sent, or requested or sent after a send with no answer, could let a cancel refund a job Toss may still pay, or re-send it under a new key. `dahae rollback` now refuses while any such payout exists (or when it cannot check) and says how many; settle them with the status check in the console first.
- Payouts: a Toss 401 or 403 is no longer taken as a payout decline; a payout at Toss blocks booking cancels, staff case refunds and card changes only while money may be in transit (a case refund on a job in a batch nobody has sent takes the job out of that batch first); only an ambiguous Toss send blocks a manual fail. An ambiguous send (no answer from Toss) is settled by the status check when Toss lists it, or by the owner's not-sent confirmation (authenticator code) after checking the Toss dashboard; a send missing from Toss's list stays ambiguous. The owner is alerted when a Toss payout has had no answer for 30 minutes (`payout_unconfirmed`, on by default). After Toss itself reports a transfer failed (no money moved), the retry is sent with a new `refPayoutId` (migration 0472), since Toss refuses a reference it has seen; an ambiguous send keeps its reference.
- Payouts: a refused re-send of a Toss payout that had no answer before (or after the owner's not-sent) no longer marks it failed or changes its key and `refPayoutId`; it stays "maybe sent" for the status check or the owner, so a retry can never pay twice. After the owner's not-sent the batch is kept as it was until Toss settles it: its bookings wait to be cancelled, and the memo of the first send is reused (migration 0473). A refused Toss lookup (payout list or one payout) counts as "Toss did not answer", so the status check and the not-sent confirmation stay open. A Toss payout lookup answered inside `entityBody` is read, and so is a wrapped seller answer. The payout create body is sent as a list, as the Toss docs show. Owner setting: none.
- Payments: a tax-invoice request waits for the checkout to settle and is refused once paid; saving the PortOne card keeps the env webhook secret and channel keys; the console explains `checkout_not_open`.
- Apps and console: partner job actions run one at a time, so a second tap cannot send accept twice; a campaign send creates and schedules in one replayable call, so a retry cannot send twice; the connection test runs on a locked card with the saved values without a second owner code; the setup guides name the real check buttons and say where the Toss webhook goes.

### Security
- Every staff role must enrol TOTP before sign-in; customer phone lookup, search and export are admin-only; customer export, deletion, bank-detail reveals and payouts need a TOTP step-up within five minutes (`POST /v1/auth/staff/mfa/step-up`; the console asks for the code and retries). Staff without a second factor get no session refresh. `STAFF_MFA_REQUIRED=0` is refused outside `DEV_MODE`.
- Live-event sockets open with a 30-second, single-use ticket from `POST /v1/realtime/ticket` instead of the access token in the URL, so the long-lived token no longer reaches proxy and access logs. The old `?token=` form still works for one release. Silent sockets are pinged every 25 s and closed after 60 s without an answer.
- Sign-in and staff: the store-review login can be switched only by the owner; finance exports need a live admin and a fresh step-up (the console asks for the authenticator code); the copy-reset path needs an enrolled second factor and an admin-given phone reset needs a second factor; deactivating a staff member ends the session; the deprecated socket token checks the session epoch. Sign-in code sends are watched hourly (`otp_volume` owner alert at 3,000 an hour) with a hard ceiling at ten times that, and `sms_required` has copy in both languages.
- Sign-in codes: the hourly ceiling now bounds all SMS spend; past it every number gets the same refusal, account or not, so the answer no longer reveals which numbers have an account, and the owner alert says codes are paused for everyone until the hour rolls over. The per-network cap is 1,000 codes an hour for an IPv4 /24 (carrier NAT) and stays 300 for an IPv6 /64. The store-review fixed code signs in only the review customer account: it never opens a partner or member session or binds a phone, and once a pro, team member or staff member holds the number it gets a real SMS code.
- Sessions: sign out everywhere (`POST /v1/auth/logout-all`) for staff ends the access tokens and socket tickets at once, like the owner's sign-out; customer, partner and member sockets close within a minute once no signed-in device is left (sign-out everywhere, account deletion, partner deletion, team-member removal, which now revokes the member's refresh tokens), and their unspent socket tickets are refused. The deprecated `?token=` socket uses the epoch of the token it checked.
- Personal data in logs: phone numbers written with spaces or mixed dashes and spaces are redacted in reviews and error reports; the edge access log drops query strings and keeps 3 months, the documented retention rule.

## [1.4.0] - 2026-11-13

### Added
- 다해 (Dahae) brand across the apps, console, website and store material: design tokens, 3D icon set,
  new home, bookings, chat, booking flows and More tab; remaining design gaps closed (white flow canvas,
  banner art card, address sheet with search, teal brand word).
- One-command installer with the `dahae` CLI: preflight, signed images (cosign keyless), restore,
  uninstall, update channels, rollback-safe migrator, arm64 images, `www` redirect.
- Install end-to-end test (tar mode, wizard, restore, smoke, uninstall), upgrade path from an older
  installer, and a WSL harness.
- Owner console as a sideloadable Android APK with a first-launch server address screen.
- iOS release hardening (web credentials, per-app signing, IPA checks).
- Crash and error reports from the customer and partner apps to the API's own `client_errors`
  (no third-party SDK), declared in the store privacy answers and iOS privacy manifests.
- Durable notification outbox and a replica-safe background job runner with per-job health; the console
  status page shows each job's last success and flags stalled ones.
- Durable refund queue: a compensating refund that fails is retried with backoff and alerts the owner;
  customers see "refund in progress" until it lands.
- Cursor pagination (`X-Next-Cursor`) on long lists; the console, partner and chat lists load more on
  scroll.
- Repository guides: CONTRIBUTING, SECURITY, CODEOWNERS, issue and pull request templates, `.editorconfig`.
- Website: canonical and Open Graph / Twitter metadata, JSON-LD (`LocalBusiness`, `Service`, `WebSite`),
  self-hosted font subset, legal-page revision history, business details baked in on request
  (`scripts/build_legal.py --brand`).
- `scripts/local.env.example`: machine-specific tool locations, read by `scripts/env.sh` and the
  PowerShell release scripts.

### Changed
- Korean and English only. Twelve more languages are archived in `archive/i18n-extra-languages` with
  restore steps; accounts that used one read English.
- CI runs on GitHub-hosted runners only; the Rust and Flutter toolchains, actions and base images are
  pinned; cargo-deny, image scanning and SBOMs gate every release, and a tag publishes nothing unless CI
  and the install end-to-end test pass on it.
- Hardened compose stack (read-only filesystems, dropped capabilities, resource limits), working offsite
  backups, a copy of the encryption keys and alerts on failed unattended jobs; strict website CSP with no
  third-party hosts.
- Smaller apps: the Korean font subset (Dahae Sans) cuts fonts from 7.6 MB to 2.9 MB per app.
- A failed refresh keeps the data on screen with one notice instead of a blank error page; the partner
  app opened without signal starts from the last saved profile and catches up when the connection returns.
- The website hero loads a smaller three.js build only after first paint, and never with reduced motion.
- Documentation states RPO/RTO and how to keep `DATA_KEY` safe.

### Fixed
- Payments: each PortOne payment is bound to one checkout; idempotency keys are scoped to the verified
  user and reused per action, so a retry after a lost reply never charges twice; a confirm that never
  answers waits and resumes for the same account only.
- Cancellations refund once, under the booking lock, against the provider's cancellable balance; saved-card
  charges (tips, waitlist, deposits) go through PortOne billing; money actions check the live staff role.
- Abuse and privacy: durable sign-in lockout and rate limits, review report quorum, EXIF stripped from
  uploads.
- Sign-out clears the previous account's data, pending payment and live connection.
- Payment races: a deposit settled for a booking another checkout already confirmed is refunded.
- Installer security: non-superuser API database role, restore guards, `.env` permissions; Caddyfile
  parses on real servers.

### Removed
- Hardcoded developer-machine paths and account names from scripts and install guides.

## [1.3.0] - 2026-11-12

### Added
- Store readiness: privacy manifests, Data Safety answers, predictive back, native symbols, store
  screenshot pipeline and a single rising build number.
- Complete account deletion with Sign in with Apple revocation and server notifications, Kakao and
  Naver unlink.
- 전자상거래법 seller details in the customer app and website footer; hosting provider field.
- Points wallet, payment history and receipts; guest mode and personalised feed.
- Current-location address lookup behind location-terms consent.

### Fixed
- Strict CSP for the console and web app (no Google hosts).
- Large-table migrations rebuilt with `CONCURRENTLY` and `NOT VALID` + `VALIDATE`.

## [1.2.0] - 2026-11-12

### Added
- Operations screens, staff MFA and lockout, booking policy, tax exports, partner and console
  improvements; public API contract (`openapi.json`).

## [1.0.0] - 2026-11-11

### Added
- Setup wizard with encrypted integration keys and connection tests; first-run owner account.
- Single-domain deployment (Caddy: website, console, API), installer, backups and weekly updates.
- Website with live prices and legal pages; store listings and generated screenshots.
- AI-assisted support replies, reviews, referrals, demo data, finance dashboard, offsite backups,
  customer web app (PWA), native social sign-in and push.

## [0.1.0] - 2026-11-10

### Added
- Domain core (catalog, pricing, quotes, coupons, booking states, payouts) and the API
  (auth, bookings, payments, chat, quote desk, partner jobs, console, audit log).
- Customer, partner and console apps on a shared Flutter workspace; CI pipeline.
