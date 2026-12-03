# 08. Console tour

**In this chapter:** see how the admin console is laid out and what each menu item does.
You also learn the quick-jump keys, the password prompt that appears before sensitive actions, and the **[My account]** page.

> **Before you start**
> - The owner account email and password you created in chapter 6
> - Chrome or Edge on a computer. A phone browser also works.

---

## 8.1 The layout

The console has two layouts, depending on the width of the screen.

**On a computer (wide screen)**

![The console on a computer: menu on the left, content on the right](../img/en/console-menu-desktop.png)

1. Open the console address (for example `https://example.co.kr/admin/`) and sign in as in chapter 6.
2. Look at the left side. At the top is the title **[service name] Operations console** and the theme button. The first part of the title follows the service name on **Business profile** (chapter 28). Its picture shows the current mode: auto (A), sun or moon.
3. Below it is the **[Search or jump]** box. It shows `Ctrl K` on the right.
4. Below that, the menu items run down the side. The item you are on is highlighted.
5. At the bottom of the menu are **[Open-source licenses]**, **[Sign out]** and the copyright line.
6. The large area on the right shows the page you picked.

**You should now see:** the menu on the left and the **[Dashboard]** on the right.

**On a phone (narrow screen)**

![Phone width with the menu drawer open](../img/en/console-menu-phone.png)

1. Tap the three-line button (☰) at the top left.
2. The menu drawer slides in from the left. It holds the same items as the computer menu.
3. Tap an item. The drawer closes and that page opens.
4. The top bar shows the name of the page you are on.
5. The magnifier button at the top right opens the **[Search or jump]** window (8.3).

> **Tip** Change light or dark mode with the theme button at the top (**[Change theme]**). Pick **[System]**, **[Light]** or **[Dark]**.

> **Tip** The console always opens in Korean, whatever your computer (browser) language is. Tap **English** at the bottom of the menu to switch at once, and **한국어** to switch back. The choice is remembered in that browser (or, in the phone app, on that phone).

---

## 8.2 Every menu item

The items appear in this order. When "Who sees it" says **Admins only**, a Consultant account does not see that item at all.
The owner is also an admin, so the owner sees all 20 items.

| # | Menu item | What it is for | Who sees it | More |
|---|---|---|---|---|
| 1 | **[Dashboard]** | Today's jobs, open quotes, unread chats and other numbers at a glance | Everyone | Ch. 19 |
| 2 | **[Bookings]** | The booking list and booking details | Everyone | Ch. 19 |
| 3 | **[Quote desk]** | Answer quote requests. A red number shows open quotes | Everyone | Ch. 19 |
| 4 | **[Inbox]** | Customer chats. A red number shows unread chats | Everyone | Ch. 19 |
| 5 | **[Catalog & prices]** | Create and edit services and prices | Everyone | Ch. 18 |
| 6 | **[Coupons & content]** | Coupons, content, growth and campaigns | Everyone | Ch. 22 |
| 7 | **[Partners]** | Partner (cleaner) list and profiles | Everyone | Ch. 20 |
| 8 | **[Settlements]** | Partner settlements and payouts | Everyone | Ch. 21 |
| 9 | **[Finance]** | Finance overview, tax data, downloads | Admins only | Ch. 21 |
| 10 | **[Subscriptions]** | Recurring cleaning subscriptions | Everyone | Ch. 19 |
| 11 | **[Customers]** | Customer list and points | Everyone | Ch. 20 |
| 12 | **[Staff]** | Invite and manage console staff (admins, consultants) | Admins only | Ch. 20 |
| 13 | **[My account]** | Your own security settings, owner handover | Admins only | 8.5 |
| 14 | **[Setup]** | Get ready to launch: business profile, payments, SMS, sign-in and other connections | Admins only | Ch. 9–17 |
| 15 | **[Operating rules]** | Number rules: business limits, marketing sends, points, partner quality, server and alert thresholds | Admins only | Ch. 23 |
| 16 | **[Notification text]** | The text customers and cleaning teams see in app alerts and the inbox | Admins only | Ch. 23 |
| 17 | **[System status]** | Server health, connected services, updates | Everyone | Ch. 26 |
| 18 | **[Activity log]** | Who changed what, and when | Admins only | Ch. 23 |
| 19 | **[Account deletion and data requests]** | Find a customer by phone number, give a data copy (CSV) or delete the account | Everyone (deletion: admins only) | Ch. 23 |
| 20 | **[Renewal calendar]** | Renewal dates for domains, hosting, store and SMS accounts. A text goes out 30 and 7 days before each date | Admins only | Ch. 23 |

> **Warning** A Consultant account misses the 8 admin-only items and sees 12. So the item numbers (and the number keys below) differ from the owner's screen.

---

## 8.3 Jump quickly: the Search or jump window

![The Search or jump window with text typed](../img/en/console-palette.png)

**Go to a menu item**

1. Hold `Ctrl` and press `K`. (On a Mac, `⌘ Command` + `K` also works.)
   You can also click the **[Search or jump]** box at the top left.
