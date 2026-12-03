# 24. Customer app

**In this chapter:** follow what customers see and tap in the customer app.
Keep this chapter open when you answer customer questions. At the end there is a full test run from booking to completion. Uzipsa has no partner app (24.2).

> **Before you start**
> - A phone with the customer app. Before the store release, install the test build from chapter 25 (TestFlight, Play internal testing).
> - One mobile number for the test customer.
> - For the test run in 24.3: payments connected with **test keys** (chapter 12).

> **Note** Service names, prices, time slots, coupons and banners in the apps all come from your console settings (chapters 18 and 22). The pictures below use sample data.

---

## 24.1 Customer app

### First start and sign-in

1. The first screen has a **Continue with phone number** button.
2. Tap it. The **What's your mobile number?** screen opens. The consent items are below the number field:
   - **Terms of service** (required)
   - **Personal data collection and use** (required)
   - **Transfer of personal data abroad** (optional, for app push)
   - **Marketing messages** (optional)
3. Enter the number, tick the two required items, then tap **[Send code]** at the bottom. The button stays off until the required items are ticked.
4. Enter the texted code on **Enter the 6-digit code** and tap **[Verify]**. If no text comes, tap **[Resend]**.
5. On first sign-up, type a name on **What should we call you?** and tap **[Get started]**.

**You should now see:** four tabs at the bottom: **Home**, **My bookings**, **Chat**, **More**. If welcome coupons are on, the coupons are added (chapter 22).

![The social sign-in button row](../img/en/customer-login-social.png)

> **Note** The Kakao, Naver, Google and Apple buttons appear only after each company's setup (chapter 15) is done and the app is rebuilt with those keys. Without keys the buttons are hidden.

> **Note** Only customers who agreed to **Marketing messages** receive ad campaigns (chapter 22). Customers can change this later in **More** → **Account** → **Consent settings**.

### Browsing without signing in

Before signing in, people can still see services and prices (**See prices without signing up**). The app asks them to sign in when they try to book or chat.

### Home

![Customer app home](../img/en/customer-home.png)

1. Top left: your logo and name. Top right: the **All** / **(service name) PICK** switch (the sample data shows the service name followed by **PICK**; it follows the service name when you change it, chapter 28).
2. Below it are four large menus (on a new install: Move-in / move-out cleaning, Living-space cleaning, Appliance and furniture cleaning, Pest control and disinfection). Their names, order and pictures come from the service groups in the console **[Catalog & prices]** (chapter 18).
3. If the customer has a booking, an upcoming booking card shows.
4. Below that come recommended services, the banner and **(service name) News**. Banners and news are made in **[Coupons & content]** → **Content** (chapter 22).

### Booking a service (consultation-first)

With consultation-first on (the default, chapter 19), every service starts as a consultation request. Nothing is charged when the customer asks.

![Service screen](../img/en/customer-service.png)

1. On Home, tap a large menu and pick a service.
2. On the service screen, read the estimated price, **Duration**, **Included** and **Please check**. For services counted by unit (air conditioners, sofas and so on), set the number with + and −.
3. Tap **[Book now]**.
4. On **Choose the address to book.**, pick an address or add one with **[Add address]**, then tap **[Next]**.

![Picking a date and time](../img/en/customer-booking-flow.png)

5. On **Choose a date and time.**, pick the preferred **Visit date** and **Visit time**. Full slots say **Full**; nearly full slots say **N left**.
6. Tap **[Done]**, then **[Request]** on **Request a consultation?**.

**You should now see:** **Request received**, and a chat room for this request on the **Chat** tab. The booking shows as **Requested** (**Request in consultation · date set after the consultation**).

7. Staff agree the final price and visit date in the chat, then send a payment request (chapter 19.3).
8. The customer taps **[Pay now]** on the payment request card, checks the **Amount to pay** (a coupon can be picked here) and taps **[Pay (amount)]**. The payment request shows the deadline: "Pay by (time), or the request is cancelled."
9. Finish the payment on the payment company's screen.

![Checkout](../img/en/customer-checkout.png)

**You should now see:** **Your booking is confirmed** and the **Please have these ready** notice. **[View booking]** opens the booking.

> **Note** If the deadline passes or the visit has started, the request is cancelled and the customer can no longer pay. The customer sees "The payment deadline passed, so the request was cancelled."

> **Note** With bank transfer (virtual account), **Your deposit account is ready** shows the **Bank**, **Account number**, **Account holder**, **Amount** and the deadline. Once the money arrives in time, it is checked automatically and the booking is confirmed.

### Requesting a quote (move-in / move-out cleaning and similar)

![Quote request screen](../img/en/customer-quote-flow.png)

1. A quote service asks a series of questions: **Which kind of clean?**, **Tell us about the home** (**Building type**, **Layout**, **Duplex**), **A bit more about the space** (**Bathrooms**, **Balconies / utility rooms**, **Elevator**), **How full is the home?**, date and time, and address.
2. The last screen shows the **Estimated price** and the note that the final price is set after the consultation. **Nothing to pay yet**.
3. Tap **[Send booking request]**.

**You should now see:** **Request received**, and a chat room for this request on the **Chat** tab.

What happens next:

1. Staff set the final price and visit date in the chat and send a payment request (chapter 19.3).
2. The customer's chat room gets the payment request card, **Your final quote is here**.
3. The customer taps **[Pay now]** in the booking or the chat, and the booking is confirmed.

> **Note** With consultation-first off, a quote service takes a deposit first (**Pay the deposit (10%)**), and the balance is paid after the cleaning with **[Pay balance]**.

