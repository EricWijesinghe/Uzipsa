# 결제 연동 설정 가이드 (토스페이먼츠)

> 이 문서는 결제 키를 받은 뒤 채워 넣는 **빈칸 템플릿**이에요. 실제 값은 여기에 적지 마세요.
> 모든 값은 콘솔 [설정] 화면에 붙여넣어 저장해요. 서버 코드·앱·웹 파일·로그에는 넣지 않아요.
> 우리집사(Uzipsa)는 **토스페이먼츠 하나로만** 결제를 받아요. 다른 결제사(PortOne 등)는 없어요.

## 0. 키 종류와 공개 범위

| 항목 | 예시 형식 | 어디에 넣나 | 공개 여부 |
|---|---|---|---|
| 토스페이먼츠 클라이언트 키 (결제창 MID) | `test_ck_…` / `live_ck_…` | 콘솔 › 결제 (토스페이먼츠) › 클라이언트 키 | 브라우저 SDK에 전달 가능 |
| 토스페이먼츠 시크릿 키 (결제창 MID) | `test_sk_…` / `live_sk_…` | 콘솔 › 결제 (토스페이먼츠) › 시크릿 키 | **서버 전용** |
| 토스페이먼츠 자동결제 키 쌍 (빌링 MID, 선택) | `test_ck_…` + `test_sk_…` | 콘솔 › 결제 (토스페이먼츠) › 자동결제 클라이언트 키 / 시크릿 키 | 클라이언트 키만 브라우저, 시크릿 키는 **서버 전용** |
| 토스페이먼츠 보안 키 (선택) | 64자리 16진수 | 콘솔 › 결제 (토스페이먼츠) › 보안 키 | **서버 전용** (웹훅 서명) |
| 토스 지급대행 시크릿 키 | `test_sk_…` / `live_sk_…` | 콘솔 › 지급대행 › 시크릿 키 | **서버 전용** |
| 토스 보안 키 (64자리 16진수) | (토스 개발자센터) | 콘솔 › 지급대행 › 보안 키 | **서버 전용** (JWE 암호화 + 웹훅 서명) |

규칙: `test_` 키와 `live_` 키는 섞지 않아요. 키를 바꾸면 [API 키 확인] 또는 [연결 확인]을 다시 해야 해요.
결제 카드에는 **API 개별 연동 키**(`ck`/`sk`)를 넣어요. 위젯 연동 키(`gck`/`gsk`)는 받지 않아요.

## 1. 채워 넣을 값 (받으면 여기에 표시)

| 항목 | 상태 | 값 (마스킹 후 기록) |
|---|---|---|
| 결제창 MID 테스트 키 쌍 | 대기 | `<TOSSPAYMENTS_TEST_CK>` / `<TOSSPAYMENTS_TEST_SK>` (sk 는 서버 전용) |
| 자동결제 MID 테스트 키 쌍 (선택) | 대기 | `<TOSSPAYMENTS_BILLING_TEST_CK>` / `<TOSSPAYMENTS_BILLING_TEST_SK>` (sk 는 서버 전용) |
| 결제 보안 키 (선택) | 대기 | `<TOSSPAYMENTS_SECURITY_KEY>` (서버 전용) |
| 지급대행 테스트 시크릿 키 | 대기 | `<TOSS_TEST_SECRET_KEY>` (서버 전용) |
| 지급대행 보안 키 | 대기 | `<TOSS_SECURITY_KEY>` (서버 전용) |
| 테스트 계정 정보 | 대기 | `<TEST_ACCOUNT_NOTE>` |
| 공개 주소 (PUBLIC_BASE_URL) | 대기 | `<PUBLIC_BASE_URL>` |

## 2. 먼저 필요한 계약

- 토스페이먼츠 **전자결제** 계약 (결제창용 상점아이디, MID).
- 카카오페이·네이버페이 등 간편결제는 결제사마다 따로 심사·승인을 받아요.
- **자동결제(빌링)** 계약: 저장한 카드로 결제하거나 정기 방문을 쓸 때만. 정기결제 전용 심사가 따로 있고, MID 도 결제창과 달라요. 자동결제 키가 없으면 카드는 매번 결제창으로 결제하고, 저장한 카드가 없는 고객은 새 정기 방문을 만들 수 없어요.
- 가상계좌와 현금영수증은 토스페이먼츠 상점관리자에서 설정해요. 현금영수증은 고객이 결제창(계좌이체·가상계좌)에서 직접 신청하고, 토스페이먼츠가 발급과 취소를 해요.

## 3. 키 받기 (개발자센터)

