# 01. What Uzipsa is

## In this chapter

What kind of program Uzipsa is, which parts it is made of, and who can see what. You do not click anything yet. Just read.

## Before you start

- Nothing. This chapter is reading only.

## 1.1 Uzipsa in one line

Uzipsa is a home-cleaning platform that handles **bookings, payments, partner payouts and backups** in one place. The owner of a cleaning company **installs it on the company's own server**. Customer data is stored on the server the owner chooses.

| Who | What they get |
|---|---|
| **Customers** | Browse services and prices, book a date, pay in the app, follow the job's progress, and chat with the team |
| **Partners (cleaners)** | See assigned jobs, check in on site, review settlements. Team members can be invited by phone number |
| **Owner** | Handle quotes and bookings in a web console, assign partners, check payments and payouts. Backups and weekly updates run on the server |

## 1.2 The parts of Uzipsa

Uzipsa has five parts. All of them use **one domain** (for example `example.co.kr`).

| Part | Who uses it | Where to open it |
|---|---|---|
| **Server** | Every app connects to it. Nobody uses it directly | One server in a cloud (AWS or another) |
| **Admin console** | Owner, admins, consultants | `https://example.co.kr/admin/` (PC or phone browser; can be installed like an app) |
| **Customer app** | Customers | Android and iPhone app. Web version at `https://example.co.kr/app/` |
| **Partner app** | Cleaners and their team members | Android and iPhone app |
| **Website** | First-time visitors | `https://example.co.kr/` (company page, terms of use, privacy policy) |

![Customer app home screen](../img/en/customer-home.png)

![Partner app job list](../img/en/partner-jobs.png)

### What is inside the server

Everything runs on one server. You do not rent a separate database.

| Piece | What it does |
|---|---|
| Web server (Caddy) | Receives connections from outside. Gets and renews the HTTPS security certificate automatically. Web traffic comes in on ports 80 and 443 |
| API | The brain used by the customer app, partner app and console. Handles bookings, payments, payouts and chat |
| Database (PostgreSQL 17) | Stores every record. Reachable only from inside the server |
| Backup | Makes a backup on the server every day at 03:30 (kept 14 days). Can also send copies to outside storage (chapter 17) |

### Outside services Uzipsa connects to

You connect these services under **[Setup]** in the console (Part 3).

| Connection | What it does | Chapter |
|---|---|---|
| Toss Payments | Payments (optional), automatic partner payouts (optional) | 12, 13 |
| Solapi | SMS, KakaoTalk AlimTalk | 14 |
| Kakao, Naver, Google, Apple | Social sign-in | 15 |
| Firebase | App push notifications | 16 |
| S3-compatible storage (Cloudflare R2 and others) | Offsite backup | 17 |

## 1.3 Who can see what (roles)

| Role | Label on screen | Uses | What they can do |
|---|---|---|---|
| Owner | **Owner** | Console | Every menu. Only the owner can make the first save of a payment card (Toss Payments) or unlock it |
| Admin | **Admin** | Console | Every menu (except the owner-only actions) |
| Consultant | **Consultant** | Console | Only the menus marked "everyone" in the table below |
| Partner and team member | - | Partner app | Only their own assigned jobs and their own payouts |
| Customer | - | Customer app | Only their own bookings, payments and chats |
| Developer (licensor) | - | Server, builds | Installs the server, builds the apps, deploys and maintains. Gets into the console only if the owner creates an admin account under **[Staff]** |

> **Warning** The owner account must be created **by the owner personally** (chapter 6). The owner password is the key that guards the payment cards and the server. If someone else creates it, that person knows the key.

### Console menus and who sees them

In the same order as the console's side menu. Each menu is explained in chapter 8 and Part 4.

| Menu | Who sees it |
|---|---|
| **[Dashboard]** | Everyone |
| **[Bookings]** | Everyone |
| **[Quote desk]** | Everyone |
| **[Inbox]** | Everyone |
| **[Catalog & prices]** | Everyone |
| **[Coupons & content]** | Everyone |
| **[Partners]** | Everyone |
| **[Settlements]** | Everyone |
| **[Finance]** | Admins and owner |
| **[Subscriptions]** | Everyone |
| **[Customers]** | Everyone |
| **[Staff]** | Admins and owner |
| **[My account]** | Admins and owner |
| **[Setup]** | Admins and owner |
| **[Operating rules]** | Admins and owner |
| **[Notification text]** | Admins and owner |
| **[System status]** | Everyone |
| **[Activity log]** | Admins and owner |
| **[Account deletion and data requests]** | Everyone |
| **[Renewal calendar]** | Admins and owner |

("Everyone" = owner, admins and consultants)

![Admin console dashboard](../img/en/console-dashboard.png)

## 1.4 Main features

### Bookings
- A fixed price per service, prices calculated from the catalogue
- Services chosen by count (air conditioners, sofas and so on) are priced per option count with a multi-item discount
- Move-in and move-out cleaning starts with a questionnaire and a quote from staff. With consultation-first off, a deposit (10% of the quote) is taken first
- Rescheduling and cancellation (refunds follow the cancellation policy)
- Consultation-first (the default): a booking request is a consultation request and nothing is charged. Staff reply with a quote and a payment request, which the customer pays in full before its payment deadline (chapter 19)
- Waitlist, subscriptions with renewals, peak pricing, tips

### Payments and payouts
- Toss Payments checkout: cards, easy-pay, bank transfer, virtual account, phone (switched per method)
- Toss Payments is the only gateway
- Payment reconciliation that finds payments that do not match
- Cash receipts and tax invoices
- Points and coupons
- Partner payouts: by default the owner transfers money in a banking app and records it as done. With Toss Payments payouts connected, payouts can be sent automatically
- VAT and withholding exports (CSV)

### Staff and quality
- Staff accounts with password sign-in (important actions ask for the password again)
- Partner team invites (invited by phone number; they see only assigned jobs)
- Ratings and quality records, no-show tracking
- Activity log

### Security and privacy
- Integration keys and sensitive values are stored encrypted
- Sign-in attempts and code requests are limited, with longer lockouts after repeated failures
- Data access and deletion requests; account deletion also unlinks social sign-in
- Retention settings, a breached-password check

### Backups and operations
- Daily server backup at 03:30 (kept 14 days)
- Encrypted backup to outside (S3-compatible) storage
- Automatic update every Monday at 04:00. A backup is made first, and if the new version does not respond, the old version comes back automatically
- HTTPS certificates issued and renewed automatically
- Korean and English screens (texts and notifications go out in the receiver's language)

### Chat and notifications
- Real-time chat between customers, partners and the owner, with quote cards
- App push, SMS, KakaoTalk AlimTalk

## If something goes wrong

| If this happens | Do this |
|---|---|
| Only a few menus show in the console | You may be signed in as a consultant. Menus marked "Admins and owner" in the table above show only to admins |
| You cannot save a payment card | Only the owner account can make the first save of a payment card (chapters 9 and 12) |
| A feature your company needs is not in the list | A feature that is not in this book does not exist yet. Ask the developer |