### My bookings and the booking screen

![Booking detail](../img/en/customer-booking-detail.png)

1. On the **My bookings** tab, tap a booking. The **Booking** screen opens. **Week view** / **Month view** switch the calendar layout.
2. On the booking screen the customer can:
   - **Notes for the team**: fill **How to get in (door code etc.)**, **Parking**, **Anything else**, then **[Save]**
   - **Prep checklist**
   - **[Reschedule]**: pick a new date. It changes at once (**Rescheduled**) or after the partner confirms (**Waiting for the pro to confirm**)
   - **[Cancel booking]**: see "Cancelling" below
   - **[Message our team]**, **[Report a problem]**
   - After the visit: **Before** / **After** photos, the **How did it go?** review, **[Book again]**

### Cancelling

1. On the booking screen, tap **[Cancel booking]**.
2. **Cancel this booking?** shows the cancellation fee, the refund and the **Cancellation and refund policy**. The policy follows the cancellation rules set in the console (chapter 18).
3. Pick a reason (optional) and tap **[Cancel and get (amount) back]**. To stop, tap **[Keep it]**.

> **Note** When it is too late to cancel in the app, the customer sees **This booking can no longer be cancelled in the app. Please contact our team**. Staff then handle it in the console (chapters 19 and 21).

### Chat

![Chat room](../img/en/customer-chat.png)

1. Tap the **Chat** tab, then **[New chat]**.
2. Pick a topic under **What's it about?**.
3. Type a message or use **Send photo**. Quick-reply buttons such as **Hello** and **About the price** are there too.
4. **Chat hours** show at the top of the chat. They follow **Support hours** in the console **[Setup]** → **Business profile** (empty means the app default **Weekdays 09:00~18:00**).

> **Note** Customer messages arrive in the console **[Inbox]**, and staff answer them there (chapter 19).

### More

![More tab](../img/en/customer-more.png)

The **More** tab has **What's included**, **Payment methods**, **Coupons**, **Points**, **Payment history**, **Regular cleaning**, **Account**, **Addresses**, **Notices**, **(service name) tips**, **FAQ**, **Chat with us**, **Partnerships**, **Language**, **Theme**, **Privacy policy**, **Terms of service**, **Open-source licenses** and **Version**.

- **Language**: the app opens in Korean whatever the phone language is. Choose **언어** → **English** and every screen switches to English at once, and stays English next time. Text messages and notifications stay in Korean.

- **Regular cleaning** → **Start a subscription**: choose **How often** (**Every week**, **Every 2 weeks**, **Every 4 weeks**), **Day of week** and **Arrival time**. Each visit is charged the day before, to the saved card.
- **Account** lets the customer:
  - **Consent settings**: change marketing and other consents.
  - **Download my data**: see a copy of their own data.
  - **Sign out**
  - **Delete account**: personal data is erased and cannot be restored. Active bookings must be cancelled first.

> **Tip** If a customer cannot delete their account in the app, you can do it for them in the console **[Account deletion and data requests]** (chapter 23).

---

## 24.2 Partner app (retired in Uzipsa)

The Uzipsa edition has no partner (cleaning team) app. Cleaning teams work without an app: staff assign the team in the console **[Bookings]** and click **[Mark completed]** after the visit (chapter 19).
Partner records and partner management in the console **[Partners]** (chapter 20) stay as they are. The server's partner features remain in place, unused.

> **Note** If the partner app is needed again, it comes back from Dahae with its full features. The partner app's store entries are the owner's call.

---

## 24.3 A full test run, start to finish

Run one full round yourself before you open. Do this **only with payments connected on test keys** (chapter 12).

1. **Customer booking**: sign up in the customer app with the customer number, request a consultation for one service, and pay the payment request sent in the chat with the payment company's **test card**.
2. **Check the console**: the request shows in **[Quote desk]** and **[Inbox]**. After the payment it shows on **[Dashboard]** and **[Bookings]** (chapter 19).
3. **Assign and complete**: in the console **[Bookings]**, open the booking, assign the team and, acting out the finished visit, click **[Mark completed]** (chapter 19).
4. **Customer check**: the customer's booking shows as completed and lets them leave a review. If a balance is due, try **[Pay balance]** too.
5. **Cancel and refund test**: make one more booking the same way, cancel it in the customer app with **[Cancel booking]**, and check the refund amount.

**You should now see:** booking → assignment → completion runs without a break, and notifications reach the customer's phone.

> **Warning** After switching to live keys (`live_…`), a test moves real money. If you paid by mistake, refund it in the console straight away (chapter 21).

> **Tip** Afterwards, remove the test customer in the console **[Account deletion and data requests]** (chapter 23).

---

## If something goes wrong

| You see | Do this |
|---|---|
| The sign-in code text does not arrive | Check the SMS connection (chapter 14) and the Solapi balance. Also look at the external services on **[System status]** (chapter 26). |
| No Kakao / Naver / Google / Apple buttons | Each sign-in key (chapter 15) must be set and the app rebuilt. Ask the developer. |
| The large home menus or prices look wrong | Fix them in **[Catalog & prices]** (chapter 18). Saved changes show in the apps at once. |
| Every time slot says **Full** | Raise the bookings allowed per time slot (chapter 18). |
| The terms or privacy screens are empty | Create **Legal** items in **Content** (chapter 22). |
| A customer cannot find how to delete their account | It is **More** → **Account** → **Delete account**. |
| Chat hours look wrong | Change **Support hours** in **[Setup]** → **Business profile** (chapter 10). |
