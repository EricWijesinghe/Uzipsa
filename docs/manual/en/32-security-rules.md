# 32. Security rules

**In this chapter:** the rules you and your staff must keep to protect customer data and money. The rules are short, but missing even one can cause an incident. Make sure your staff read this chapter too.

> **Before you start**
>
> - A password manager app. The company decides which one to use.
> - A screen lock on your phone (PIN or fingerprint).

---

## 32.1 Never put secrets in chat

Secrets are passwords, payment and SMS keys, webhook secrets, setup codes, the owner password reset code, the secret key copy and its passphrase.

1. Do not write secrets in **KakaoTalk, text messages, email bodies or documents**.
2. Keep secrets in a **password manager**.
3. If you must pass one to someone, use something that leaves no written record, such as a **phone call**. Send the user name and the password by different routes (for example the user name by email, the password by phone).
4. Copy payment and SMS keys from the company's site and **paste them straight into the console's [Setup] card.** Do not leave them in Notepad or a chat on the way. Clear Notepad after pasting.
5. If a screenshot you send shows a key or code, cover it before sending.

> **Tip** Keys saved in the console are encrypted on the server. After saving they only show masked, like `••••`. The console is the safest place to keep them.

---

## 32.2 The owner's password and phone

1. **The owner creates the owner account personally.** Saving payment cards, creating admin accounts and server jobs ask for the owner's password once more. If the developer creates it, the developer knows that password (chapter 6).
2. Make the owner password **12 characters or longer** with a password manager, and keep it only there. Do not reuse a password from another site.
3. **Never share** the owner password. Give the developer a separate admin account under **[Staff]**.
4. Always use a **screen lock** on the phone, all the more if the console stays signed in on it.
5. If a phone or PC is lost, use **[My account]** → **[Sign out everywhere]** and **[Change password]** from another device (chapter 8).
6. If you forget the password, get a one-hour, one-time code with `sudo dahae owner-reset` on the server and set a new password on the sign-in screen (chapter 6, 6.6). Only someone who can open the server can make that code.

> **Warning** If anyone asks for your password or a reset code by phone or message, never give it. Your developer has no reason to ask for your owner password either.

---

## 32.3 Using the console

1. Give **every staff member their own account**. Never share one account between several people. That way **[Activity log]** shows who did what (chapters 20, 23).
2. Give only the access people need. Staff who handle only bookings and chat are **Consultant**; only people who must change settings are **Admin**.
3. If your developer needs an admin account, create a separate one in **[Staff]**. When the work is done, **[Deactivate]** it.
4. On a PC that several people use, click **[Sign out]** when you finish.
5. Saved setup cards lock by themselves, and only the owner can unlock them. If you unlocked one, lock it with **[Lock now]** as soon as you finish. Even if you do not, it locks again by itself after 5 minutes (chapter 9).
6. Actions with money, personal data, accounts or the server (payouts, showing an account, customer data copies, account deletion, payment cards, server jobs) ask for the password again. This is normal, even if it feels slow. It checks that the person really is who they say.
7. Sensitive values such as a partner's bank account or resident number are **logged every time they are viewed**. Open them only when you must (chapters 20, 21).

### Sign-in choices and app lock

This works only after the developer turns on the **Sign-in choices and app lock** switch (it starts off).

1. Under **[Operating rules] > [Sign-in]**, set the lowest sign-in each role must use.
   - **Consultant minimum sign-in**: password or authenticator code. An admin can change it.
   - **Admin minimum sign-in**: password, authenticator code or passkey. Only the developer changes it, and only to a step the developer's own account already has.
   - **Team app lock**: **Registered phone only** keeps today's text code on the registered phone. **PIN or fingerprint lock required** makes the team app ask for a PIN to be set when it opens.
2. Staff below the minimum set up the authenticator app at their next sign-in. Nobody already signed in is thrown out.
3. Each person sees their minimum under **[My account] > [Sign-in]**, chooses what is asked first (authenticator code or passkey), and sees the phones signed in to the console app. A lost phone is cut off at once with **[Sign this phone out]**.
4. The console phone app and the team app can be locked with **App lock**: a 6-digit PIN and, if wanted, fingerprint or face. It asks when the app opens and after more than a minute in another app.
5. Five wrong PINs sign that phone out; sign in again as usual.
6. The PIN and fingerprint stay on the phone. The server knows only which lock a phone uses.
7. Admins sign out a single phone of an account below them under **[Account]**. Admin phones are the developer's.
8. Before turning the switch on, the developer sets an app lock in the console app on their own phone.

---

## 32.4 If you use AWS

1. **Do not create AWS access keys (long-term keys).** Server deploys run with temporary permissions and no keys (chapter 3).
2. Always turn on **MFA** for the developer's AWS account (`dahae-deployer`) (chapter 3).
3. Create the permissions boundary policy `dahae-boundary` but **attach it to nobody** (chapter 3).
4. Do not use the AWS root account (the one you signed up with) day to day. Turn on MFA for the root account too.
5. Keep AWS sign-in details in the password manager and pass them on as in 32.1.

---

## 32.5 When a staff member leaves

Do the checklist in chapter 31, 31.7, on the same day.

1. In **[Staff]**, click **[Deactivate]**.
2. If that person was the owner, do **[Hand over the owner role]** first. The owner account cannot be turned off.
3. Change the passwords of company services that person knew.
4. If that person handled keys, issue new keys and put them in **[Setup]**.

If the phone was only lost, use **[Sign out on every device]** under **[Account]** instead (20.5).

### Temporary passwords

