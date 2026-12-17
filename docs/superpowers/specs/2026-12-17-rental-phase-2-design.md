# Rental phase 2: meter to invoice

Date: 2026-12-17. Follows `2026-12-16-rental-phase-1-design.md` (merged, live).

## Intent

Phase 1 records which genset is with which customer and in what condition it left and came back. It bills nothing.
Today rent, extra running hours and diesel are worked out by hand, and nobody can see from the software who owes what.

Phase 2 makes the software work out each month's rent bill from the contract and from meter readings taken on site,
turn it into a tax invoice, record the money received against it, and show what is due.

The owner's words for the outcome (client document): "No unbilled hours. Invoices raised on the 1st, not when someone
remembers. Dues visible by customer."

The user said "build on defaults": the billing rules below are the suggested defaults of the client document, taken as
the builder's calls, not confirmed by the client. Each is marked **(default)**.

## Goals

1. Meter readings and diesel fills recorded from a phone while a genset is on rent, each reading with a photo.
2. A rent bill per contract per month, calculated from contract terms and readings, never typed.
3. Each finalised bill becomes a normal tax invoice (INV series, existing PDF).
4. Payments recorded against any tax invoice, sale or rent; part payments and TDS allowed.
5. A dues list with days overdue and ageing, and a customer statement with running balance, on screen and as PDF.
6. Draft bills appear on their own on the 1st; nobody has to remember to start them.

## Non-goals

- Email, SMS or WhatsApp to customers. Reminders are in-app lists only (no sending setup exists).
- Export to Tally or any accounting software.
- Credit note and debit note documents, e-invoice (IRN), e-way bill, delivery challan as tax document. (Rent credits
  are recorded as entries; the credit note itself is issued outside.)
- Interest on late payment.
- One invoice covering several contracts of a customer. One contract, one bill, one invoice per month. **(default;
  a customer with five gensets gets five invoices a month. Flag to the user at handover.)**
- Rate card and discount report; service schedule and breakdown tickets; rent pause for downtime (phase 3).
- Availability by date.

## Anti-goals

- An invoice number repeated or skipped because of billing. Rent invoices take numbers from the same place as sale
  invoices, under the same lock.
- A finalised bill that calculates differently when opened later. Figures are frozen at finalise.
- Any change in how sale quotations, proformas and sale invoices behave, other than: invoices show paid / balance, and
  an invoice with payments cannot be deleted.
- Money figures that depend on floating point. `BigDecimal`, scale 2, `HALF_UP`, everywhere.

## Constraints

- Spring Boot 3.5, Java 17, JPA with `ddl-auto: validate`, Flyway (next is V17), Postgres 16, Angular 20 standalone.
- One company per tenant id; every read and write is tenant-scoped; foreign ids answer 404.
- `main` deploys to the live server on merge. Migrations must be additive and safe on existing data.
- Single backend instance (docker compose), so an in-process scheduler is safe.
- Phone use: every new screen must work at 375 px; photo inputs open the camera (`accept="image/*" capture`).

## Approaches considered

- **A. Rent bill creates a normal tax invoice (chosen by the user).** A billing record per contract per month holds
  readings and the calculation; finalising it creates a `Quotation` row of type `INVOICE`. One number series, existing
  PDF and list reused, payments and statement cover sale invoices too. Cost: touches sale invoice code.
- **B. Separate rent invoice document.** Own table, PDF and series. Sale code untouched; two series and two PDFs.
- **C. Calculation sheet only.** Figures shown, invoice typed elsewhere. No dues, no statement.

## Design

### Rights

New module `BILLING` ("Rent billing & payments", group Workspace) with VIEW, CREATE, EDIT, DELETE. Like FLEET and
RENTALS it is **not** granted to any non-admin role by default (`grantedByDefault()` false).

| Action | Right |
|---|---|
| Add a reading or a diesel fill on a contract | `RENTALS:EDIT` |
| See bills, dues, payments, statements | `BILLING:VIEW` |
| Prepare / recalculate a bill, add "other" lines | `BILLING:CREATE` |
| Finalise a bill (creates the invoice) | `BILLING:EDIT` |
| Record a payment | `BILLING:CREATE` |
| Delete a payment, reopen a finalised bill | administrator only |
| Statement PDF | `BILLING:VIEW` and `PDF:DOWNLOAD` |

