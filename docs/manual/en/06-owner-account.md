# 06. Owner account and password confirmation

## What you do in this chapter

**[Owner]** Use the setup code to create the **owner account** in the console, add your **phone number for owner alerts**, and set a password of **12 characters or more**. Last, install the console on your PC and phone like an app.

This edition has **no two-step sign-in (no authenticator app codes) and no recovery codes.** You sign in with your email and password. For the few actions only the owner can take, the console asks you to **enter your password again**, and your phone gets an **SMS alert**.

## What you need

- The **setup code**, 12 characters (`XXXX-XXXX-XXXX`, see 6.2)
- **Your mobile number** (the number that receives owner SMS)
- A computer and a browser (Chrome or Edge recommended)
- The **email address** for the owner account
- A password manager
- Time: about 10 minutes

## 6.1 Why the owner must create the account

> **Caution** Create the owner account **yourself**. Do not ask the developer to create it for you.

- Only the owner should know the owner password. Only the owner can take the important actions, such as adding admins, paying out, or transferring the owner role.
- Later, the developer can create separate admin accounts for staff under **[Staff]** (chapter 20).

## 6.2 Get the setup code

The setup code has 12 characters and looks like `ABCD-2345-EFGH`. Where you find it depends on how you installed.

| How you installed | Where the setup code is |
|---|---|
| One-line AWS command (chapter 4) | Shown on the server with a command (steps below) |
| Install page (chapter 7) | The code under **3. Install code** on the install page |
| One-line installer in a black window (chapter 7) | The `Setup code:` line at the end of the install |

### Installed on AWS

Usually the developer reads the code from the server during a call. To read it yourself:

1. Open the Session Manager black window as described in 5.5.
2. Paste this line and press Enter:

   ```
   sudo dahae setup-code
   ```

3. A code like `XXXX-XXXX-XXXX` appears on one line. Write it down.

**Success looks like:** a 12-character code on one line.

> **Note** The setup code works for **7 days after installation**. After 7 days, run `sudo dahae setup-code --renew` on the server to get a new one. Once the owner account exists, the code is no longer used.

## 6.3 Create the owner account

1. In a browser on your computer, open `https://example.co.kr/admin/` (use your own domain).
2. The screen **Welcome! Create the owner account** appears.
3. In **Setup code**, type the 12 characters. Dashes are optional. Upper or lower case both work.
4. In **Name**, type the owner's name.
5. In **Email**, type the email for the owner account. You use it to sign in.
6. In **Password**, type a password of **12 characters or more**. Create it in your password manager and save it there.
7. Press **[Create account and start]**.

**Success looks like:** the account is created and the console home screen appears.

> **Tip** Common passwords (ones on leaked-password lists) are refused. You will see **Check the entries**. Choose a different password.

## 6.4 Add the owner's phone number (required)

The owner's phone number is the **only way alerts reach you by text**. Without it, these actions are **blocked**:

- Adding an admin account, and turning an admin account back on
- Handing the owner role to another admin
- Resetting the owner password
- Marking a payout as **not sent**

1. In the console's left menu, open **[My account]**.
2. In the **Owner alert phone** card, press **[Change number]** (or **[Add]**).
3. Type your mobile number and save.

**Success looks like:** the card shows the masked number (for example `010-****-5678`). If no number is set, the card says "Not set" and lists the blocked actions.

> **Note** When you change the number, the old number also gets a text about the change, so you notice any change you did not make.

## 6.5 Confirm with your password (owner actions)

When you start an owner-only action (including the ones in 6.4), the console asks you to **enter your password again**.

1. Press the action button. The **Enter your password again** box appears.
2. Type the owner password and press **[OK]**.
3. The action completes.

> **Caution** One password entry covers **one owner action only**. The next owner action asks for the password again. After a few minutes it also asks again.

> **Note** A wrong password counts toward a short lockout. Wait a few minutes and try again.

After an owner action, your phone gets an **SMS alert**. If you did not expect a change, contact the developer at once.

## 6.6 Sign in afterwards

1. Open `https://example.co.kr/admin/`.
2. The console sign-in screen appears.
3. Type the owner's email in **Email**.
4. Type the password in **Password**.
5. Press **[Sign in]**.

**Success looks like:** the console dashboard opens. There is no second sign-in screen.