- A temporary password is shown once. Only a scrambled value is stored; nobody can read it back.
- The staff member signs in within 24 hours and chooses their own password. After that, an admin issues a new one.
- The temporary password itself, passwords under 12 characters and widely known passwords cannot be chosen.
- Who issued one to whom and when is in the audit log. The password is never in the log or in a text.
- Going back to a release before 3.5.2 leaves a temporary password working as a plain password with no forced change. If that happened, have that person change it at once.

### Breached password check

With **Breached password check** on under **Developer settings** (it starts off):

- When a staff password is set (after a temporary password, a text-code reset, an owner change, a new staff account), it is checked against lists of passwords leaked elsewhere and refused if it is on one.
- The last 5 passwords (the current one included) cannot be used again.
- It is checked at sign-in too. A leaked password shows **Breached password** under that account's **[Account]**, and a new password must be chosen before the sign-in finishes; accounts with a second step do that step first.
- The password never leaves the server; only the first 5 characters of its scrambled form go to the check service (api.pwnedpasswords.com).
- If the check service does not answer within 2 seconds, the password is let through, so a down service never blocks sign-in.
- Before switching it on, **[Breach test]** must answer that the check works. If it says the server cannot be reached, ask the developer to check the server's outside connection.

---

## 32.6 Customer personal data

1. When a customer asks for their data, **first check it is really them using their registered phone number** (chapter 23).
2. A data copy file from **[Account deletion and data requests]** goes **only to that customer**. Do not send it to anyone else or keep it on the PC. Delete it from the PC after handing it over.
3. Do not save customers' phone numbers or addresses in your personal phone contacts.
4. Account deletion cannot be undone. Check once more with the customer before running it.
5. Partner (pro) account deletion and data copies cannot be done in the console yet. Send those to your developer.

---

## 32.7 The server

1. **Do not edit** the server's `.env` file by hand. A wrong edit stops every connection.
2. **Do not change** the server's `DATA_KEY`. Saved keys and offsite backups would become impossible to open. If it must change, the developer does it.
3. Only you and your developer hold server access (AWS account, server company account).
4. Do not turn off the weekly automatic update. Security fixes arrive through updates. Only the latest stable and beta versions get security fixes.
5. Keep the secret key copy and its passphrase in different places (chapter 27).

---

## 32.8 What the server does for you

The server and installer protect you in these ways without you doing anything.

- Staff sign in with a password and enter it again before important actions. Passwords need 12 characters or more, and ones on the breached-password list are refused.
- Too many wrong passwords (sign-in and the password window together) lock the account for a short time and send the **Suspicious sign-in activity** alert.
- Keys saved in the console and values such as partner bank accounts are stored encrypted.
- **[Activity log]** and consent records cannot be edited or deleted.
- Personal data whose keeping period has ended is deleted automatically.
- The server gets automatic security updates and SSH intrusion blocking (fail2ban). The server firewall (only 22, 80 and 443 open) is turned on automatically by the AWS install; on other clouds the installer asks (the default answer is "no"). If it is off, open only 22, 80 and 443 in the cloud's firewall screen (chapter 7).
- Backups are encrypted.

---

## 32.9 If you suspect an incident

Follow the steps in chapter 29, 29.9 straight away. And **always contact your developer**.

## 32.10 If you find a security problem in the program

If you find a security weakness in the Dahae program itself, **do not post it on a public board or in chat.** Report it privately as described in `SECURITY.md` in the Dahae repository (GitHub **Security → Report a vulnerability**). Do not include customer data in the report.

---

## 32.11 Company vault

The company vault keeps the logins staff share (website usernames and passwords), one-time codes, notes and documents in one place: **[More] > [Company vault]** in the console. It starts off; the developer turns it on after checking it.

**Who does what**

| Who | What they can do |
|---|---|
| Admin | Add, edit and delete items, choose who sees each |
| Consultant | Show and copy items shared with them (password asked again) |
| Team leader, worker | See shared logins only, in the team app under **[More] > [Shared logins]** (chapter 36) |
| Developer | All of the above, and **[Rotate vault keys]** |

1. **Sharing goes only to ranks below yours.** Admins share with consultants and teams.
2. **Every show and copy is logged** (who, when, which item), never the password itself. More than 30 shows an hour by one person are paused for a while.
3. A shown password **hides again after 30 seconds.**
4. A one-time code item shows **only the current 6-digit code**, never the key behind it.
5. Documents are **encrypted before they are stored.** Downloads work in the web console only.
6. Deleting an item erases the stored password and file **for good.** It cannot be undone.
7. When someone leaves, **change the passwords** of the items they could see and update them in the vault (32.5).

> **Warning** The vault is locked with the server's secret key (`DATA_KEY`). That is why a forgotten shared password can be found again, but **losing the secret key loses the whole vault.** Make the secret key copy as in 27.4. If you suspect the key leaked, follow 32.9 and change every password in the vault.

> **Warning** Keys only the developer should use (server keys, original payment secret keys) do not go in the vault. They stay in the console's **[Settings]** cards as now.

**The developer's order to turn it on**

1. Open the vault screen (it opens for the developer even while off).
2. Create a test item and click **[Show]** once.
3. Click **[Rotate vault keys]**. Every item's key is locked again under the new version; the content stays as it is.
4. Turn on **Company vault** under **Developer settings**. Without the three steps above, it does not turn on.

---

## If something goes wrong

> **If something goes wrong**
>
> - **A staff member sent a key in chat** → Treat the key as leaked: issue a new one on the company's site, put it in **[Setup]**, then revoke the old one (29.9).
> - **I forgot the owner password** → Set a new one with a code from `sudo dahae owner-reset` on the server (chapter 6, 6.6).
> - **Someone asks me for my password or a reset code** → Do not give it; tell your developer.
> - **I did not sign out on a shared PC** → Click **[My account]** → **[Sign out everywhere]**.