Anyone with `BILLING:VIEW` sees all bills, dues and payments of the company (no own-only scope), as with rentals.

### Company billing settings

On the existing company settings record, with defaults, editable where company details are edited:

- `rentGstPercent` default 18
- `rentSacCode` default `997319` (leasing of machinery; accountant to confirm) **(default)**
- `invoiceCreditDays` default 7: due date of a rent invoice = invoice date + this **(default)**
- `duesFromDate` default the day V17 is applied: invoices dated before it are left out of dues, ageing, tiles and
  statements (they were settled or chased outside the software). Editable. **(default)**

The record is the owner's `AppUser` row, edited where company details are edited (`TEMPLATES:EDIT`).

### Readings

Table `rental_reading`: contract, taken-at (date and time), hour meter (one decimal), fuel percent (optional), photo
(required), note, who, when; plus `meterChange` flag, `oldMeterFinal`, `meterChangeReason`.

Rules:

- Only while the contract is `ON_RENT`.
- Hour meter must be at least the latest known reading of the contract (dispatch meter, or the last reading).
  Otherwise 400 naming the field. Same validity rule as phase 1 (zero or more, one decimal).
- Taken-at cannot be in the future (one day of slack), nor before the dispatch, nor before the previous reading.
- **Meter change** (meter replaced on site): administrator only, reason required. The entry carries `oldMeterFinal`
  (last value shown by the old meter, at least the previous reading) and `hourMeter` (start value of the new meter,
  any valid value). Hours run across a change = (`oldMeterFinal` − previous reading) + later readings counted from the
  new start.
- A reading updates the genset's own `hourMeter`.
- A reading that a finalised bill used cannot be edited or deleted. Others: author or administrator may delete; no
  edit (delete and enter again). All logged.
- The return record of phase 1 counts as the last reading of the contract; the dispatch record as the first.

### Diesel fills

Table `rental_fuel_entry`: contract, date, litres (two decimals, more than zero), rate per litre (more than zero),
note, optional photo of the bill, who, when. Only on contracts with `fuelBy = OWNER` (else 409) and only while
`ON_RENT`. A fill used by a finalised bill is locked like a reading.

Tank shortfall at return **(default)**: when `fuelBy = CUSTOMER` and return fuel percent is below dispatch fuel
percent and the genset has `tankLitres`, the final bill draft gets a suggested line "Diesel shortfall: N litres", N =
tank litres × (dispatch % − return %) ÷ 100, with rate left empty for the user to fill. It is an editable "other"
line, not a computed one.

### Billing periods and what each bill holds

A bill belongs to one contract and one **period** (`periodFrom`..`periodTo`, both inclusive). Unique per
(contract, `periodFrom`).

Periods of a contract, for `rentBasis = MONTH`:

1. First: dispatch date to the last day of that month.
2. Then each calendar month.
3. Last: first of the month to the return date (or dispatch date to return date if same month).

Rent is billed **in advance**, usage **in arrears (default)**. So the bill of a period carries:

| Line | Rule |
|---|---|
| Rent | For **this** period. Full month = `rentAmount`. Part month = `rentAmount` × days in period ÷ days in that calendar month. |
| Operator | `operatorCharge`, same rule as rent, when set. |
| Transport | `transportCharge`, once, on the first bill, when set. |
| Extra hours | For the **previous** period: hours run − hours included, if positive, × `extraHourRate`. |
| Diesel | For the **previous** period: one line per fill, litres × rate. |
| Other | Lines typed by the user (damage, shortfall, crane). Description, qty, rate. Never recalculated. |

Hours included for a period = `hoursIncluded` × days in period ÷ days in that calendar month (one decimal, HALF_UP).
No `hoursIncluded` or no `extraHourRate` on the contract: no extra-hours line.

Hours run in a period = closing reading − opening reading (plus the meter-change rule). Opening = dispatch meter for
the first period, else the previous period's closing.

**Closing reading of a period (default)** = the site reading taken nearest to the period's last day, within 5 days
before and 5 days after it; when two are equally near, the later one. The dispatch record never counts as a closing
reading; the return record is the closing of the last period. In plain words: the reading taken around month end
stands as the month-end reading, and which one is chosen does not depend on the day someone presses a button.