### Forgot the password (owner password reset)

The owner password cannot be changed from the console alone. A one-time **reset code** from the server is needed.

1. The developer (or whoever runs the server) runs `dahae owner-reset` on the server to get a **reset code**. The code works for **1 hour**.
2. On the sign-in screen, press **[Forgot password?]**.
3. Enter the email, the reset code, and a new password (12 characters or more).

**Success looks like:** "Password changed" appears, and every earlier sign-in ends. Sign in again.

> **Caution** The reset works **only when the owner's phone number is set**. Without a number the server refuses the reset. So finish 6.4 first.

## 6.7 When the "Enter server address" screen appears

The console runs in a browser and asks for no server address in the browser or in the installed console in 6.9. This screen appears only in the separate installed console program that the developer may build.

1. On **Enter server address**, type a server address that starts with `https://`, such as `https://example.co.kr`.
2. Press **[Save and continue]**.
3. To change the address later, press **[Change server address]** under the sign-in screen.

## 6.8 Make a copy of the secret keys (do this)

> **Caution** Without the server's secret key file (`/opt/malkkeum/.env`), **an external backup cannot be restored.** If you lose the server, you also lose the keys, so keep a copy of the keys outside the server.

Make the copy in the console, signed in as the owner.

1. In the left menu, press **[System status]**, scroll down to the **Server update** card.
2. Under **Recovery** → **Download the secret key copy**, type a **passphrase (12 characters or more)** in **Passphrase**, and the same again in **Passphrase again**.
3. Press **[Make and download]**, type your **owner password** when asked, and press **[Continue]**.
4. The browser downloads a file named like `dahae-keys-date-time.env.enc`. Keep it on a USB stick or in your password manager.
5. Write the passphrase down **separately from the file** (for example in your password manager).
6. When the dialog **Kept off the server** asks whether you moved the file off the server, confirm it only if you did.

**Success looks like:** the screen shows **Recorded as kept off the server.** Every step and related text is in chapter 26 (Recovery: download the secret-key copy) and section 27.4.

> **Caution** Do not paste the key file or the passphrase into a chat message or an email body.

## 6.9 Install the console like an app

The console opens in the browser with no program to install, and you can **install it like an app**. The installed app appears under the company name with the word "admin".

> **Note** The browser button names below are not yet confirmed on every device (**to verify**). They may differ slightly by browser version.

### Windows PC (Edge or Chrome)

1. Open `https://example.co.kr/admin/` in **Edge** or **Chrome**.
2. Press the **Install app** icon (a ⊕ shape) at the right end of the address bar.
3. Press **Install**.
4. If there is no icon, open the browser menu (⋯ or ⋮) > **Apps** (or **Install app**) > **Install this site as an app**.

**Success looks like:** a console icon with the company name appears in the Start menu and on the taskbar.

### Android phone (Chrome)

1. Open the console address in **Chrome**.
2. Press **⋮** at the top right.
3. Press **Install app** (or **Add to Home screen**).

### iPhone (Safari)

1. Open the console address in **Safari**.
2. Press the **Share** button at the bottom.
3. Press **Add to Home Screen**.

**Success looks like:** a console icon appears on the home screen and opens the sign-in page.

> **Tip** After an update, close the installed console app once and open it again.

## Common problems

| Message on screen | Meaning and fix |
|---|---|
| **The setup code does not match** | Check the code again. The digits 0 and 1 and the letters O, I and L are not used in codes. |
| **The setup code has expired (7 days). …** | Run `sudo dahae setup-code --renew` on the server, or ask the developer for a new code. |
| **Password must be at least 12 characters** | Make the password 12 characters or more. |
| **Check the entries** | Check the email shape, that the name is not empty, and that the password is not too common. |
| **Email or password is wrong** | Check the email and password. If you forgot the password, see the reset in 6.6. |
| **Too many attempts. Try again in a few minutes.** | Wait a few minutes, then try again. |
| **Add the owner's phone first** | Go back to 6.4 and add the owner's mobile number. Then repeat the action. |
| **Enter your password again** | Enter your password as in 6.5 and press the action again. |
| You lost both the password and the phone | You cannot fix this alone. Contact the developer. The server can issue a reset code (the phone number must be set for the reset to work). |
