<div align="center">

<a id="ko"></a>

**한국어** | [English](#english)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/uzipsa-wordmark-white.png">
  <img src=".github/assets/uzipsa-wordmark.png" alt="우리집사 (Uzipsa)" width="360">
</picture>

### 청소 업체가 자기 서버에서 운영하는 홈클리닝 플랫폼

Home-cleaning software that cleaning companies run on their own server

<p>
  <img alt="상담 우선 예약" src="https://img.shields.io/badge/%EC%83%81%EB%8B%B4_%EC%9A%B0%EC%84%A0_%EC%98%88%EC%95%BD-087189?style=flat-square&labelColor=087189&logoColor=white">
  <img alt="Toss Payments" src="https://img.shields.io/badge/Toss_Payments-087189?style=flat-square&labelColor=087189&logoColor=white">
  <img alt="자체 호스팅" src="https://img.shields.io/badge/%EC%9E%90%EC%B2%B4_%ED%98%B8%EC%8A%A4%ED%8C%85-087189?style=flat-square&labelColor=087189&logoColor=white">
  <img alt="서명된 업데이트" src="https://img.shields.io/badge/%EC%84%9C%EB%AA%85%EB%90%9C_%EC%97%85%EB%8D%B0%EC%9D%B4%ED%8A%B8-087189?style=flat-square&labelColor=087189&logoColor=white">
</p>

</div>

우리집사(Uzipsa)는 DODA의 한국어판 홈클리닝 플랫폼이에요 (사이트: uzipsa.co.kr). 다해(Dahae) 플랫폼을 바탕으로 만들었어요. 청소 업체가 **자기 서버에 직접 설치해서** 상담, 결제, 파트너 배정, 백업을 운영해요.

> 이 저장소는 비공개예요. 소유권과 이용 조건은 [NOTICE](NOTICE)와 [LICENSE](LICENSE)를 따라요.

## 다해(Dahae)와 다른 점

| 항목 | 우리집사 |
|---|---|
| 예약 방식 | **상담 우선 (Version 1).** 고객이 상담을 신청하면 직원이 결제 요청(가격, 방문 날짜와 시작 시각)을 채팅으로 보내고, 고객이 마감 시각(`pay_due_at`) 전에 결제해요. |
| 결제 | **토스페이먼츠만** 사용해요. 다른 결제사 연동은 제거했어요. |
| AI 기능 | **없어요.** 채팅은 사람끼리만 해요. |
| 2단계 인증 | **없어요.** 직원은 비밀번호로 로그인하고, 중요한 작업은 비밀번호를 한 번 더 확인해요. 사장님은 사장님 권한이 필요한 변경마다 문자 알림을 받아요. |
| 업데이트 | 서명된 자동 업데이트 체계로 받아요. 기존 다해 설치는 업데이트로 우리집사 판으로 바뀌어요. |

## 주요 기능

<table>
<tr>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/consult.png" width="56" alt=""><br>
  <b>상담 우선 예약</b><br>
  상담 신청 → 직원 결제 요청 → 고객 결제 (쿠폰 한 장 사용 가능). 결제 기한이 지난 요청은 자동으로 취소돼요.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/toss.png" width="56" alt=""><br>
  <b>토스페이먼츠</b><br>
  결제 창, 결제 웹훅, 저장 카드, 결제 대사. 결제사는 토스페이먼츠만 써요.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/chat.png" width="56" alt=""><br>
  <b>사람끼리 채팅</b><br>
  고객과 상담팀이 채팅으로 금액과 날짜를 맞춰요. AI 기능은 없어요.
</td>
</tr>
<tr>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/partners.png" width="56" alt=""><br>
  <b>직원과 파트너</b><br>
  직원 계정, 비밀번호 확인, 파트너 배정. 상담 우선 모드에서는 파트너 일감 목록이 꺼져요.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/console.png" width="56" alt=""><br>
  <b>사장님 콘솔</b><br>
  결제 요청 유효 시간(기본 48시간), 열린 요청 최대 개수, 방문 시간대, 자동 완료 설정.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/updates.png" width="56" alt=""><br>
  <b>서명된 자동 업데이트</b><br>
  서명된 이미지로 업데이트하고, 실패하면 직전 버전으로 되돌려요. 매일 암호화 백업을 해요.
</td>
</tr>
</table>

전체 목록은 [기능 카탈로그](docs/FEATURES.md)에 있어요.

## 화면

<table>
<tr>
<td align="center" valign="top"><img src=".github/assets/screens/quote-request.png" height="420" alt="고객 앱: 상담 신청과 서비스 고르기"><br><sub>상담 신청: 서비스 고르기</sub></td>
<td align="center" valign="top"><img src=".github/assets/screens/payment-request.png" height="420" alt="고객 앱: 채팅 속 결제 요청 카드"><br><sub>채팅 속 결제 요청 카드</sub></td>
<td align="center" valign="top"><img src=".github/assets/screens/booking.png" height="420" alt="고객 앱: 예약 상세"><br><sub>예약 상세</sub></td>
<td align="center" valign="top"><img src=".github/assets/screens/console-inbox.png" height="420" alt="사장님 콘솔: 상담함"><br><sub>사장님 콘솔: 상담함</sub></td>
</tr>
</table>

<sub>화면은 샘플 데이터로 찍었어요.</sub>

## 구성

| 경로 | 내용 |
|---|---|
| [backend/](backend/) | Rust 서버 (`crates/api` 는 HTTP API와 작업 실행, `crates/domain` 은 업무 규칙) |
| [app/](app/) | Flutter 앱: 고객 앱 `apps/customer`, 사장님 콘솔 `apps/console`, 공용 패키지 `packages/`. 파트너 앱은 우집사에서 은퇴했어요 ([에디션 문서](docs/EDITION-BRIDGE.md#8-partner-app-retired-in-uzipsa)) |
| [deploy/](deploy/) | 설치 스크립트 `install.sh`, 서버 에이전트 `agent.sh`, Docker Compose, Caddy 설정, 판(edition) 표 `editions` |
| [website/](website/) | 홈페이지와 결제·약관 페이지 |
| [docs/](docs/) | 아키텍처, 배포, 운영, 보안, 안내서, 사용설명서 |

구조 요약: 고객 앱, 콘솔 (Flutter) → Rust API → PostgreSQL 17, 앞단은 Caddy. 전체 구조와 근거 코드는 [아키텍처 문서](docs/ARCHITECTURE.md)에 있어요.

진행 중 (이 브랜치에는 없어요): Java 21 서버 포팅과 Expo 앱은 별도 로컬 브랜치에서 만들고 있어요.

## 서버 설치와 업데이트

1. 서버와 도메인을 준비해요. [0. 한 번에 설치하기](docs/guide/00-한번에-설치.md)를 따라 하세요.
2. 서버에 설치 명령을 붙여넣어요. 설치 주소는 개발자가 알려 줘요.
   ```bash
   curl -fsSL <설치 주소> | sudo bash
   ```
3. 설정 마법사로 사업장 정보, 결제 키, 문자 키를 넣어요. [2. 설정 마법사](docs/guide/02-설정-마법사.md), [결제 연동 설정](docs/guide/payments-setup.md)
4. 업데이트는 기본으로 매주 월요일 04:00(한국 시간)에 자동으로 해요. 수동 업데이트, 채널, 되돌리기는 [운영 문서](docs/OPERATIONS.md)의 §2 설치, §4 업데이트와 채널, §5 되돌리기에 있어요.

자세한 설치 순서: [1. 서버 설치](docs/guide/01-서버-설치.md) · 배포 절차: [docs/DEPLOY.md](docs/DEPLOY.md)
Dahae 서버를 우리집사(Uzipsa) 판으로 바꾸는 순서: [docs/EDITION-BRIDGE.md](docs/EDITION-BRIDGE.md)

## 안내서와 사용설명서

- 사장님 매일 사용법: [4. 사장님 가이드](docs/guide/04-사장님-가이드.md)
- 서버 명령어(`dahae`): [7. 운영 명령어](docs/guide/07-운영-명령어.md)
- 안내서 목록: [docs/guide/README.md](docs/guide/README.md)
- 한국어 사용설명서: [docs/manual/ko/00-cover.md](docs/manual/ko/00-cover.md) · English manual: [docs/manual/en/00-cover.md](docs/manual/en/00-cover.md)

<details>
<summary><b>개발 시작하기 (개발자용)</b></summary>

필요한 것: Rust (stable), Flutter (stable), PostgreSQL 17, Python 3.11 이상, Docker (이미지 빌드용)

```bash
# 1. 서버 실행 (DB 를 5433 포트에 띄우고 :8080 에서 개발 모드로 실행해요)
scripts/dev-api.sh

# 2. 앱 준비
cd app && flutter pub get
python -I tool/gen_arb.py && (cd packages/core && flutter gen-l10n)

# 3. 고객 앱 실행
cd apps/customer && flutter run --dart-define=API_BASE=http://localhost:8080

# 검사 (PR 전에 실행)
cd backend && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test
cd app && dart analyze --fatal-infos
python -I scripts/ci/check-migrations.py
```

규칙과 검사 목록: [CONTRIBUTING.md](CONTRIBUTING.md) · 변경 기록: [CHANGELOG.md](CHANGELOG.md)

</details>

## 보안 신고

보안 문제는 **공개 이슈로 올리지 말고** 비공개로 알려 주세요. 신고 방법은 [SECURITY.md](SECURITY.md)에 있어요. 보안 모델과 알려진 한계는 [docs/SECURITY-AND-PRIVACY.md](docs/SECURITY-AND-PRIVACY.md)에 있어요.

## 라이선스와 소유권

> Copyright (c) 2026 Eric Wijesinghe <EricWijesinghe@hotmail.com>. All rights reserved.

- 라이선스: [LICENSE](LICENSE) (다해(Dahae) 독점 소프트웨어 라이선스 / Dahae Proprietary Software License). 영문 본문이 정본이에요.
- 소유권 고지: [NOTICE](NOTICE)
- 공개 저장소를 보거나, 복제하거나, 포크하거나, 빌드하거나, 내려받아도 라이선스가 부여되지 않습니다. (NOTICE 원문)
- 제3자 구성요소: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
- 라이선스 문의: EricWijesinghe@hotmail.com

---

<div align="center">

<a id="english"></a>

[한국어](#ko) | **English**

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/uzipsa-wordmark-white.png">
  <img src=".github/assets/uzipsa-wordmark.png" alt="Uzipsa (우리집사)" width="360">
</picture>

### Home-cleaning software that cleaning companies run on their own server

<p>
  <img alt="Consult first" src="https://img.shields.io/badge/Consult_first-087189?style=flat-square&labelColor=087189&logoColor=white">
  <img alt="Toss Payments" src="https://img.shields.io/badge/Toss_Payments-087189?style=flat-square&labelColor=087189&logoColor=white">
  <img alt="Self-hosted" src="https://img.shields.io/badge/Self-hosted-087189?style=flat-square&labelColor=087189&logoColor=white">
  <img alt="Signed updates" src="https://img.shields.io/badge/Signed_updates-087189?style=flat-square&labelColor=087189&logoColor=white">
</p>

</div>

Uzipsa (우리집사) is DODA's Korean edition of the home-cleaning platform (site: uzipsa.co.kr). It is built on the Dahae platform. A cleaning company **installs it on its own server** and runs consultations, payments, partner assignment and backups from it.

> This repository is private. Ownership and terms follow [NOTICE](NOTICE) and [LICENSE](LICENSE).

## How it differs from Dahae

| Area | Uzipsa |
|---|---|
| Booking | **Consultation first (Version 1).** The customer requests a consultation. Staff send a payment request in the chat (price, visit date and start hour). The customer pays before the deadline (`pay_due_at`). |
| Payments | **Toss Payments only.** The other gateway integration has been removed. |
| AI features | **None.** Chat is between people only. |
| Two-factor authentication | **Optional, off by default.** Staff may add an authenticator app (developer and admins also web passkeys) under 내 계정; the developer can make it mandatory for admins. Without a factor, staff sign in with a password and confirm sensitive actions with the password again. The owner gets an SMS for owner-power changes. |
| Updates | Through the signed self-update chain. An existing Dahae server switches to the Uzipsa edition as an update. |

## Features

<table>
<tr>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/consult.png" width="56" alt=""><br>
  <b>Consultation-first booking</b><br>
  Consultation request → staff payment request → customer pays (one coupon allowed). Unpaid requests past their deadline are cancelled automatically.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/toss.png" width="56" alt=""><br>
  <b>Toss Payments</b><br>
  Checkout, payment webhook, saved cards, payment reconciliation. No other gateway.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/chat.png" width="56" alt=""><br>
  <b>Human chat</b><br>
  Customers and the consultation team agree the price and date in chat. No AI features.
</td>
</tr>
<tr>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/partners.png" width="56" alt=""><br>
  <b>Staff and partners</b><br>
  Staff accounts, password step-up, partner assignment. The partner job feed is off while consultation-first is on.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/console.png" width="56" alt=""><br>
  <b>Owner console</b><br>
  Payment request window (default 48 hours), maximum open requests, visit hours, auto-complete on or off.
</td>
<td align="center" valign="top" width="33%">
  <img src=".github/assets/icons/updates.png" width="56" alt=""><br>
  <b>Signed self-updates</b><br>
  Signed image updates, rollback to the previous version if an update fails, daily encrypted backup.
</td>
</tr>
</table>

Full list: [Feature catalogue](docs/FEATURES.md) (Korean).

## Screens

<table>
<tr>
<td align="center" valign="top"><img src=".github/assets/screens/quote-request.png" height="420" alt="Customer app: choosing a service for a consultation request"><br><sub>Consultation request: choose a service</sub></td>
<td align="center" valign="top"><img src=".github/assets/screens/payment-request.png" height="420" alt="Customer app: payment request card in the chat"><br><sub>Payment request card in the chat</sub></td>
<td align="center" valign="top"><img src=".github/assets/screens/booking.png" height="420" alt="Customer app: booking detail"><br><sub>Booking detail</sub></td>
<td align="center" valign="top"><img src=".github/assets/screens/console-inbox.png" height="420" alt="Owner console: consultation inbox"><br><sub>Owner console: consultation inbox</sub></td>
</tr>
</table>

<sub>Screens use sample data.</sub>

## Components

| Path | Contents |
|---|---|
| [backend/](backend/) | Rust server (`crates/api`: HTTP API and jobs; `crates/domain`: business rules) |
| [app/](app/) | Flutter apps: customer `apps/customer`, owner console `apps/console`, shared `packages/`. The partner app is retired in Uzipsa ([edition notes](docs/EDITION-BRIDGE.md#8-partner-app-retired-in-uzipsa)) |
| [deploy/](deploy/) | Installer `install.sh`, server agent `agent.sh`, Docker Compose, Caddy config, edition table `editions` |
| [website/](website/) | Public site and payment and terms pages |
| [docs/](docs/) | Architecture, deploy, operations, security, guides, manual |

Architecture in short: customer and console apps (Flutter) → Rust API → PostgreSQL 17, served behind Caddy. Details with code references: [Architecture](docs/ARCHITECTURE.md) (Korean summary first).

Also in this repo, not yet in production: a Java 21 server ([backend-java/](backend-java/)) and Expo apps ([apps-expo/](apps-expo/)). The Java server passes the differential parity replay against the Rust server with 0 unexplained differences across 316 operations ([report](backend-java/parity/replay/report.md)). The Expo apps build an Android APK and run an iOS prebuild in CI ([java-expo workflow](.github/workflows/java-expo.yml)). Production cutover is pending; the Rust server and Flutter apps remain the shipped implementation.

## Install and update a server

1. Prepare a server and domain by following [0. Install in one go](docs/guide/00-한번에-설치.md) (Korean).
2. Paste the install command on the server. The install address is given by the developer.
   ```bash
   curl -fsSL <install address> | sudo bash
   ```
3. Fill in business details, payment keys and SMS keys in the setup wizard: [2. Setup wizard](docs/guide/02-설정-마법사.md), [payment setup](docs/guide/payments-setup.md).
4. Updates run automatically by default every Monday at 04:00 (Korea time). Manual updates, channels and rollback are in [OPERATIONS.md](docs/OPERATIONS.md) sections 2, 4 and 5 (Korean).

Install steps in detail: [1. Server setup](docs/guide/01-서버-설치.md). Release procedure: [DEPLOY.md](docs/DEPLOY.md).
 Moving a Dahae server to the Uzipsa edition (Korean): [EDITION-BRIDGE.md](docs/EDITION-BRIDGE.md).

## Guides and manual

- Owner's daily guide: [4. Owner's guide](docs/guide/04-사장님-가이드.md) (Korean)
- Server commands (`dahae`): [7. Operations commands](docs/guide/07-운영-명령어.md) (Korean)
- Guide index: [docs/guide/README.md](docs/guide/README.md) (Korean and English)
- Manual: [English](docs/manual/en/00-cover.md) · [한국어](docs/manual/ko/00-cover.md)

<details>
<summary><b>Development quick start (for developers)</b></summary>

Requirements: Rust (stable), Flutter (stable), PostgreSQL 17, Python 3.11+, Docker (for image builds)

```bash
# 1. Run the server (Postgres on 5433, API on :8080 in dev mode)
scripts/dev-api.sh

# 2. Prepare the apps
cd app && flutter pub get
python -I tool/gen_arb.py && (cd packages/core && flutter gen-l10n)

# 3. Run the customer app
cd apps/customer && flutter run --dart-define=API_BASE=http://localhost:8080

# Checks (run before a pull request)
cd backend && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test
cd app && dart analyze --fatal-infos
python -I scripts/ci/check-migrations.py
```

Rules and the full check list: [CONTRIBUTING.md](CONTRIBUTING.md). Change history: [CHANGELOG.md](CHANGELOG.md).

</details>

## Security

Do not open a public issue for a suspected vulnerability. Report it privately as described in [SECURITY.md](SECURITY.md). The security model and known gaps are in [docs/SECURITY-AND-PRIVACY.md](docs/SECURITY-AND-PRIVACY.md) (Korean summary first).

## License and ownership

> Copyright (c) 2026 Eric Wijesinghe <EricWijesinghe@hotmail.com>. All rights reserved.

- License: [LICENSE](LICENSE) (다해(Dahae) 독점 소프트웨어 라이선스 / Dahae Proprietary Software License). The English text is the binding version.
- Ownership notice: [NOTICE](NOTICE)
- Viewing, cloning, forking, building or downloading the public repository grants no license. (NOTICE, English text)
- Third-party components: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
- Licensing inquiries: EricWijesinghe@hotmail.com