- No reading in that window: the bill that needs it cannot be finalised (409: "Take a meter reading for <genset>
  first; the last one is from <date>").
- Window passed with no reading: an administrator may finalise using the first reading taken after the window, with a
  written reason (logged, shown on the bill).
- Readings and diesel fills entered late, dated inside a period whose usage is already invoiced, are not lost: hours
  flow into the next closing by themselves (meter is cumulative), and a draft takes every fill not yet on a finalised
  bill and dated up to its usage period end.

**Final bill** (drafted when the return is completed): `finalBill = true`, period = first day not yet covered by a
usage bill up to the return date. Bills are unique per (contract, `periodFrom`, `finalBill`), so it may share its
start with the return month's advance bill. It has no advance rent. It carries extra hours and diesel for the last
period (closing = return meter), and transport back and damage as "other" lines typed by hand. Total above zero: an
invoice is made as usual. No lines: finalised as "no invoice".

**Early return: rent credit (chosen by the user).** Rent already invoiced in advance for days after the return date
is given back as a **rent credit against that invoice**, not as a negative line and not by changing the invoice.

- If the advance bill of the return month is still a draft at return, it simply recalculates to the part month (its
  period ends on the return date). No credit.
- If it is finalised: when the final bill is finalised, a settlement entry with source `RENT_CREDIT` is written
  against that invoice. Amount = (rent + operator) × unused days ÷ days in that month, plus GST at that invoice's
  rate, two decimals. One entry per month invoiced beyond the return date. The draft final bill shows the credit it
  will create.
- A credit may take an invoice's balance below zero (the customer had already paid): the customer is then in credit.
  This shows as a negative balance on dues and reduces the statement balance. Money given back is recorded as a
  **refund** entry (source `REFUND`, `BILLING:CREATE`, at most the credit outstanding on that invoice), which brings
  the balance back toward zero.
- Statement row: "Rent credit, early return (N days)". The bill page and the statement PDF carry the note "Credit
  note to be issued by accounts": the software records the credit; the tax document is made outside (non-goal).
- Reopening the final bill removes its credits (refused if a refund was recorded against them).
- Example: return 10 Feb after a full February invoice at 18% GST: 85,000 × 18 ÷ 28 = 54,642.86, plus GST 9,835.71,
  credit 64,478.57.

`rentBasis = DAY` **(default)**: nothing in advance, periods are calendar months as above, and each bill carries rent
and usage of its **own** period: rent = `rentAmount` × days in period, operator per day, extra hours with hours
included = `hoursIncluded` × days, diesel, transport on the first. So: no draft at dispatch; the daily job drafts the
bill of a period on the day after it ends; the bill needs the closing reading of its own period; the last period's
bill is the final bill (drafted at return). A 10-day hire gives one invoice, at return.

**Operator charge**: per month on MONTH contracts, per day on DAY contracts. Phase 1 stored it without saying which,
so the contract form label now says so, and an administrator may correct `operatorCharge` on a dispatched contract
until its first bill is finalised (logged). Flag to the user at handover.

**Rounding on the invoice.** Every bill line amount is rounded to two decimals. Existing invoice maths multiplies
qty × unit price without rounding and is not changed (anti-goal). So a bill line goes on the invoice as qty × rate
only when that product is exact to two decimals; otherwise as qty 1 × the rounded amount, with the working in the
description ("16 of 31 days at 85,000.00 per month"). Negative lines are qty 1 × negative rate. Settlement compares
against the invoice total rounded HALF_UP to two decimals, for sale invoices too. No rounding to whole rupees.

**Dates.** The dispatch date for billing is the dispatch record's date (`handover.at`), not the contract start date.
Handover dates now follow the reading date rules (not in the future, return not before dispatch or the last reading).
A return back-dated across a month boundary gets one rent credit per month. Once a finalised bill used a dispatch
or return meter or date, that field can no longer be corrected. The phase 1 rule "return meter not below dispatch
meter" becomes "not below the last reading on the current meter", so a meter change does not block the return.

Worked examples (must be unit tests):

- Rent 85,000 per month, dispatched 16 Dec 2026: first bill rent = 85,000 × 16 ÷ 31 = 43,870.97.
- Same contract, 300 hours included, rate 250, dispatch meter 1,600.0, reading 1,790.0 on 31 Dec: hours run 190.0,
  included 300 × 16 ÷ 31 = 154.8, extra 35.2, January bill extra-hours line = 8,800.00.
- Returned 10 Feb after the February bill charged a full month at 18% GST: rent credit 54,642.86 + 9,835.71 =
  64,478.57 against the February invoice.

### Bill life

`DRAFT` → `FINAL`. Table `rental_bill` (period, opening and closing meter and their reading ids, hours run, included,
extra, status, `finalBill` flag, `invoiceId`, totals, who and when) and `rental_bill_line` (kind, description, qty,
uom, rate, amount, position).

- A draft is recalculated from contract and readings every time it is opened or "Recalculate" is pressed; "other"
  lines are kept.
- Drafts are created: at dispatch completion (first bill); by the daily job for the month that has started; at return
  completion (final bill); and by a "Prepare bills" button that does what the job does, for the company.
- **Daily job**: 06:00 server time (JVM zone is Asia/Kolkata), for every company, for every `ON_RENT` contract, create
  every missing draft up to the current period (MONTH) or the last ended period (DAY). Idempotent (unique index). Logged once per company with the count, as a system entry.
- Bills are finalised in order: a bill cannot be finalised while an earlier bill of the contract is a draft.
- **Finalise**: checks the closing reading rule, freezes lines and meter figures, and creates the invoice:
  `Quotation` with `docType = INVOICE`, business line GENSET, customer and address from the contract's customer,
  project location = site address, date today, due date = today + `invoiceCreditDays`, GST = `rentGstPercent`,
  one item per bill line (equipment = description, qty, uom, unit price, HSN/SAC = `rentSacCode`), default INVOICE
  template of GENSET, cover and letter off, number from the existing INV numbering under the existing lock
  (`nextRef` moves out of `QuotationController` so both can call it), `rentalBillId` set, `createdBy` = the person who
  finalised. Its text sections are set by code, not taken from the sale invoice template: payment line "Payable by
  <due date>", no "price of goods" and no interest clause. Site address and descriptions are cut to the column
  lengths. The invoice period and contract number are printed in the description of the first line
  ("Rent for 1–31 Jan 2027, DG-001 125 kVA, contract RNT/2026/1").
- An invoice with `rentalBillId` cannot be edited, cloned, converted or deleted through the statement screens (409
  "Change it through the rent bill").
- **Reopen** (administrator, reason required, logged): only the latest finalised bill of the contract and only if its
  invoice has no payments. The invoice is deleted and the bill returns to draft. The number is not reused (existing
  numbering takes highest + 1).
- Phase 1 **close** of a contract is now refused until its final bill is finalised. Unpaid invoices do not block
  close; they stay on the dues list.
- Cancelling a contract before dispatch deletes nothing here (no bills exist before dispatch).

**Billing start for contracts that pre-date billing.** A contract may carry `billedUpTo` (date) and
`billedUpToMeter` (hour meter on that date): everything up to that date, rent and usage, was billed outside the
software. The first bill's period starts the day after, its opening meter is `billedUpToMeter`, and it has no
transport line.

- "Already on rent" form: both fields are asked, date defaulting to the last day of the previous month (assumes the
  current month has not been billed by hand; the user changes it if it has).
- Opening contracts that already exist without them: an administrator sets both on the contract page before the first
  bill can be prepared (shown on the to-do list).
- Any other contract with no finalised bill: an administrator may set them too (for example a genset returned before
  billing went live: set to the return date and the final bill comes out empty, "no invoice", so the contract can
  close).
- A contract dispatched normally with neither field is billed from its dispatch date.

### Payments

Table `invoice_payment`: invoice (quotation id), customer, date, amount, TDS amount (default 0), mode, reference,
note, source (`MANUAL`, `DEPOSIT`, `RENT_CREDIT` or `REFUND`), deposit entry id, bill id (credits), who, when.
`MANUAL`, `DEPOSIT` and `RENT_CREDIT` settle the invoice; `REFUND` un-settles it. The "≤ balance" rule below applies
to `MANUAL` and `DEPOSIT` only.

- Only against `docType = INVOICE`. Sale invoices included. An invoice without a customer record takes payments and
  shows on dues by client name, but appears on no statement.
- **Who can open what.** `BILLING:VIEW` alone opens rent invoices: their figures, payments and PDF are served by
  billing endpoints (the PDF still needs the PDF rights), so billing staff need no Statements rights and own-only
  scope does not hide rent invoices from them. Sale invoices appear on the dues list as figures for anyone with
  `BILLING:VIEW`; opening a sale invoice itself still needs Statements rights.
- Amount ≥ 0, TDS ≥ 0, amount + TDS > 0 and ≤ balance. Two decimals. Date not in the future.
- **TDS (default)**: customers often deduct tax at source from rent. The deducted part is entered as TDS; it settles
  the invoice like money received and is shown in its own column on the statement.
- Invoice figures, computed: total (incl. GST, as today), settled, balance, status `UNPAID` / `PART` / `PAID`, days
  overdue from due date (invoice date when no due date).
- Two payments at the same moment must not overpay: the invoice row is locked for the write.
- Delete: administrator only, logged. An invoice with payments cannot be deleted; a sale invoice with payments can
  still be edited, but not so that its total falls below what is settled (409).
- **Deposit kept against dues**: in the contract's deposit dialog, an `ADJUSTED` entry may name one open invoice of
  that contract. It then also creates a payment with source `DEPOSIT` for the same amount. Deleting either deletes
  both; neither can be deleted on a closed contract (phase 1 rule).
- **Refund guard**: a `REFUNDED` deposit entry is refused for non-administrators while the contract has a draft bill
  with lines or an invoice with a balance; the dialog lists them. Administrators see the list and may proceed.

### Dues, to-do and statement

- `GET /api/billing/dues`: every invoice with a balance: customer, number, date, due date, total, settled, balance,
  days overdue, contract number when a rent invoice. Filter by customer, by overdue only, by text. Totals and ageing
  buckets: not due, 1–30, 31–60, 61–90, over 90 days.
- `GET /api/billing/todo`: draft bills waiting (with whether a reading is missing), contracts on rent with no reading
  for 35 days, opening contracts without `billedUpTo`.
- Dashboard (for people with `BILLING:VIEW`): three tiles: bills to finalise, amount overdue, readings overdue.
- **Customer statement**: for one customer and a date range (default: current financial year, 1 April to today):
  opening balance, then rows by date: invoice (debit), payment (credit) and TDS, running balance, closing balance.
  Deposit held is shown as a separate figure under the statement, not inside the balance. Screen on the customer page
  and a one-or-more-page PDF in the house style (`PdfKit`), company header, customer block, table, totals.

### Screens

- **Contract page** (existing): new cards while on rent or later: *Readings* (add from phone: meter, fuel, photo,
  note; list with hours since previous reading and the photo), *Diesel* (only when we supply), *Bills* (period,
  status, total, invoice number and paid status; open a bill).
- **Bill page**: period, meter figures and how extra hours were worked out, lines, "other" lines editable while
  draft, Recalculate, Finalise, link to the invoice and its PDF; for administrators, Reopen.
- **Rent billing** (new menu item, needs `BILLING:VIEW`): tabs *To do*, *Dues*, *Payments* (list with filters).
  "Prepare bills" button. "Record payment" from a dues row.
- **Statements list and invoice form**: invoices show a paid / part / overdue badge; an invoice page shows its
  payments and a "Record payment" button; rent invoices open read-only with a link to the bill.
- **Customer page**: *Statement* section with date range and PDF button; balance due on the header.

### Activity log

Every reading, fill, bill finalise and reopen, payment, payment delete and settings change is logged under `BILLING`
(readings and fills under `RENTALS`), with contract or invoice number and the figures.

## Testing

- Unit tests for the calculation as a pure class (no database): the three worked examples, full month, day basis,
  meter change, no hours included, return in the dispatch month, 28/29/30/31-day months.
- `scripts/e2e_local.py`: rights (403), other company (404), reading rules, bill life from dispatch to final bill,
  invoice locked, payments and overpay refused, two payments at once, deposit against invoice, refund guard, dues
  totals, statement balance, close refused before the final bill, sale invoice payments, old invoices unchanged.
- Browser pass of new screens at desktop and 375 px. PDFs looked at by eye.
- Upgrade check: a database at V16 with contracts on rent migrates and bills correctly.

## Left to the builder

- Table and column names beyond those named, DTO shapes, component split, wording of messages.
- How the daily job gets a system actor for the log.
- Whether bill recalculation is on read or explicit, as long as a draft never shows stale figures.
- Layout of the statement PDF within the house style.
