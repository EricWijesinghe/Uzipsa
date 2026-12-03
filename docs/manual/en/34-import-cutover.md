# 34. Importing the old systems and switching over

**In this chapter:** move the data of DODA's three current systems (the counselor program, CLEANUS and the old order system brain) into Uzipsa, then switch each system over to Uzipsa one at a time. The owner reads and signs off the check reports; the developer runs the imports and the switch-over on the server. The full order of switches is in `docs/GO-LIVE.md`.

> **Before you start**
>
> - DODA's database dump of each old system (one per system, `.sql` or `.sql.gz`).
> - For CLEANUS: the key that opens CLEANUS's customer phone numbers. The developer gives it with each import; the server never stores it.
> - The privacy policy update, approved and published by DODA. It must be live **before** any data comes in.
> - The developer console (developer) and the admin console (owner).

---

## 34.1 What moves

| System | What moves | What does not |
|---|---|---|
| Counselor program | Brands, sources, regions, quick tags, keyphones, 050 numbers, the call log (rings, memos, recording file names), the price table (brand × region × source, move-in cleaning) | Counselor accounts (linked to the staff member with the same name), keyphone Centrex passwords, the recording files themselves (they stay on the desk PCs) |
| CLEANUS | Bookings (brand, contract, assigned team leader, extras, time slot, stage, depositor name, size and more), team leaders (as team leaders, with their CLEANUS member id kept as an old number), contracts, two-level tags, archived texts, the list of inspection sign and contract files | Team leader passwords (they sign in to the team app with a texted code), office member accounts (invite them in the console), whole bank account numbers (only bank, holder and last 4 digits), subcontracted orders still open (they finish in CLEANUS) |
| brain | Orders (as phone bookings with their old order numbers), the price table (region × cleaning type, size bands and multipliers), estimate options (as add-ons), a read-only closing list of worker wallets, the list of job photos (they stay in Google Drive, 3 years after the visit) | Paying out wallet balances (never automatic; settle them in the old system first) |

- Imported bookings **trigger no texts, payments, points or notices.** Until a system is switched over, the old system texts its customers; from the switch-over, Uzipsa does.
- One customer is one record, matched by phone. Brands, regions, tags, keyphones and 050 numbers Uzipsa already has are joined, not doubled.

## 34.2 Who does what

| Who | Tasks |
|---|---|
| DODA (owner) | Give the developer the dumps and the CLEANUS key, read the check reports, confirm the decisions, sign off the final report, tell customers and staff the cutover date, stop new entries in the old system, settle the brain wallets |
| Developer | Upload dumps, dry runs, approve and commit reports, undo, the cutover checklist, old-address redirects |

The order is always **counselor program → CLEANUS → brain**. Move on after the previous system has run a week without trouble.

## 34.3 Upload a dump (developer)

1. Rename DODA's dump after its system: `counselor.sql.gz`, `cleanus.sql.gz` or `brain.sql.gz`.
2. Put it in the `import` folder inside the server's install folder. Only the server administrator (root) can enter it. Without the folder, the server answers that the dump folder is missing.
3. Start the server job **옛 시스템 자료 가져오기** (import the old system's data) with that system's name. The server reads the dump into a temporary database; a large dump takes tens of minutes (it stops after 30 minutes).
4. Note the dump's hash (sha256). The next step accepts it only with the same hash.

> **Note** (developer) Imports need the developer account and a fresh password check: `POST /v1/admin/import/batches` (`source`, `job_id`, `dump_sha256`), `…/{id}/dry-run`, `…/{id}/approve` (`report_hash`), `…/{id}/commit`, `…/{id}/revert`. For CLEANUS, send `cleanus_aes_keys` with the dry run and the commit.

> **Warning** Dumps hold customers' personal data. Never keep them on a PC, in a messenger or on GitHub; move them only to the server. The server deletes old dumps after 30 days.

## 34.4 Dry run and the check report

A dry run changes nothing; it writes a report of what the import would do. The developer sends the report to the owner.

What to read in the report:

1. **One line per table**: source rows → new, joined with existing, changed, unchanged, left out, gone from the source. Each line must end with **(수 맞음)** (counts match). **(수 안 맞음!)** means ask the developer.
2. **Customers**: how many phone numbers are existing customers and how many are new.
3. **Money by month**: bookings, quotes, deposits, extras, money received, cancellations. Match them with the old system's monthly totals.
4. **Tables not moved**: every table of the old system is listed as moved or not moved with the reason. Check that the ones not moved are really not needed.
5. **To check**: calls Uzipsa already has, memos longer than 2000 characters, calls answered on a mobile, and similar.
6. **Counselor program**: how many counselor accounts linked to a staff member with the same name, and how many did not. Invite the missing names as staff first, then dry run again.
7. **brain**: how many worker wallets still hold a balance or a pending withdrawal, and the totals. Settle them in the old system until they reach 0.
8. **CLEANUS**: later tasks — sign and contract files to copy once R2 access is given, subcontracted orders left in CLEANUS, office members to invite in the console.
9. The last line says either **승인할 수 있어요** (can be approved) or **승인할 수 없어요: …** (cannot be approved, with the reasons). Fix the reasons and dry run again.

You should now see: the report's last line is `승인할 수 있어요. 승인은 이 보고서의 해시로만 돼요.` (it can be approved, only by this report's hash).

