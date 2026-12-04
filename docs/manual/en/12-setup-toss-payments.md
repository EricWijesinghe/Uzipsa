# 12. Payments (Toss Payments)

**In this chapter:** connect Toss Payments (direct integration) so customers can pay through it.
The Uzipsa edition takes payments through Toss Payments only. Customers can pay once this card is set up.
You save and test with test keys, then move to live keys. You also learn what goes where, and how to pause Toss Payments.

> **Before you start**
> - A Toss Payments **online-payment** contract (the payment-window store ID, called MID)
> - For saved cards or recurring visits, an **auto-billing** contract too (reviewed separately, with its own MID)
> - Easy-pay services such as KakaoPay and NaverPay are approved separately, one by one
> - A login for developers.tosspayments.com (the Toss Payments developer center)
> - Customer apps new enough to open Toss Payments (chapter 25, **App versions**)
> - The owner account (saving asks for the owner password once more)
> - An Android phone and an iPhone for testing (to check the hand-off to payment apps and back)

> **Warning** This card carries the **Needs a developer the first time** badge. Do it with your developer the first time.

> **Warning** The Toss Payments screen names below are the ones in the card's **How to set up** steps. Toss Payments may change its screens; if they differ, follow Toss Payments' own help.

---

## 12.1 The big picture

- Toss Payments is the only gateway. Every switched-on payment method goes to Toss Payments.
- The switch **Active: take payments with Toss Payments (Optional)** at the bottom of the card decides whether Toss Payments takes new payments. If you do not touch it, the first save stores it **off** with test keys and **on** with live keys, and it keeps that value when you change keys later. Turn it off to stop new Toss payments for a while (12.10).
- Order: ① on a server that already takes payments, keep **Active** off → ② save test keys → ③ check the keys → ④ register the webhook → ⑤ choose payment methods → ⑥ turn **Active** on and test → ⑦ move to live keys. Finish testing **before** you open for business.

![The Toss Payments card opened](../img/en/console-setup-toss.png)

---

## 12.2 What goes where

| Console box | Value from Toss Payments | Looks like | Secret? |
|---|---|---|---|
| **Client key (payment-window MID)** | API individual integration client key of the payment-window MID | starts with `test_ck_` or `live_ck_` | No |
| **Secret key (payment-window MID)** | API individual integration secret key of the payment-window MID | starts with `test_sk_` or `live_sk_` | **Yes (server only)** |
| **Billing client key (Optional)** | Client key of the auto-billing MID | `test_ck_` / `live_ck_` | No |
| **Billing secret key (Optional)** | Secret key of the auto-billing MID | `test_sk_` / `live_sk_` | **Yes (server only)** |
| **Security key (Optional)** | The security key on the same page | 64 characters, 0–9 and a–f | **Yes (server only)** |
| **Active: take payments with Toss Payments (Optional)** | (a switch; untouched, the first save stores it off with test keys, on with live keys) | on / off | — |

> **Warning** Never enter the **widget keys** (`gck`, `gsk`). Always use the **API individual integration keys** (`ck`, `sk`). Widget keys are refused when you save.

> **Warning** All four keys must be test keys (`test_`), or all live keys (`live_`). A mix cannot be saved.

> **Tip** Fill in both billing boxes, or leave both empty. Without an auto-billing contract, leave them empty: cards then pay in the payment window each time.

---

## 12.3 Copy the test keys in the developer center

1. In the console **[Setup]** page, open the **Payments (Toss Payments)** card.
2. Click **[Open site]**. developers.tosspayments.com opens in a new window. Sign in.
3. Go to the **API 키** (API keys) menu.
4. Pick the payment-window store ID (MID).
5. Under **API 개별 연동 키** (API individual integration keys), copy the client key (`test_ck_…`) and paste it into **Client key (payment-window MID)**.
6. Copy the secret key (`test_sk_…`) from the same place and paste it into **Secret key (payment-window MID)**.
7. With an auto-billing contract: switch to the auto-billing MID, and paste its `ck` into **Billing client key (Optional)** and its `sk` into **Billing secret key (Optional)**.
8. Copy the security key (64 characters) on the same page into **Security key (Optional)**. With it, webhook signatures are checked. Payments work without it.

