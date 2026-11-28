# 19. Dashboard, bookings, quotes, inbox

**In this chapter:** what to check in the console every morning. How to find a booking, change its status, and cancel and refund it. How to send a payment request for a consultation, answer chats in the inbox, and manage subscriptions.

> **Before you start**
> - A console account (admin or consultant)
> - Payments set up ([chapter 12](12-setup-toss-payments.md)) — needed for refunds
> - To practise: sample data ([18.11](18-catalog-prices.md#1811-practice-sample-data))

## 19.1 Dashboard and the 5-minute morning check

### Read the dashboard

1. In the left menu, click **[Dashboard]**. It is the first screen when the console opens.
2. Read the number cards at the top.

| Card | Meaning |
|---|---|
| **Today's jobs** | Bookings with a visit today (not counting cancelled ones) |
| **Open quotes** | Requests **In consultation**, and requests with a payment request that is not paid yet |
| **Unassigned** | Confirmed bookings with no team yet |
| **Unread chats** | Conversations with messages staff have not read yet |
| **30-day revenue** | Money received in the last 30 days, minus refunds |
| **30-day bookings** | Bookings made in the last 30 days |
| **Average rating** | Average customer rating (`-` if none) |
| **Referral conversion** | Invited people who reached the reward, out of all invited |

3. Scroll down to **Bookings by service (30 days)**. The bars show which services sell most.
4. Below it is the **Booking flow (last 30 days)** card.
   - **Median time to assign a pro**: the usual time from booking to a team being set
   - **Bookings with no pro for over 24 h**: bookings to look at quickly
   - **Same-day cancellations today**: today's bookings cancelled on the day
   - **No-show rate by service**

![Dashboard with sample data](../img/en/console-dashboard.png)

> **Tip**
> If the numbers cannot load, an error line with **[Try again]** appears. The numbers shown are the last ones that loaded.

### The 5-minute morning check

1. On **[Dashboard]**, check **Today's jobs**, **Open quotes**, **Unassigned** and **Unread chats**.
2. If **Unassigned** is not 0, open those bookings in **[Bookings]**. Call a partner or agree a new time with the customer ([19.2](#192-find-and-handle-a-booking)).
3. If **Open quotes** is not 0, open those requests in **[Quote desk]** and send payment requests from their chats in **[Inbox]** ([19.3](#193-quote-desk-and-payment-requests)).
4. If **Unread chats** is not 0, reply in **[Inbox]** ([19.4](#194-inbox)). The customer's app is notified at once.

> **Tip**
> Press `Ctrl + K` to jump to a screen by its menu name. Find booking numbers with the search field in **[Bookings]** ([chapter 8](08-console-tour.md)).

## 19.2 Find and handle a booking

### Find a booking

1. In the left menu, click **[Bookings]**.
2. In the search field **Search (number, phone, name, address)**, type a booking number, customer phone, name or address, then press `Enter`.
3. To filter by status, click **All statuses** and pick one.
4. To filter by service, click **All services** and pick one.
5. Click a booking. The **Booking** details open on the right (on a phone, on a new screen).

![Bookings list with search and filters](../img/en/console-bookings-list.png)

You should now see: the booking number, service name, visit date and a status tag, then the **Customer**, **Address** and **Payments** cards. If nothing matches, you see **No results**.

### Booking statuses

| Status | Meaning |
|---|---|
| **In consultation** | A consultation request. Nothing is charged, and no price is set yet |
| **Payment requested** | Staff have sent the price and visit date. The customer has not paid yet. The request expires at its payment deadline (19.3) |
| **Confirmed** | Paid and confirmed. No team yet |
| **Team assigned** | A partner (team) is set |
| **Completed** | The job is done |
| **Cancelled** | The booking was cancelled |

### What the booking details show

- **Customer**: name and phone
- **Address**: address and size in pyeong
- **Payments**: one line per payment, for example `Deposit · (amount) · Paid`. The kind is **Deposit**, **Balance** or **Total**. The status is **Paid**, **Refunded**, **Partly refunded** or **Failed**. A partial refund shows the refunded amount in brackets.
- **Notes for the team**: notes the customer left
- **[Inbox]** button: opens this booking's customer chat. It shows only when the booking has a chat.

![Booking details with the change status card](../img/en/console-booking-detail.png)

### Change the status

The **Change status** card under the details only shows the buttons that fit the current status.

**Give the job to a team that does not use the app (Assign team)**

Usually a partner accepts the job in the partner app and is assigned automatically. Do this only for a team that does not use the app.

1. Open a **Confirmed** booking.
2. Type the team name in **Assigned team** (for example `Gangnam team 2`). If you leave it empty, **Something went wrong. Please try again.** appears and nothing is assigned.
3. Click **[Assign team]**.

You should now see: **Done**, and the status changes to **Team assigned**.

**The team you assigned by name has finished (Mark completed)**

1. Open the booking you assigned by team name.
2. Click **[Mark completed]**.

You should now see: the status changes to **Completed**.

> **Warning**
> Bookings assigned through the partner app do not show **[Mark completed]**. The partner finishes the job in the app with photos and a checklist, which creates the settlement.

**Remove the team and go back to Confirmed (Mark confirmed)**

1. Open a **Team assigned** booking.
2. Click **[Mark confirmed]**.

You should now see: the status goes back to **Confirmed**, and the team (or partner) is removed.

> **Warning**
> **[Mark confirmed]** removes the assignment. Use it only when the team must change.

> **Tip**
> A booking **In consultation** or **Payment requested** moves on only when the customer pays. Staff cannot change its status for them.

### Cancel and refund

Possible in **In consultation**, **Confirmed** and **Team assigned**. Admins and consultants can both do it.

1. Open the booking details.
2. In the **Change status** card, click the red **[Cancel & refund]**.
3. The **Cancel & refund** window opens.
4. Decide the **Refund amount (empty = full)**.
   - Full refund: leave it empty.
   - Partial refund: type the amount in won (for example `30000`).
5. Click the red **[Cancel & refund]** at the bottom of the window. To stop, click **[Cancel]**.

![Cancel & refund window](../img/en/console-booking-refund.png)

You should now see: **Done**, and the status is **Cancelled**. In the **Payments** card the payment shows **Refunded** or **Partly refunded**.

> **Warning**
> - Cancelling cannot be undone.
> - The refund goes back through the gateway the customer paid with (Toss Payments). That is why you must not delete a gateway's setup card ([chapter 12](12-setup-toss-payments.md)).
> - Points the customer used come back in proportion to the refund (all of them on a full cancel).
> - On a full refund, the coupon the customer used comes back too.
> - The partner's settlement for this booking goes **On hold** ([chapter 21](21-payments-settlement-finance.md)). If that settlement is already being sent, **This booking's payout is already with the bank, so it can't be cancelled.** appears and nothing is cancelled.
> - Cancels and refunds are recorded in the [Activity log](23-rules-notify-privacy.md).

## 19.3 Quote desk and payment requests

Every service starts as a **consultation request** (the default, set under **[Operating rules]**, "Every service starts as a consultation"). Nothing is charged at that point:

1. The customer sends a booking request. The booking is **In consultation**. The customer app shows an estimate, and the final price is set in chat.
2. The **[Quote desk]** lists the requests in consultation. Open one to see the customer's answers, the estimate and any partner quotes. Partner quotes come from the partner app.
3. Set the price and visit date in the request's chat in **[Inbox]**, and send them as a **payment request**.
4. The customer pays the agreed price in one payment. A coupon can still be chosen at payment.
5. Once the customer pays, the booking is **Confirmed**. If you picked a partner quote, that partner is attached at this point.
6. After the job, the booking is marked **Completed** (chapter 19.2 and the partner app).

> **Note** With consultation-first off (**[Operating rules]**), move-in and move-out cleaning works as before: the customer pays a deposit of 10% of the quote first, and the balance after the job ([18.6](18-catalog-prices.md#186-move-in-quote-formula-quote-formula)).

### Send a payment request

1. In the left menu, click **[Quote desk]**. The red number next to it is the number of requests waiting. It lists the requests in consultation, with the customer's answers and the estimate.
2. Click a request. Check the **Visit** date, the service, the **Customer answers** and the **Calculated estimate**. If partners have sent quotes, you see them here too.
3. Open the request's chat in **[Inbox]** (the **[Inbox]** button, or the conversation in the list).
4. Agree the price and visit date with the customer in the chat. Then set the **Final price** (won, digits only, 10,000 to 50,000,000 won, rounded to the nearest 100 won) and the **Visit date** and **Visit time**. The visit time must fall inside the visit hours set under **[Operating rules]**.
5. In **Note to customer**, type a message (optional, up to 300 characters).
6. Click **[Send payment request]**.

You should now see: **Payment request sent**. The payment request card arrives in the customer's chat and shows the amount and the deadline: "Pay by (time), or the request is cancelled."

> **Tip** A request can be sent only for a visit that has not started.

### Payment deadline

- The deadline is set by **Hours to pay a payment request** under **[Operating rules]**. The default is **48 hours**, and the owner can set 1 to 720 hours. It never runs past the start of the visit.
- Once the deadline passes, or the visit has started, the customer can no longer pay. The server then cancels the unpaid request, gives back any coupon, frees the time slot, and the customer sees: "The payment deadline passed, so the request was cancelled."
- To send a request again, change the price or date and send it again (**[Change and send again]**).

### When the price is far from the estimate

If the final price is under 30% or over 300% of the estimate, it is probably a typo, so the console asks again.

- **Consultant** account: **This price is far from the estimate: an admin needs to approve it** appears and nothing is sent. Ask an admin.
- **Admin** account: the **Send a quote far from the estimate** window opens. Read `Quote (amount) · estimate (amount) · (ratio)×. Send anyway?` and, if it is right, click **[Send a quote far from the estimate]**.

### Resend or revise a request

1. Open a request with the **Quote sent** or **Payment requested** tag.
2. Next to the sent line, click:
   - **[Resend]**: sends the same payment request again. You see **Quote sent again**.
   - **[Revise]**: change the amount, date or note and send again. Repeat steps 4–7 of "Send a payment request".

> **Warning**
> When the customer pays, the booking becomes **Confirmed**. The price can no longer be changed from the request. Cancel and refund (19.2) if it must change.

## 19.4 Inbox

All chats with customers and partners come here.

### Reply

1. In the left menu, click **[Inbox]**. The red number next to it is the number of unread chats.
2. At the top, click **[Customers]** or **[Partners]**.
3. Click a conversation in the list on the left. Before you pick one, you see **Pick a conversation**.
4. If the chat is linked to a booking, a **Booking summary** card shows at the top (**Customer**, **Service**, **Visit**, **Address**, **Amount**, **Status**). **[Open booking]** takes you to the booking details.
5. Type your reply in **Reply · Ctrl+Enter to send**.
6. Click **[Send]** or press `Ctrl + Enter`.

![Inbox, Customers tab, with a conversation open](../img/en/console-inbox.png)

You should now see: your reply at the bottom of the chat, and the customer's (or partner's) app is notified.

> **Tip**
> Press `J` for the next chat and `K` for the previous one. The inbox shows **J/K move · Ctrl+K command**.

## 19.5 Subscriptions

Manage recurring cleaning that customers get every week, every 2 weeks or every 4 weeks.

> **Warning**
> Only **admins** can use this screen. Consultants see the menu, but opening it shows **Could not load subscriptions**.

1. In the left menu, click **[Subscriptions]**.
2. Use the status buttons at the top (**Active**, **Paused**, **Cancelled**) to filter.
3. Each row shows `service · how often` and `status · start time`. If there are none, you see **No subscriptions yet**.

### Pause and resume

1. Click **[Pause]** on the right of the subscription row.
2. The status changes to **Paused**.
3. To start again, click **[Resume]** in the same place.

### Change the schedule (admins only)

1. Click **[Edit schedule]** on the right of the subscription row.
2. Read the note in the **Edit schedule** window: **Tomorrow's visit stays as booked. Later planned visits are rebooked on the new schedule**
3. Under **How often**, pick **Every week**, **Every 2 weeks** or **Every 4 weeks**.
4. Under **Day**, pick a day.
5. Under **Start time**, pick a time.
6. Click **[Save]**.

![Subscriptions list with the Edit schedule window](../img/en/console-subscriptions.png)

You should now see: **Saved**, and the row shows the new frequency and time.

> **Tip**
> **Cancelled** subscriptions have no buttons. Customers cancel in the app.

## If something goes wrong

| What happens | What to do |
|---|---|
| A customer paid but says the booking is missing | Wait 1–2 minutes; payments are matched with the gateway automatically. If still missing, search **[Bookings]** for the customer's phone |
| The **[Assign team]** field is missing | It only shows on **Confirmed** bookings with no partner yet |
| **[Mark completed]** is missing | The booking was assigned through the partner app. The partner must finish it in the app |
| **Only a paid booking can be changed.** | A booking cannot change status before the customer pays |
| **The booking changed. Refresh and check the details.** | Someone changed the booking first. Refresh and look again |
| **Enter a valid amount.** | The price must be 10,000–50,000,000 won. A refund amount must be 0 or more |
| A consultant cannot send a payment request | The price is far from the estimate. An admin must send it |
| **Something went wrong. Please try again.** | Refresh and try again. If it keeps happening, check [chapter 26, System status](26-system-status-updates.md) |