1. developers.tosspayments.com 에 로그인 → **API 키** 메뉴 → 결제창 MID 선택 → **API 개별 연동 키**의 클라이언트 키(`test_ck_`)와 시크릿 키(`test_sk_`)를 복사해요.
2. 자동결제 계약이 있으면 자동결제 MID 를 골라 그 MID 의 `ck`/`sk` 를 복사해요. 두 칸은 함께 넣거나 함께 비워요.
3. 보안 키(64자리)는 선택이에요. 넣으면 웹훅 서명을 확인해요.
4. 네 개의 키는 모두 테스트 키이거나 모두 라이브 키여야 해요. 섞으면 저장할 때 거절돼요 (`key_mode_mismatch`).

## 4. 콘솔 순서 (붙여넣고 잠그기)

콘솔 **설정 › 결제 연결** 의 **결제 (토스페이먼츠)** 카드에 값을 붙여넣어요. 칸 오른쪽의 눈 아이콘으로 입력 중인 값을 가리거나 보여줄 수 있어요.

스위치 이름은 **사용: 토스페이먼츠로 결제 받기** 예요. 건드리지 않고 처음 저장하면 라이브 키는 켜진 채, 테스트 키는 꺼진 채 저장되고, 그 값은 키를 바꿔도 그대로예요. 켜져 있으면 켜진 결제수단을 모두 토스페이먼츠로 받고, 자동결제 키가 있으면 새 카드도 토스페이먼츠에 저장해요. 끄면 새 결제와 새 카드 저장이 멈추고 고객에게 결제수단이 보이지 않아요. 진행 중인 결제, 환불, 대사, 웹훅, 저장된 카드와 정기결제는 계속 처리해요.

1. **테스트 키로 저장**: 테스트 키(`test_`)를 넣고 저장해요. 처음 저장할 때는 사장님 비밀번호를 한 번 더 입력해야 하고, 저장하면 카드가 잠겨요.
2. **[API 키 확인]**: 결제창 MID 키, 그다음 자동결제 MID 키를 확인해요. 자동결제 키만 틀리면 "자동결제(빌링) 키가 올바르지 않아요"가 떠요. 이 확인은 시크릿 키만 봐요. 다른 MID 의 클라이언트 키를 넣었다면 첫 테스트 결제에서야 드러나요.
3. **웹훅 등록**: 카드 옆 복사 버튼의 주소 `<PUBLIC_BASE_URL>/v1/webhooks/tosspayments` 를 개발자센터 **웹훅** 메뉴에서 **결제창 MID** 에 등록하고, `PAYMENT_STATUS_CHANGED` 와 `DEPOSIT_CALLBACK` 이벤트를 골라요. 자동결제 MID 에는 등록하지 않아도 돼요. 지급대행 주소 `/v1/webhooks/toss` 와 헷갈리지 마세요.
4. **결제 수단 고르기**: 설정 > **결제 수단**에서 토스페이먼츠와 계약·승인된 수단만 켜 두세요 (처음에는 10개 수단이 모두 켜져 있어요). 승인 안 된 수단을 고른 고객은 토스페이먼츠 오류를 봐요. 줄마다 "결제사: 토스페이먼츠"가 보여요.
5. **켜고 시험하기**: 잠금 해제(비밀번호 확인) → **사용** 켜기 → 저장. "결제 연결" 제목 아래 "결제를 받는 곳: 토스페이먼츠 (테스트 키: 실제 돈이 오가지 않아요)"가 보여요. 아래 6절을 결제수단마다 해 보고, 테스트 결제는 모두 환불해요.
6. **라이브 키로 바꾸기**: 잠금 해제 → 키를 모두 라이브 키(`live_`)로 바꿔 **사용**이 켜진 채 저장 → [API 키 확인]. "테스트 키" 표시가 사라졌는지 봐요. 테스트 키로 받은 예약은 결제 완료로 보여도 실제 돈이 들어오지 않아요.
7. **멈추기**: 잠금 해제 → **사용** 끄기 → 저장. 바꿀 때마다 감사 기록에 남아요.

**지급대행 (토스)** 카드: 시크릿 키(`test_sk_` 또는 `live_sk_`)와 보안 키(64자리)를 붙여넣고 **저장** → [연결 확인] → 성공 후 지급 방식을 `toss` 로 바꿔요. 웹훅 주소는 `<PUBLIC_BASE_URL>/v1/webhooks/toss` (`payout.changed`, `seller.changed`)예요.

**잠금**: 저장하면 카드가 잠겨요. 비밀 값은 `••••` 로만 보이고, 클라이언트 키와 지급 방식처럼 식별용 값만 그대로 보여요. 값을 바꾸려면 **잠금 해제**(소유자, 비밀번호 확인)를 눌러요. 5분 뒤 자동으로 잠기고, **잠그기**로 바로 잠글 수 있어요. 잠금, 해제, 저장, 실패한 해제 시도는 값 없이 감사 기록에 남아요.