2. A window with a text box opens. The box says **Type a section or booking number** in grey.
3. Type part of the item's name. Example: `Settle`
4. Only matching items stay in the list. Press `Enter` for the top one, or click another one.

**You should now see:** the window closes and that page opens.

**Open a booking by its number**

1. Press `Ctrl` + `K`.
2. Type at least 3 characters of the booking number. When no menu name matches, the list shows **Open booking: (your text)**.
3. Click that line or press `Enter`.

**You should now see:** the console switches to **[Bookings]** and opens that booking's detail page.

**Number keys**

- `Ctrl` + `1` to `Ctrl` + `9` jump to the 1st to 9th item in your menu.
- The Search or jump list shows the key (for example `Ctrl 1`) next to each of the first nine items.
- On the owner's screen: `Ctrl` + `1` Dashboard, `Ctrl` + `2` Bookings, `Ctrl` + `3` Quote desk, `Ctrl` + `4` Inbox … `Ctrl` + `9` Finance.

---

## 8.4 Signing out, and the password before sensitive actions

**[Sign out]**

1. Go to the bottom of the left menu (on a phone, the ☰ drawer).
2. Click **[Sign out]**.

**You should now see:** the sign-in page.

> **Warning** On a shared computer, always **[Sign out]** when you finish.

**The window "Confirm your password"**

Actions that touch money, personal data, accounts or the server ask for the password again, even while you are signed in.
Examples: viewing a partner's bank account, showing a partner's full identifier, running payouts, downloading finance data, exporting or deleting a customer's data, saving a payment card, server jobs.

![The password window before a sensitive action](../img/en/console-stepup-prompt.png)

1. Click the action. The **Confirm your password** window opens.
2. Type the password you sign in with into **Password**.
3. Click **[Confirm and continue]**.

**You should now see:** the window closes and the action goes ahead.
A confirmation lasts 5 minutes. An owner action uses it up, so each owner action needs the password again. More in 6.5.

---

## 8.5 My account

![The owner's My account page](../img/en/console-my-account.png)

1. Click **[My account]** in the left menu.
2. If the top card says **My account · Owner**, you are signed in as the owner.

**You should now see:** the cards **Alert phone**, **[Change password]**, **[Sign out everywhere]** and **[Hand over the owner role]**, one under the other.

The actions on this page ask for the password once more (the **Confirm your password** window in 8.4). Owner actions need a new entry each time (6.5).

### Alert phone

The owner's mobile number for important alerts by SMS. If none is set, the card says **Not set. Add one to get important alerts by SMS.**

1. On the **Alert phone** card, click **[Change number]**.
2. Type the number into **Mobile number starting with 010**.
3. Click **[Change number]** at the bottom of the window.
4. If the password window opens, type the password and click **[Confirm and continue]**.

**You should now see:** **Alert number updated** at the bottom of the screen. The old number gets an SMS about the change.

### Change password

1. On the **[Change password]** card, click **[Change password]**.
2. Fill in **Current password** and **New password**. The new password needs at least 12 characters.
3. Click **[Change password]** at the bottom of the window. The current password is the check, so no password window opens.

**You should now see:** **Password changed. Please sign in again.** and the sign-in page. Every device is signed out.

### Sign out everywhere

Use this if a phone or computer is lost. The card shows **Signed-in devices**.

1. Click **[Sign out everywhere]**.
2. In the **Are you sure?** window, click **[Sign out everywhere]**.
3. If the password window opens, type the password and click **[Confirm and continue]**.

**You should now see:** **Please sign in again**. This device is signed out too. This cannot be undone.

### Hand over the owner role

Give the owner role to another admin. Your account then loses owner powers.

1. Check that the new owner is already an admin under **[Staff]** and has signed in once (chapter 20).
2. Click **[Hand over the owner role]**.
3. Pick the person in **New owner**.
4. In the **Are you sure?** window, click **[Hand over the owner role]**.
5. If the password window opens, type **your own** password and click **[Confirm and continue]**.

**You should now see:** **Owner role handed over. This account no longer has owner actions.**

> **Warning** With no other active admin, you see **No other active admin to hand over to** and cannot hand over.

### Signed in as an admin who is not the owner

The top card says **Only the owner can change account security and server settings.**
Nobody can take the owner role from the console. If there is no owner, or the owner account is lost, it is recovered on the server with `sudo dahae owner-reset`. Handing the role over asks for the password and the new owner's email typed out.
Pressing it asks for your password once more.

---

## If something goes wrong

| What you see | Why | What to do |
|---|---|---|
| No **[Setup]**, **[Staff]** or **[Finance]** in the menu | You signed in with a Consultant account | Sign in with an admin account |
| **The current password is wrong** in the password window | The password was mistyped | Type the password you sign in with again |
| **Too many wrong passwords. Try again in about 15 minutes.** | Several wrong passwords locked the account | Wait about 15 minutes, then try again |
| **Enter your password again to continue.** | The password window was closed | Click the action again and enter the password |
| The console shows Korean | Korean is the default | Tap **English** at the bottom of the menu |
| The **[My account]** page looks broken or its buttons look wrong | Possibly a layout problem (to be confirmed) | Widen the browser window; if it stays, tell your developer |
