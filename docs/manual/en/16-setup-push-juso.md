# 16. Push, address search

**In this chapter**
You connect two things.
**App push (Firebase)** shows notifications on phones, and **Address search (juso.go.kr)** helps customers find their address.
Each is one card, and they don't depend on each other. Do only the ones you need.

> **Before you start**
> - Push: a Google account, and **the same Firebase project the app builds use**
> - Address search: an account at business.juso.go.kr. Approval can take about a day.

## 16.1 App push (Firebase)

### At Firebase

1. Sign in at console.firebase.google.com.
2. Create a project. If your developer already made one for the apps, use **that project**. A different project means no push arrives.
3. Click the gear at the top left, then **Project settings**.
4. Click the **Service accounts** tab.
5. Click **Generate new private key**, then confirm.
6. A `.json` file downloads.

### In the console

1. Open the downloaded `.json` file in **Notepad** (right-click the file → Open with → Notepad).
2. Press `Ctrl + A` to select all and `Ctrl + C` to copy.
3. Open **[Setup]** → **App push (Firebase)**.
4. Click **Service account key (.json contents)** and press `Ctrl + V`. Everything from the first `{` to the last `}` must be there.
5. Click **[Save]**.
6. Click **[Check connection]**.

You should now see: **Connected** in green.

![App push (Firebase) card](../img/en/console-setup-push.png)

> **Warning** This `.json` file is a key to your server. After pasting it, delete it from Downloads or keep it only somewhere safe. Never send it by email or chat.

## 16.2 Address search (juso.go.kr)

Without it, customers type their address by hand in the customer app. With it, they search road addresses and pick one.

### At the juso site

1. Sign up at business.juso.go.kr.
2. Apply for the **road address search API**.
3. Wait for approval. It can take about a day.
4. Once approved, copy the **confirm key (confmKey)**.

> **Note** Check on the juso site how long the key is valid and whether it is a development or production key (**to be confirmed**).

### In the console

1. Open **[Setup]** → **Address search (juso.go.kr)**.
2. Paste into **Confirm key**.
3. Click **[Save]**.
4. Click **[Check connection]**. The server runs one test address search.

You should now see: **Connected** in green.

![Address search card](../img/en/console-setup-juso.png)

## If something goes wrong

| You see | Do this |
|---|---|
| **The service account file isn't valid.** | Only part of the `.json` was pasted. In Notepad, press `Ctrl + A` and copy it all again. |
| Push card shows **The key was rejected. …** | Generate a new key in Firebase and paste it again (unlock needed, chapter 9). |
| No push arrives on phones | Ask your developer whether the console and the app builds use the same Firebase project. |
| Address card shows **Could not reach the service. Try again shortly** | Check the key and that approval has finished. The juso site may be down for a moment; try again in a few minutes. |