## 5. 웹훅 점검

| 공급자 | 주소 | 검증 | 실패 시 |
|---|---|---|---|
| 토스페이먼츠 (결제) | `/v1/webhooks/tosspayments` | 보안 키가 있고 `tosspayments-webhook-signature` 헤더가 오면 HMAC-SHA256 확인. 헤더가 없으면 알림으로만 받고 다시 조회 | 서명이 틀리면 401. 5xx 면 토스가 다시 보내요 |
| 토스 (지급대행) | `/v1/webhooks/toss` | `tosspayments-webhook-signature` (보안 키 기반 HMAC-SHA256) | 401 |

웹훅은 결제 상태를 바로 바꾸지 않아요. 알림을 받으면 서버가 토스페이먼츠에 다시 조회해서 확인해요.

## 6. 테스트 키로 먼저 확인할 것

테스트 키에서는 돈이 움직이지 않아요. 가상계좌 번호는 `X` 로 시작해요. 카카오페이는 계약된 MID 키로만, 페이코는 라이브 키로만, 애플페이는 Safari 에서만 테스트돼요.

1. 결제수단마다 1회 결제: 카드, 간편결제(계약된 것), 계좌이체(현금영수증 신청 포함), 가상계좌(입금 시뮬레이션 → 결제 완료로 바뀌는지).
2. 결제 1건 전액 환불, 1건 부분 환불.
3. 결제창을 닫거나 실패했을 때 앱이 결제 취소로 돌아오는지.
4. 자동결제 키가 있으면: 카드 저장(테스트 인증번호 000000) → 그 카드로 예약 결제 → 환불 → 카드 삭제.
5. 개발자센터 웹훅 기록에서 우리 서버가 200 으로 답했는지.
6. Android, iOS 기기에서 카드사 앱, 토스, 카카오페이로 넘어갔다가 앱으로 돌아오는지.
7. 모두 통과하면 테스트 결제를 모두 환불하고, 4절 6번대로 라이브 키로 바꿔요.

개발자가 확인할 항목(웹훅 서명 헤더, 거래 내역 조회, 자동결제 응답 시간 등)은 [payments-reference.md](payments-reference.md) 4장에 있어요.

## 7. 지우면 안 되는 이유와 예전 기록

- 결제 카드는 그 결제나 저장된 카드가 남아 있는 동안 지우지 마세요. 진행 중인 결제 (하루 안에 만료돼 늦게 결제될 수 있는 결제 포함), 저장된 카드나 남은 환불이 있으면 [연결 끊기]가 거절돼요 (`gateway_in_use`). 결제 후 1년이 안 된 환불 가능한 결제가 있어도 거절돼요 (`gateway_has_refundable_payments`). 이런 결제가 남아 있는 동안 그 MID 의 결제를 읽지 못하는 시크릿 키(다른 MID)로 바꾸는 저장도 거절돼요 (`gateway_account_changed`). 같은 계정에서 새로 받은 키로 바꾸는 건 돼요.
- 예전 다해 버전에서 PortOne 으로 받은 결제나 저장한 카드가 있다면: 이 버전은 PortOne 을 조회·환불·청구하지 않아요. 그 카드로 결제하면 결제가 거절되고 고객은 카드를 다시 등록해요. 그 결제의 환불은 PortOne 관리자 화면에서 직접 해요. PortOne 결제가 있는 예약을 취소하면 취소는 그대로 되지만 이 서버는 환불을 보내지 않고 결제를 "결제됨"으로 둬요. 대신 **사건 접수함**에 "결제 이의" 사건이 열리고 (거래 번호와 환불할 금액이 적혀 있어요) 사장님에게 "결제는 됐지만 자동 처리가 안 됐어요" 알림이 가요. 그 금액을 PortOne 관리자 화면에서 환불하고 사건을 처리 완료로 바꾸세요. 업그레이드 때 PortOne 으로 보낸 정기 청소 결제가 확인되지 않은 채 남아 있으면 같은 사건과 알림이 오고, 그 방문은 토스페이먼츠로 새로 결제돼요 (PortOne 에서 결제됐다면 PortOne 에서 환불하세요). 자동 환불 대기열에 남은 PortOne 환불은 계속 실패하고, 몇 번 실패하면 같은 알림이 가요. 카드를 지우면 이 서버에서만 지워지니 PortOne 관리자 화면에서도 지우세요.
- 서버를 예전 다해 버전으로 내려도 토스페이먼츠 결제는 그대로 처리돼요 (다해 1.5.1 이후 버전).

