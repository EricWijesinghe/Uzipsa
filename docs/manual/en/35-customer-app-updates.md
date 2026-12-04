# 35. What is new in the customer app and web

**In this chapter:** the customer app and web features added in 3.7–3.10: the new customer web app, coupons and points when paying now, booking details in the app, booking progress, and finding an old booking number (35.1–35.5; all start off and the developer turns each on under **[Settings] > Developer settings**, `docs/GO-LIVE.md` stage 5), and, with no switch, nationwide addresses, coupons from a banner and the language switch (35.6–35.8). The customer screens keep the NTD design.

> **Before you start**
>
> - A customer app build with these features, out in the stores (chapter 25).
> - A test customer account and a phone.

---

## 35.1 New customer web app (/app/)

The web app customers open in a PC or phone browser (`/app/`) becomes the newly built one. The screens and the payment (Toss payment page) are the same.

**The developer's order to turn it on**

1. Under **[Settings] > Developer settings**, click **[Check the new customer web app]**.
2. When it answers that the new customer web app is on the web server and opens, turn on **New customer web app (/app/)** within 24 hours.
3. Open `https://(your address)/app/` in a browser and sign in, book and pay once.

You should now see: `/app/` opens the new web app and the test payment is in the console's payment list.

> **Warning** If it says the new customer web app was not found on the web server, do not turn it on: update the server to the newest version and check again (chapter 26).

> **Tip** If anything goes wrong, turn the switch off. The old web app comes back with the next request.

## 35.2 Coupons and points when paying now

With **Coupons and points when paying now** on, customers pick a coupon and use points when they pay in the app.

**What the customer does**

1. After choosing a booking and going on to pay, the **Check the amount** screen opens.
2. Tap **Coupon** and pick one, or **None**. One coupon per booking.
3. Enter points under **Use points**. Above it: **N pts available · up to M on this payment**. At least 1 won is always left for the card.
4. Check **Amount to pay** and tap **[Pay now]**. The Toss payment page opens; Toss charges only the final amount.

You should now see: **Payment complete**, and the console's booking shows the coupon discount and the points used.

- A coupon that covers the whole price confirms the booking at once, with no payment page.
- The server sets every amount. If the price changes while the customer looks, **The price changed. Review the new quote and try again.** shows and no payment page opens. Coming back shows the new amount.
- Customers see their coupons in the app under **[More] > [Coupons]**, as **Available coupons** and **Used coupons**.
- With the switch off, the full price is paid as before. Coupon and points rules are in chapter 22.

## 35.3 Booking details in the app

A customer the office sent a booking details link can fill in the same form on the booking screen of the signed-in app. Both **Customer intake link** and **Booking details in the app** must be on.

**What the customer does**

1. Open the booking under **[My bookings]** in the app.
2. The **Booking details** card says "The office asked for these booking details. You can fill them in right here."
3. Fill in **Home**, **Preferred time** and fields such as the building entry code. The entry code is stored encrypted, shown only to the assigned team on the visit day, and deleted automatically after the visit.
4. Read **How we use your personal information** and tick **I agree to the collection and use of my personal information (required)**.
5. Read the **Contract** and tick **I have read the contract and agree (required)**.
6. Tap **[Save]**.

You should now see: **Saved**, and the console's booking shows the same details and consent record as a link form does.

- Once a team is assigned the form only reads: "A team is assigned, so this can no longer be changed. Send any changes in the chat."
- If the office stopped the link or it expired, the card does not show.

## 35.4 Booking progress

With **Booking progress** on, customers see under **Progress** on the app's booking screen: team assigned, on the way, arrived, cleaning started, inspection and done, with their times, and the before and after photos of the completion report.

- No amounts, team names or messages are shown.
- With no news yet it says **No progress news yet.**
- The progress comes from the team app (chapter 36); with the team app off, nothing builds up.

> **Tip** Before turning it on, tell the teams that completion photos are visible to customers.

## 35.5 Find an old booking number

With **Old booking number lookup** on, customers who booked through CLEANUS or the old order system find their booking by its old number (after the imports of chapter 34).

**What the customer does**

1. In the app, under **[My bookings]**, tap **[Find by an old booking number]**.
2. On **Find an old booking**, enter the **Old booking number** and this account's **Mobile number**, then tap **[Find]**.

You should now see: **Old number**, **Booking number now**, **Visit day** and **Address**.

- Only bookings on the customer's own account are found. A wrong pair always gets the same answer: **No booking matches. Please check the numbers.**
- Five tries a minute.

## 35.6 Nationwide addresses (3.10.2)

Customers outside Seoul can add an address and book. Before, only Seoul's 25 districts could be picked.

**What the customer does**

1. Tap **[Add address]**, tap **Address** and search by road name, building or lot number.
2. Pick a result: the province and city/district come from the address itself (e.g. 전라남도 나주시, 광주광역시 남구). There is no list to pick from.
3. Enter **Address details** and **Size**, pick a name chip and tap **[Save]**.

You should now see: the new address in the list, ready for a consultation request.

- Outside the console's service areas the app says **We do not serve this area yet. You can still ask for a consultation.** The address is saved and the customer can still ask. With no service areas set, every address is accepted.
- **We could not tell the area (city or district). Please pick the address from the search.** means the customer typed the address; pick a search result instead.
- Seoul addresses saved earlier keep working. The console's bookings list and the customer home's nearby-bookings line name any city or district.

## 35.7 Coupons from a banner (3.10.2)

When an admin links a **From a banner** coupon to a banner (22.11), customers take it themselves.

**What the customer does**

1. Tap **[Get coupon]** on the home banner (a guest signs in first).
2. **Coupon collected. You can find it in My coupons.** appears and the button reads **Collected**.
3. **My coupons** on home lists it; coupons not taken yet are under **Coupons to collect**. The coupon is picked at payment.

- One per customer. Taken already: **You already have this coupon.** Ended or switched off: **This coupon can no longer be collected.**

## 35.8 Changing the language (3.9–3.10.3)

Every app opens in **Korean** whatever the phone or browser language. English shows only to someone who picks it.

| Where | How |
|---|---|
| Customer app (phone, `/app/`) | **[More] > Language** → 한국어 / English |
| Console | 한국어 / English at the bottom of the menu (chapter 8) |
| Website | The language picker in the header |

- The choice is remembered on that phone or browser. The old "use device setting" choice is gone; a phone that had it opens in Korean.
- Texts, notifications and sign-in codes are always Korean.
- 3.10.3 stops English browsers from auto-translating the Korean pages (the brand showed as "Butler Woo"); the customer web pages ask browsers not to translate.

---

## If something goes wrong

> **If something goes wrong**
>
> - **No coupon or points fields** → the switch is off or the customer app is an older version. Update the app from the store.
> - **"The price changed" keeps showing** → prices or coupons may be changing in the console. Close and reopen the app.
> - **No booking details card** → check both switches (intake link and booking details in the app) and that the office sent a link for that booking.
> - **An old booking is not found** → check that the system's import is done (chapter 34) and that the phone number used for the booking is the account's number.