![The API keys page in the Toss Payments developer center](../img/ko/external-toss-api-keys.png)

**You should now see:** no red text under the boxes.

---

## 12.4 Save the test keys and check them

1. Look at the switch **Active: take payments with Toss Payments (Optional)**. Before the first save it shows on, but test keys are saved with it **off** unless you touch it. Leave it as it is.
2. Click **[Save]**.
3. If the password window opens, type the owner password and click **[Confirm and continue]**. (Asked on the first save only.)
4. The card header shows **Saved**, **Locked** and **Test**, and the **Active** switch shows off.
5. Click **[Check API key]**.

**You should now see:** a green **Connected** label on the card header.

- **[Check API key]** checks the payment-window MID first, then the auto-billing MID.
- If only the billing keys are wrong, you see **The billing keys were rejected. Check the billing MID's keys**.

> **Warning** **[Check API key]** checks the secret keys only. A client key from another MID shows up only at the first test payment.

> **Warning** If you turn **Active** on yourself before saving, every switched-on method is offered to customers **at once**. On a new install all 10 methods are on, so leave the switch as it is (step 1) or do 12.6 first.

---

## 12.5 Register the webhook

1. In the console card, find the row **Webhook URL (paste into the Toss Payments developer center)**. The address looks like `https://(your domain)/v1/webhooks/tosspayments`.
2. Click the **[Copy]** button at the right.
3. In the developer center, open the **웹훅** (Webhooks) menu.
4. Register the address on the **payment-window MID**.
5. Pick the events `PAYMENT_STATUS_CHANGED` and `DEPOSIT_CALLBACK`.
6. Save.

![Webhook registration in the Toss Payments developer center](../img/ko/external-toss-webhook.png)

> **Tip** You need not register it on the auto-billing MID. Auto-billing approvals send no webhook.

> **Warning** Do not mix it up with the partner-payout webhook (`…/v1/webhooks/toss`, chapter 13). This card's address ends in `tosspayments`.

> **Tip** If you later change the domain, this webhook address changes with it. The **After the move** list on the console's **Domain** card shows the new address with a copy button (chapter 28, 28.8.6).

---

## 12.6 Choose payment methods (before turning Active on)

While **Active** is on, every switched-on method is offered to customers through Toss Payments. A customer who picks a method Toss Payments has not approved sees a Toss Payments error.

1. Open the **Payment methods** card near the top of **[Setup]** (10.9).
2. Leave on only the methods Toss Payments contracted and approved, and switch the rest off.

**You should now see:** once **Active** is on (12.7), each row has a grey **Gateway: Toss Payments** line.


---

## 12.7 Turn Active on and test (before opening)

Test keys leave **Active** off after 12.4, so do steps 1–4. If it is already on, skip them.

1. In the **Payments (Toss Payments)** card, click **[Unlock (password check)]**.
2. If the password window opens, type the owner password and click **[Confirm and continue]**.
3. Click the switch **Active: take payments with Toss Payments (Optional)** to turn it on.
4. Click **[Save]** within 5 minutes.

![Unlocked, with the Active switch on (before saving)](../img/en/console-setup-toss-active.png)

**You should now see:** the line under the **Payments** heading names Toss Payments with a test mark:
**Payments go to: Toss Payments (test keys: no real money moves)**

![The test-keys note under the Payments heading](../img/en/console-payments-header-test-keys.png)

> **Note** If Toss Payments is missing from that line, **Active** is off or the card was not saved.

> **Warning** Bookings paid through Toss Payments in this state look paid but bring in no real money. Keep it like this only before you open. On a server that is already open, do the tests below quickly, then move to live keys (12.8) or turn **Active** off (12.10).

> **Note** Customer apps from the stores that are older than the first release with Toss Payments cannot open Toss Payments, so the server offers them no payment method. Publish the new app and raise the customer app **Minimum version** (chapter 25). The web app is always current.

**Test with the test keys** (no money moves on test keys)