---

# Payment setup guide (Toss Payments) — English

This is a **fill-in template**. Enter the real values only in the console (Settings), never in this file, code, apps, web bundles or logs. The Uzipsa edition takes payments through **Toss Payments only**; there is no other gateway.

- The Toss Payments client keys (`test_ck_` / `live_ck_`) may reach the browser. Secret keys (`test_sk_` / `live_sk_`) and security keys are **server-only**.
- Never mix `test_` and `live_` keys (`key_mode_mismatch`). Changing a key requires a new check.
- Use the **API individual integration** keys (`ck`/`sk`), not the widget keys (`gck`/`gsk`).

Contracts first: the Toss Payments online-payment contract (payment-window MID); each easy pay approved separately; an auto-billing (빌링) contract with its own MID only for saved cards and recurring visits (without it cards pay in the window each time and customers without a saved card cannot start a subscription); virtual-account and cash-receipt settings in the Toss merchant admin. Customers request cash receipts in the Toss window (bank transfer, virtual account); Toss issues and cancels them.

Console order (Settings › Payments, the **Toss Payments** card). The switch is **Active: take payments with Toss Payments**. Saved for the first time without touching it, live keys are stored on and test keys off. On, every switched-on payment method is paid through Toss Payments, and new cards are saved with Toss Payments when it has the billing pair. Off stops new payments and card saves (customers see no payment method); payments in progress, refunds, reconciliation, webhooks, saved cards and subscriptions keep running. (1) Save the test keys (the owner enters the password again on the first save; the card locks); (2) Check API key: the window keys, then the billing keys (`billing_invalid_key` when only the billing pair fails); it checks the secret keys only; (3) register `<PUBLIC_BASE_URL>/v1/webhooks/tosspayments` on the payment-window MID with `PAYMENT_STATUS_CHANGED` and `DEPOSIT_CALLBACK`; (4) under Setup > **Payment methods**, leave on only the methods Toss Payments contracted and approved (all 10 are on at first); each row shows "Gateway: Toss Payments"; (5) unlock, switch **Active** on, Save: the heading shows "Payments go to: Toss Payments (test keys: no real money moves)"; run the test list below per method and refund every test payment; (6) unlock, replace the keys with live keys (`live_`), Save with Active on, Check API key again; (7) to pause, unlock, switch Active off, Save. Every change is in the audit log.

Toss payout card: secret key and security key, Save, Check connection, then mode `toss`; webhook `<PUBLIC_BASE_URL>/v1/webhooks/toss` (`payout.changed`, `seller.changed`), signed with `tosspayments-webhook-signature`; an invalid signature gets 401.

Each card locks after it is saved. Secrets show only a mask; identifiers such as the client key and the payout mode show in full. To replace a value, press Unlock (owner only, password check), paste and Save. An unlock ends after 5 minutes, or sooner with Lock now. The owner can run a check on a locked card. Lock, unlock, save and failed unlock attempts are audited without the values.

Webhooks never move money by themselves: the server re-reads the payment from Toss before acting.

Test with test keys first (no money moves; virtual accounts start with `X`; KakaoPay needs a contracted MID key, PAYCO live keys, Apple Pay Safari): one payment per method, a full and a partial refund, a closed or failed window, a saved card (test code 000000) charge, refund and delete when billing keys are set, the webhook log showing 200, and the hand-off to card apps, Toss and KakaoPay and back on Android and iOS. Developer checks are in payments-reference.md section 4.

Keep the card while its payments or saved cards remain: Disconnect is refused (`gateway_in_use`) while it has open checkouts (including those that expired within the last day), live saved cards, queued refunds or an open subscription charge, and (`gateway_has_refundable_payments`) while a payment from the last year can still be refunded. Saving a secret key that cannot read the MID's newest payment is refused too (`gateway_account_changed`).

Rows an older Dahae release left on PortOne: this edition never looks them up, refunds or charges them. Such a saved card is declined (the customer adds a card again); refund those payments in the PortOne console. Cancelling a booking paid through PortOne still cancels it, but this server sends no refund and leaves the payment "paid": it opens a "payment dispute" case in the Cases inbox (with the transaction and the amount to refund) and raises the payment_stuck alert; refund that amount in the PortOne console and resolve the case. A subscription charge sent to PortOne and still unconfirmed at the upgrade gets the same case and alert, and the visit is charged afresh on Toss Payments (refund it in PortOne if PortOne took it). A queued PortOne refund keeps failing, and after a few tries raises the same alert; deleting such a card erases it here only, so delete it in the PortOne console too.
