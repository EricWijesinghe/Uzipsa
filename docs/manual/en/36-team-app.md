# 36. The team app (team leaders and workers)

**In this chapter:** sign-in, phone approval, the bottom tabs and **More**, the app lock and shared logins in the **Uzipsa Team** app used by team leaders and workers. It works once the developer turns on the **Team app and assignment board** switch (`docs/GO-LIVE.md`, stage 4).

> **Before you start**
>
> - The new team app build from the stores (3.8 or later).
> - Team leaders and workers registered with their phone numbers under **[Crews]** and **[Workers]** in the console.

---

## 36.1 First sign-in

1. The team app opens on **Team sign-in**. Sign in with the phone number the office registered.
2. Enter the **Phone number** and tap **[Send code]**.
3. Enter the **6-digit code** from the text and tap **[Sign in]**. There is no password.

You should now see: the tabs at the bottom (36.3).

- Team leaders and workers sign in on **one** phone only. If another phone is already signed in, **Waiting for this phone to be approved** shows (36.2).

## 36.2 Changing phones and approval

**What the team member does**

- With the old phone at hand: on the old phone, under **[Me]**, tap **[Move to the new phone]**. The old phone is signed out.
- If the old phone is lost: ask the office to approve, then tap **[Check approval]** on the new phone.

**What the office does**

1. In the console, open **[More] > [Team app phones]**. Phones waiting show under **Waiting**.
2. If it is really that person, tap **[Approve]**; otherwise **[Turn down]**. Find a lost phone under **All** and tap **[Cut off]**.

> **Warning** An approval request expires after a day. The team member then signs in again with **[Start over]**.

## 36.3 Bottom tabs and More

The bottom bar holds at most five tabs; the rest live under **More**.

| Who | Bottom tabs | Under More |
|---|---|---|
| Team leader | **Jobs**, **Work days**, **Chat**, **More**, **Me** | **Settle**, **Stats**, **Notices**, **Shared logins** (36.5) |
| Worker | **Work days**, **Chat**, **More**, **Me** | **Stats**, **Notices**, **Shared logins** (36.5) |

- **Jobs**: assigned jobs and field work (team leaders only).
- **Work days**: accept or decline offered work days.
- **Chat**: talk with the office and the team.
- **Me**: team leader or worker, approval state, **Signed-in phone**, **Language**, **Glass effect**, **[Sign out]**. The app opens in Korean; tap the **언어** row to switch to English (tap again for Korean). The phone remembers the choice.
- A worker who opens a leader's page by its address lands back on the first tab. The server checks every request too.

## 36.4 App lock

With **Sign-in choices and app lock** on, the team app can be locked with a 6-digit PIN and, if wanted, fingerprint or face (32.3).

1. Under **[Me]**, in **App lock**, tap **[Set a PIN]**, enter **New 6-digit PIN** and **Enter it again**, then **[Save]**.
2. If wanted, turn on **Also use fingerprint or face**.
3. When the app opens, and after more than a minute in another app, **The app is locked** shows. Enter the PIN or tap **[Open with fingerprint or face]**.

- Five wrong PINs sign that phone out; sign in again with a code.
- If the office sets **Team app lock** under **[Operating rules] > [Sign-in]** to **PIN or fingerprint lock required**, a phone without a lock sets a PIN before it shows any work.

## 36.5 Shared logins

Where team members see the logins (website usernames and passwords) the company vault shares with them (32.11).

- The **Shared logins** row under **More** shows only to team leaders and workers, and only while the developer has the **Company vault** switch on.
- With nothing shared, the page says so.
- Every show is recorded, and a shown password hides again after 30 seconds.

---

## If something goes wrong

> **If something goes wrong**
>
> - **The code does not arrive** → check that it is the number the office registered, then tap **[Send the code again]**.
> - **"Not approved yet"** → the office approves it under **[Team app phones]**.
> - **No Jobs tab** → workers have no Jobs tab. A team leader without it should check with the office that they are registered as a leader under **[Crews]**.
> - **No Shared logins** → the company vault switch is off, or nothing is shared yet.