1. Pay once with each method that goes to Toss Payments: card, each contracted easy pay, bank transfer (including the cash receipt step), virtual account.
2. Virtual account numbers start with `X`. Simulate a deposit (follow Toss Payments' help for how, to be confirmed) and check the console shows the booking as paid.
3. Fully refund one payment, and partly refund another.
4. Close the payment window, or let a payment fail, and check the app comes back to a cancelled payment.
5. If you entered billing keys and new cards are saved with Toss Payments (12.9): save a card (test code `000000`) → pay a booking with it → refund → delete the card.
6. In the developer center's webhook log, check our server answered `200`.
7. On Android and iPhone, check the hand-off to card apps, Toss and KakaoPay, and back to the app.
8. When everything passes, refund every test payment.

> **Tip** KakaoPay can only be tested with a contracted MID key, PAYCO only with live keys, and Apple Pay only in Safari.

---

## 12.8 Move to live keys

1. In the developer center, get the **live keys** (`live_ck_…`, `live_sk_…`) of the **same MID**.
2. In the console card, click **[Unlock (password check)]** and type your password. Typing while the card is locked shows **Unlock first (password check)** next to **Save**.
3. Paste live keys into **both** **Client key (test_ck_ or live_ck_)** and **Secret key (kept on the server only)**.
4. Click **[Save]** within 5 minutes.
5. Click **[Check API key]**.

**You should now see:** right after saving, the card label changes to **Live**, and **(test keys: no real money moves)** next to Toss Payments disappears from under the **Payments** heading.

- Test payments still on the gateway no longer block a move to live keys of the **same merchant (MID)** (since 3.10.1). Another merchant's keys, and going from live back to test while money is on the gateway, are still refused.
- Billing keys saved earlier with test keys are not shown in the console. A save that moves the card to live clears them, so they no longer block it; get live billing keys if you use billing.
- Looking up or refunding an old test payment after the move answers at once with **This was a test payment, so there is no real refund. …** No real money moved; leave it.
- A refused save keeps its reason on the card, not only in a toast.

> **Warning** Changing only one of the two keys gives **Test and live keys can't be mixed. Use keys of one kind.** Change both at once.

---

## 12.9 What goes where

**Who takes new payments**

Toss Payments is the only gateway.

| What you set up | Methods customers see | New saved cards | Under the **Payments** heading |
|---|---|---|---|
| Nothing, or **Active** off | none (customers cannot pay) | not offered | **No gateway takes payments right now. Set up Toss Payments and turn its Active on.** |
| With billing keys | every switched-on method | Toss Payments | **Payments go to: Toss Payments** |
| Without billing keys | every switched-on method; cards pay in the window each time | not offered | **Payments go to: Toss Payments** |

- **Setup > Payment methods** shows each method's gateway (10.9).
- KakaoPay, NaverPay, TossPay and PAYCO are one-off payments (only cards are saved).
- Card is a saved card while the billing keys are set. On the web app and the Windows app, cards also pay in the window each time.
- Without billing keys, customers with no saved card cannot start a new recurring visit.
- Customers request cash receipts in the Toss window (bank transfer, virtual account); Toss cancels them with the payment.
- Partner payouts are separate (the **Partner payouts** card, chapter 13).

> **Note** Rows an older release left on PortOne are not part of this edition: the server never looks them up, charges them or refunds them. A saved PortOne card is declined, and the customer adds a card again. Refund any PortOne payment yourself in the PortOne console. The server opens a "Payment dispute" case in the Cases inbox and raises the "paid but not processed automatically" alert for the amount, so you can resolve it there.

> **Warning** **Keep every card you have used.** The Toss Payments card is needed while its payments or saved cards remain. The server enforces it: **[Disconnect]** is refused while there are payments in progress, payment windows that expired within the last day, saved cards, open recurring charges or queued refunds (**This gateway still has payments in progress, saved cards or refunds, so it can't be disconnected. …**), and while a payment from the last year can still be refunded (**Payments taken through this gateway can still be refunded (up to a year after payment), so it can't be disconnected …**). Refunds of payments older than a year are not blocked, so deleting the card makes those refunds fail with an alert.

> **Warning** You cannot move a card in use to **another** Toss Payments MID. Saving a secret key that cannot read this MID's newest payment is refused with **Payments, saved cards or refunds on this gateway still belong to the current account (Toss Payments MID), so it can't switch to another account: …**. A new key from the **same** MID saves as usual. If you really must change the MID, talk to the developer first.

### What follows along by itself

- The outsourcing table in the website privacy policy: the **Toss Payments** row turns to **in use** with the saved card. Nothing to edit (chapter 28, 28.6).
- The order name sent with a saved-card charge is the **short name** from **Business profile** (for example `ShortName deposit`) (chapter 28, 28.2).
- The merchant name on card statements is set in the Toss Payments admin (chapter 28, 28.9).

---

## 12.10 Pause Toss Payments

1. In the **Payments (Toss Payments)** card, click **[Unlock (password check)]** and type your password.
2. Turn off **Active: take payments with Toss Payments (Optional)**.
3. Click **[Save]**.

**You should now see:** the line under **Payments** reads **No gateway takes payments right now. Set up Toss Payments and turn its Active on.**, and customers cannot pay until you turn **Active** on again.

- Off stops only **new** Toss payments and **new** saved cards. Payments in progress, refunds, saved cards and recurring visit charges keep running on Toss Payments. That is why you only turn the switch off and keep the card.
- Every change is recorded in the **[Activity log]**.

> **Warning** Rolling the server software back to a release from before Toss Payments is a developer's job. Before it, switch **Active** off and wait until no Toss payment is pending or awaiting deposit and no Toss refund is queued (chapter 33).

---

## If something goes wrong

| What you see | Why | What to do |
|---|---|---|
| **The client key starts with test_ck_ or live_ck_.** | A widget key (`test_gck_`) or another value | Copy the `ck` under **API individual integration keys** again |
| **The secret key starts with test_sk_ or live_sk_.** | A widget key (`gsk`) or another value | Copy the `sk` under **API individual integration keys** again |
| **The security key is 64 characters, each 0-9 or a-f. Copy it from the Toss developer center as is.** | Only part was copied, or a space slipped in | Copy all 64 characters again |
| **Test and live keys can't be mixed. Use keys of one kind.** | `test_` and `live_` keys are mixed | Make all four keys the same kind |
| **Fill in every required field.** | One payment-window key is empty, or only one billing key was entered | Fill both payment-window keys; enter both billing keys or neither |
| **The billing keys were rejected. Check the billing MID's keys** | The auto-billing MID keys are wrong | Pick the auto-billing MID in the developer center and copy its keys again |
| **The key was rejected. Check the value you copied** | The payment-window secret key is wrong | Copy the payment-window MID's `sk` again |
| Toss Payments is missing from **Payments go to** | The card was not saved, or **Active** is off | Turn **Active** on and save (12.7) |
| **(test keys: no real money moves)** stays | The keys are still test keys | Move to live keys (12.8) |
| A customer picks a method and gets a Toss Payments error | A method Toss has not approved is on | Turn it off under **Payment methods** (12.6) |
| Some customers' phones do not show the Toss Payments methods | Their store app is older than the first release with Toss Payments | Ask them to update; raise **Minimum version** (chapter 25) |
| After a server update, Toss Payments takes payments although you never turned **Active** on | The card was saved with live keys before the switch was stored; live keys saved without touching it count as on | Turn **Active** off (12.10) if Toss Payments should not take payments yet |
| **This gateway still has payments in progress, saved cards or refunds, so it can't be disconnected.** | The card still has open payments, recently expired payment windows, saved cards, open subscription charges or queued refunds | Keep the card. To stop new Toss payments, turn **Active** off (12.10) |
| **Payments taken through this gateway can still be refunded (up to a year after payment), so it can't be disconnected: …** | A Toss payment from the last year can still be refunded | Keep the card. To stop new Toss payments, turn **Active** off (12.10) |
| **Payments, saved cards or refunds on this gateway still belong to the current account (Toss Payments MID), so it can't switch to another account: …** | The new secret key belongs to another MID | Put back the key of the MID you used before. A new key from the same MID is fine |
| Customers cannot save a card | No billing keys | After the auto-billing contract, enter the keys in step 7 of 12.3 |