## 34.5 Decisions (owner)

The report lists the owner's open choices with the default each one uses. If you want the other choice, tell the developer (the program has to change).

| Choice | Default |
|---|---|
| Deleted orders | Not moved |
| Office collection accounts | Not moved (deposits come through the Toss payment link) |
| Team leader payout accounts | Not moved; leaders enter them again in the app |
| Account numbers inside archived texts | Only the last 4 digits kept |
| Settlements of closed CLEANUS orders | No settlement records written |
| Text wording | DODA's edited CLEANUS wording replaces the default |
| Region list | CLEANUS's city and county list |
| Inspection sign and contract files | Listed now, copied once DODA gives R2 read access |
| Subcontracted orders still open | Finish in CLEANUS |
| CLEANUS team leaders | Moved as team leaders; they sign in to the team app with a texted code |

## 34.6 Approve and commit (developer)

1. When the owner says the report and decisions are fine, the developer approves it by the report's hash. If the source changes after approval, the commit is refused (`import_report_changed`): dry run again.
2. Under **[Settings] > Developer settings**, turn on that system's import switch: **Counselor data import**, **CLEANUS data import** or **Old order system (brain) import**.
3. Commit. It is saved a thousand rows at a time. Afterwards the imported bookings show on the booking screens with their old numbers.
4. Until the cutover, repeat 1–3 each time DODA gives a new dump (at most weekly). A repeat brings only what changed and keeps what the office changed in Uzipsa since.

> **Warning** Turn on the brain switch only after every worker wallet has been paid out or zeroed in the old system. Balances are only listed; Uzipsa pays nothing.

## 34.7 Undo rules

- **Only the newest committed import** (of any system) can be undone. To undo an older one, undo the newer ones first, newest first.
- Refused when the office has changed a booking from it in Uzipsa (`import_revert_edited`).
- Refused when the office has added a note, a deposit link, a refund request or field photos to a booking it created (`import_revert_in_use`), so the office's work is never lost. If it really must go, remove that work first.
- Refused once that system is switched over (`import_revert_after_cutover`): Uzipsa is then its only live copy. Turning the cutover off (34.11) allows it again.
- Undo works while the import switch is off.

## 34.8 The cutover checklist (developer)

The developer console has one checklist per system under **[Developer] > [System cutover]**: **Counselor program**, **CLEANUS**, **Brain**.

1. After telling customers and staff the date, tick **Customers and staff were told the cutover date**.
2. After seeing that the old system takes no new entries, tick **New entries in the old system have stopped (checked by hand)**.
3. Run the final import (34.4–34.6). The checklist shows **Last import: (time)**.
4. Until the owner signs it off it shows **Waiting for the owner's sign-off** (34.9); then **Signed off by (name) at (time)**.
5. Click **[Switch over]** and enter your password.

You should now see: **Switched over. Uzipsa now texts this system's customers**, and the checklist shows the switch-over time.

> **Warning** **[Switch over]** is refused when a step is missing: the date was not announced, entries were not stopped, no import ran after the stop, or the owner did not sign off exactly that final import. A newer import or an undo after the sign-off cancels it.

## 34.9 Cutover report sign-off (owner)

It shows once the developer turns on the **System cutover tools** switch.

1. In the admin console, open **[More] > [Cutover report sign-off]**.
2. Each system shows **Last import: (time)** and a **Report number**. Check that the number matches the report the developer sent.
3. Click **[Sign off this report]** and enter your password.

You should now see: **Signed off by (your name) at (time)**. Every sign-off is in the audit log.

## 34.10 Old addresses (developer)

Visitors to an old system's web address are sent to the Uzipsa page, for 12 months from that system's cutover.

1. Under **[System cutover]**, in **Old addresses**, write one per line: `old-address system /path` (for example `old.example counselor /`).
2. Click **[Save]**. A line that cannot be read shows **Line N cannot be read**.
3. Point the old address's DNS to this server. The server gets a certificate for it only while its redirect is live.
4. Each line shows its state: waiting for the cutover, **Redirecting until (date)**, ended, or off (cutover tools switch).

## 34.11 If something goes wrong: the cutover emergency stop

If a serious problem follows a switch-over, the developer switches that system off under **[Operating rules] > [System cutover]** (for example **CLEANUS switched over (off = emergency stop)**) and clicks **[Save]**.

- Uzipsa stops texting that system's customers and its old-address redirects stop.
- Switching it back on does not work here; only the checklist (34.8) does it.

---

## If something goes wrong

> **If something goes wrong**
>
> - **"The dump file is missing"** → the file must be named `<system>.sql` or `<system>.sql.gz` and sit in the `import` folder.
> - **A CLEANUS dry run cannot be approved** → the CLEANUS key is missing or wrong (`cleanus_key_missing_or_wrong`). Ask DODA for the key again.
> - **The commit is refused with `import_switched_off`** → turn on that system's import switch under Developer settings.
> - **The brain report stops** → an order that was settled or paid was deleted in the old system; DODA must decide what to do with it. Gaps or overlaps in the price table's size bands stop it too.
> - **Counselors are not linked to their calls** → invite staff with the same names as in the counselor program and import again.
> - **Keyphones do not ring** → Centrex passwords are never copied. An admin enters them again under **[Keyphones · 050]** and issues a new ring callback address.
