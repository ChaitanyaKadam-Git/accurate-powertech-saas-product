# Rental Phase 2 (Meter to Invoice) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Meter readings and diesel fills on rental contracts, a calculated rent bill per contract per month that becomes a normal tax invoice, payments and rent credits against invoices, a dues list and a customer statement.

**Architecture:** A billing module beside the rental module in `com.saas.quote`. A pure `RentBillCalculator` turns contract terms and readings into bill lines; `RentalBillService` owns the bill life and creates `Quotation` rows of type `INVOICE` on finalise; `InvoicePaymentService` owns every settlement entry on an invoice. Sale invoice maths and screens are not changed except for paid status and delete/edit guards.

**Tech Stack:** Spring Boot 3.5, Java 17, JPA (`ddl-auto: validate`), Flyway (V17), PostgreSQL 16, Spring `@Scheduled`, OpenPDF via `PdfKit`, Angular 20 standalone components, Python end-to-end script.

**Spec:** `docs/superpowers/specs/2026-12-17-rental-phase-2-design.md`. Read it before any task; it holds the billing rules, and this plan does not repeat them. Phase 1 spec: `docs/superpowers/specs/2026-12-16-rental-phase-1-design.md`.

## Global Constraints

- Branch `rental-phase-2`. Commit locally after each task; do not push, do not merge.
- Every query is scoped by tenant id from `AuthUser`. An id belonging to another company answers 404.
- Every endpoint carries `@Requires(module, right)` as in the spec's rights table. New module `BILLING` ("Rent billing & payments", group "Workspace", `adminOnly=false`, `ready=true`, rights VIEW, CREATE, EDIT, DELETE), excluded in `AppModule.grantedByDefault()`. No migration copies grants to it.
- `BILLING:VIEW` sees all bills, dues and payments of the company (no own-only scope).
- Money is `BigDecimal`, scale 2, `RoundingMode.HALF_UP`. Hour meter and hours: one decimal, `HALF_UP`. Never `double`.
- Every write on a contract goes through `RentalService.lock(id, me)`; every write on an invoice's payments locks the invoice row first.
- Every reading, fill, bill finalise and reopen, payment, credit, refund, payment delete and billing-settings change calls `AuditService.log(...)` (readings and fills under `RENTALS`, the rest under `BILLING`).
- Errors are `ResponseStatusException` with a plain-English message: 400 bad input (naming the field), 404 not found, 409 a rule the current state refuses, 403 a right or administrator rule.
- Sale quotations, proformas and sale invoices behave and print as before, except: invoices report settled / balance / status, an invoice with payments cannot be deleted, and a sale invoice cannot be edited to a total below what is settled.
- V17 is additive: new tables, nullable or defaulted new columns. Entities must match under `ddl-auto: validate`.
- Photos: `StorageService.save(tenantId, file, 1600)`, multipart, file removed with `StorageService.delete` when the row goes.
- New screens work at 375 px; photo inputs carry `accept="image/*" capture="environment"`.
- Existing checks stay green: `mvn -q -o test` in `backend/`, `npx ng build` in `frontend/`, all 501 checks of `scripts/e2e_local.py`.

**Running the end-to-end script:** needs a backend on a fresh database, as the script's header comment describes, then `python3 scripts/e2e_local.py`. Each task appends its checks in a new section printed with `print("\n== <name>")`, before the "Rental: review findings" section's final summary lines. A task's checks are written first and seen failing (404/absent) before the code.

**Time in tests:** the calculator takes every date as an argument. Services that need "today" take it from an injected `java.time.Clock` bean (`Clock.systemDefaultZone()` in production) so the script can be date-independent: the script builds dates relative to today and uses back-dated dispatches (`at` in the past) to get periods that have ended.

## Review Focus

1. A reading typed with a slipped digit (15400 for 1540) on a phone: accepted today because it is "not lower"; the next correct reading is then refused. A reasonable person expects to delete the wrong one (author or admin) and carry on, and expects no bill to have silently used it. Owner: Task 2 (delete rules), Task 5 (draft recalculates after delete).
2. Two people finalise the same bill, or finalise and record a payment, at the same moment: exactly one invoice, one number, no overpayment. Owner: Task 6, Task 7.
3. Return completed on the 1st of a month, in the dispatch month, or back-dated across a month end: periods, final bill and rent credits still add up to rent for exactly the days on rent. Owner: Task 4 (unit tests), Task 7.
4. A company with invoices and contracts created before V17 (live data): dues list does not fill with old invoices; contracts without `billedUpTo` do not bill history twice. Owner: Task 1, Task 5, Task 8, Task 11 (upgrade check).
5. A user holding only `BILLING` rights, or only `RENTALS` rights, on a phone: every button shown works, nothing answers 403 after a tap, and no sales data they should not see is returned. Owner: Tasks 9 and 10 (browser pass with such a user), Task 6 (billing invoice endpoints).

---

### Task 1: Schema, BILLING module, company billing settings, billing start fields

**Files:**
- Create: `backend/src/main/resources/db/migration/V17__rent_billing.sql`
- Modify: `AppModule.java`, `AppUser.java`, `CompanyController.java`, `RentalContract.java`, `RentalController.java`, `Quotation.java`, `NumberingLock.java`
- Create: `BillingConfig.java` (declares the `Clock` bean and `@EnableScheduling`)
- Test: `scripts/e2e_local.py` section "Billing settings and rights"

(Backend paths are under `backend/src/main/java/com/saas/quote/` unless a folder is given.)

**Interfaces:**
- Produces (tables, all with `id bigserial`, tenant-scoped through their parent):
  - `rental_reading(contract_id, taken_at timestamp, hour_meter numeric(10,1), fuel_percent int null, image_key, note, meter_change boolean default false, old_meter_final numeric(10,1) null, meter_change_reason, user_id, user_name, created_at)`
  - `rental_fuel_entry(contract_id, entry_date date, litres numeric(10,2), rate numeric(10,2), note, image_key null, bill_id null, user_id, user_name, created_at)`
  - `rental_bill(tenant_id, contract_id, period_from date, period_to date, final_bill boolean, status varchar(10) 'DRAFT'|'FINAL', usage_from date null, usage_to date null, opening_meter, closing_meter, opening_reading_id null, closing_reading_id null, hours_run, hours_included, extra_hours numeric(10,1) null, late_reading_reason, credit_preview numeric(14,2) null, invoice_id null, subtotal numeric(14,2), finalised_by, finalised_at, created_at, updated_at)`, unique `(contract_id, period_from, final_bill)`
  - `rental_bill_line(bill_id, position int, kind varchar(20), description varchar(255), qty numeric(12,3), uom varchar(20), rate numeric(14,2), amount numeric(14,2), fuel_entry_id null)`; kinds `RENT, OPERATOR, TRANSPORT, EXTRA_HOURS, DIESEL, OTHER`
  - `invoice_payment(tenant_id, quotation_id, customer_id null, pay_date date, amount numeric(14,2), tds_amount numeric(14,2) default 0, mode, reference, note, source varchar(15), deposit_entry_id null, bill_id null, user_id, user_name, created_at)`
  - columns: `app_user.rent_gst_percent numeric(5,2) default 18`, `rent_sac_code varchar(8) default '997319'`, `invoice_credit_days int default 7`, `dues_from_date date default current_date`; `rental_contract.billed_up_to date`, `billed_up_to_meter numeric(10,1)`; `quotation.rental_bill_id bigint`
- Produces (Java): `AppModule.BILLING`; `AppUser` getters `getRentGstPercent()`, `getRentSacCode()`, `getInvoiceCreditDays()`, `getDuesFromDate()`; `RentalContract.getBilledUpTo()`, `getBilledUpToMeter()`; `Quotation.getRentalBillId()`; `NumberingLock.BILLS = 4`; `Clock` bean.
- `Company` record of `CompanyController` gains `rentGstPercent, rentSacCode, invoiceCreditDays, duesFromDate` (GET for everyone as today, PUT under `TEMPLATES:EDIT`).
- `POST /api/rentals/opening` body gains `billedUpTo` (default last day of previous month) and `billedUpToMeter` (required, valid meter, at least `openingHourMeter`).
- `PUT /api/rentals/{id}/billing-start` (administrator; body `{billedUpTo, billedUpToMeter}`; 409 once the contract has a finalised bill; date not in the future and not before dispatch date).
- `PUT /api/rentals/{id}/operator-charge` (administrator; body `{operatorCharge}`; 409 once a bill is finalised).

- [ ] **Step 1:** Append the section to `scripts/e2e_local.py`: Manager has no `BILLING:` right; company GET shows 18, `997319`, 7 and today's date; PUT with GST 150 or credit days −1 answers 400; valid PUT round-trips; opening entry without `billedUpToMeter` answers 400 naming the field; with it, detail shows both; `billing-start` as non-admin 403, as other company 404, as admin 200.
- [ ] **Step 2:** Run the script. Expected: the new checks FAIL, the 501 old ones pass.
- [ ] **Step 3:** Write V17 and the entity fields; add `BILLING` to `AppModule` (after `RENTALS`) and to `grantedByDefault()`'s exclusions; settings validation (GST 0 to 28, credit days 0 to 180, SAC 4 to 8 digits); opening and the two admin endpoints.
- [ ] **Step 4:** `mvn -q -o test` green; script: all pass.
- [ ] **Step 5:** Commit "Billing schema, BILLING right, company billing settings".

### Task 2: Meter readings and stricter handover dates

**Files:**
- Create: `RentalReading.java`, `RentalReadingRepo.java`, `RentalReadingService.java`, `RentalReadingController.java`
- Modify: `RentalHandoverService.java` (date rules, return-meter rule, correction lock hook), `RentalController.java` (`Detail` gains `readings`)
- Test: e2e section "Meter readings"

**Interfaces:**
- Consumes: `RentalService.lock`, `GensetImportService.validMeter`, `StorageService`.
- Produces:
  - `POST /api/rentals/{id}/readings` multipart (`file` required, params `takenAt`, `hourMeter`, `fuelPercent?`, `note?`, `meterChange?`, `oldMeterFinal?`, `meterChangeReason?`), `RENTALS:EDIT`; `DELETE /api/rentals/{id}/readings/{readingId}` (author or admin).
  - `record MeterPoint(Long readingId, LocalDateTime at, BigDecimal meter, boolean site, boolean meterChange, BigDecimal oldMeterFinal)`.
  - `List<MeterPoint> RentalReadingService.timeline(RentalContract c)`: dispatch record (or `billedUpTo` + `billedUpToMeter` at end of that day when set, replacing anything earlier), site readings, return record when completed; ordered by time; `site=true` only for rows of `rental_reading`.
  - `BigDecimal RentalReadingService.latestMeter(RentalContract c)`: the last point on the current meter.
  - `boolean RentalReadingService.usedByFinalBill(Long readingId)`: returns false in this task (no bills yet); Task 5 makes it real. Delete and handover correction call it.
- `Detail.readings`: each with `hoursSincePrevious` (one decimal, meter-change rule applied).

- [ ] **Step 1:** e2e checks: reading on a CONFIRMED contract 409; without photo 400; meter below dispatch meter 400 naming "Hour meter"; two decimals 400; `takenAt` tomorrow+1 400, before dispatch 400, before previous reading 400; valid reading 200 and genset `hourMeter` follows; `hoursSincePrevious` correct; meter change by non-admin 403, without reason 400, by admin 200 and hours across the change = (oldMeterFinal − previous) ; next reading counted from the new start; return with meter below the new meter's last reading 400, at or above it 200 even though below the dispatch meter; delete by another non-admin user 403, by author 200 and genset meter falls back to the previous point; other company 404; `RENTALS:VIEW` only 403. Handover: dispatch `at` in the future 400; return `at` before dispatch 400.
- [ ] **Step 2:** Run: new checks FAIL.
- [ ] **Step 3:** Implement. Handover date rules live in `RentalHandoverService.save/complete`; `checkMeterOrder` for RETURN compares with `latestMeter`.
- [ ] **Step 4:** `mvn -q -o test`; script all pass.
- [ ] **Step 5:** Commit "Meter readings on rental contracts".

### Task 3: Diesel fills

**Files:**
- Create: `RentalFuelEntry.java`, `RentalFuelEntryRepo.java`
- Modify: `RentalReadingController.java` (fills live beside readings), `RentalController.java` (`Detail.fuelEntries`)
- Test: e2e section "Diesel fills"

**Interfaces:**
- Produces: `POST /api/rentals/{id}/fuel` multipart (`entryDate`, `litres`, `rate`, `note?`, `file?`), `RENTALS:EDIT`; `DELETE /api/rentals/{id}/fuel/{entryId}` (author or admin; 409 when `billId` points to a FINAL bill); `RentalFuelEntryRepo.findByContractIdOrderByEntryDateAscIdAsc`.

- [ ] **Step 1:** e2e checks: fill on a `fuelBy=CUSTOMER` contract 409; not ON_RENT 409; litres 0 or three decimals 400; rate 0 400; date in the future or before dispatch 400; valid 200 and listed in detail with amount litres × rate rounded to 2; other company 404; delete rules as readings.
- [ ] **Step 2:** Run: FAIL. **Step 3:** Implement. **Step 4:** tests and script pass. **Step 5:** Commit "Diesel fills on rental contracts".

### Task 4: RentBillCalculator (pure)

**Files:**
- Create: `RentBillCalculator.java`
- Test: `backend/src/test/java/com/saas/quote/RentBillCalculatorTest.java`

**Interfaces (all static, no Spring, no repositories):**
- `record Terms(String rentBasis, BigDecimal rentAmount, BigDecimal hoursIncluded, BigDecimal extraHourRate, BigDecimal operatorCharge, BigDecimal transportCharge, boolean ownerFuel)`
- `record Period(LocalDate from, LocalDate to)`
- `record Fill(Long id, LocalDate date, BigDecimal litres, BigDecimal rate)`
- `record Line(String kind, String description, BigDecimal qty, String uom, BigDecimal rate, BigDecimal amount, Long fuelEntryId)`
- `record Usage(Period period, BigDecimal openingMeter, BigDecimal closingMeter, BigDecimal hoursRun, BigDecimal hoursIncluded, BigDecimal extraHours)`
- `record Credit(Period unused, int days, BigDecimal net)` (net of GST)
- `List<Period> periods(LocalDate billingStart, LocalDate through)`: `billingStart` to its month end, then calendar months, last one cut at `through`.
- `BigDecimal share(BigDecimal monthly, Period p)`: full calendar month returns `monthly`; else `monthly × days ÷ daysInMonth`, scale 2.
- `BigDecimal includedHours(Terms t, Period p)`: MONTH: `hoursIncluded × days ÷ daysInMonth`; DAY: `hoursIncluded × days`; scale 1; null when no `hoursIncluded`.
- `Optional<MeterPoint> closingReading(List<MeterPoint> timeline, LocalDate periodEnd)`: nearest `site` point within 5 days before and 5 days after `periodEnd`, later one on a tie.
- `BigDecimal hoursBetween(List<MeterPoint> timeline, MeterPoint opening, MeterPoint closing)`: meter-change rule of the spec.
- `List<Line> lines(Terms t, Period rentPeriod, boolean firstBill, boolean chargeTransport, Usage usage, List<Fill> fills, String gensetLabel, String contractRef)`: MONTH: rent and operator for `rentPeriod` (null `rentPeriod` on a final bill: none), usage lines for `usage` (may be null); DAY: `rentPeriod == usage.period`. Description of the first line as in the spec. A line is `qty × rate` only when exact to two decimals, else qty 1 × amount with the working in the description.
- `List<Credit> credits(Terms t, LocalDate returnDate, List<Period> invoicedRentPeriods)`: for each invoiced MONTH rent period reaching past `returnDate`, `(rent + operator) × unusedDays ÷ daysInMonth`.

- [ ] **Step 1:** Write `RentBillCalculatorTest` with these cases (exact values):
  - `share(85000, 16–31 Dec 2026)` = `43870.97`; full January = `85000.00`; 1–10 Feb 2027 = `30357.14`.
  - periods(16 Dec 2026, 10 Feb 2027) = [16–31 Dec, 1–31 Jan, 1–10 Feb]; dispatch and return same month gives one period; dispatch 31 Dec gives a one-day first period; return on 1 Feb gives a one-day last period.
  - `includedHours` 300 for 16–31 Dec = `154.8`; DAY basis 8 h for 10 days = `80.0`; no hoursIncluded gives null.
  - closing reading: points on 28 Dec and 2 Jan for period end 31 Dec picks 2 Jan (2 days against 3); 29 Dec and 2 Jan picks 2 Jan (tie, later); only 20 Dec gives empty; dispatch point on 30 Dec (site=false) is ignored.
  - extra hours: opening 1600.0, closing 1790.0, included 154.8, rate 250 gives a line amount `8800.00` with qty `35.2`.
  - hours run not above included: no extra-hours line.
  - meter change: previous 1790.0, change with oldMeterFinal 1800.0 and new start 5.0, closing 45.0 gives hours `50.0`.
  - diesel: fills 45.25 L × 92.37 gives amount `4179.74`, as qty 1 × 4179.74 with "45.25 L at 92.37" in the description; 40 L × 90 stays qty 40 × 90.
  - transport only when `chargeTransport`; operator share like rent.
  - credits: rent 85000, return 10 Feb 2027, invoiced [1–28 Feb] gives one credit, 18 days, net `54642.86`; with operator 15000 net `64285.71`; return on 28 Feb gives none; invoiced Feb and Mar with return 10 Feb gives two credits (18 days and 31 days, `85000.00`).
  - DAY basis: rent 3000 × 10 days = `30000.00`; no credits ever.
- [ ] **Step 2:** `mvn -q -o test -Dtest=RentBillCalculatorTest`. Expected: compile failure, then FAIL.
- [ ] **Step 3:** Implement the class.
- [ ] **Step 4:** Same command: PASS. Full `mvn -q -o test` green.
- [ ] **Step 5:** Commit "Rent bill calculator".

### Task 5: Rent bills: drafts, recalculation, other lines, daily job

**Files:**
- Create: `RentalBill.java`, `RentalBillLine.java`, `RentalBillRepo.java`, `RentalBillLineRepo.java`, `RentalBillService.java`, `RentalBillController.java` (`/api/billing`), `RentBillJob.java`
- Modify: `RentalHandoverService.java` (calls `onDispatch` / `onReturn`), `RentalReadingService.usedByFinalBill`, `RentalController.java` (`Detail.bills` summary), `RentalService.close`/`cancel` untouched in this task
- Test: e2e section "Rent bills (drafts)"

**Interfaces:**
- Consumes: Task 2 `timeline`, Task 3 repo, Task 4 calculator, `Clock`.
- Produces (`RentalBillService`):
  - `LocalDate billingStart(RentalContract c)`: day after `billedUpTo` when set, else the dispatch record's date; null when neither (opening contract without it).
  - `int prepare(Long tenantId, AuthUser actorOrNull)`: for every ON_RENT contract, create every missing DRAFT up to the current period (MONTH) or last ended period (DAY); returns how many were created; takes `NumberingLock.BILLS`; skips contracts with null `billingStart`.
  - `void onDispatch(RentalContract c)` (MONTH: first draft), `void onReturn(RentalContract c)` (cuts the period of a DRAFT reaching past the return date, creates the final bill draft; DAY: the last period's bill is the final bill).
  - `RentalBill recalc(RentalBill b)`: DRAFT only; rebuilds computed lines and meter figures, keeps `OTHER` lines, sets `creditPreview` on a final bill, saves. Called by every read of a draft.
  - `View view(Long billId, AuthUser me)`; `record View(RentalBill bill, List<RentalBillLine> lines, String contractRef, Long contractId, String customerName, String gensetLabel, String missingReading, BigDecimal gst, BigDecimal total, InvoiceRef invoice, List<String> actions)`; `missingReading` is the 409 message of the spec or null.
- Endpoints: `GET /api/billing/bills?status=&contractId=` (`BILLING:VIEW`), `GET /api/billing/bills/{id}`, `POST /api/billing/prepare` (`BILLING:CREATE`), `POST /api/billing/bills/{id}/lines` and `PUT`/`DELETE .../lines/{lineId}` for `OTHER` lines (`BILLING:CREATE`; description required, qty > 0, rate any sign not zero).
- `RentBillJob`: `@Scheduled(cron = "0 0 6 * * *")`, loops tenants (`AppUser` rows whose `tenantId` equals `id`), calls `prepare(tenantId, null)`, logs one `BILLING` "PREPARE" entry per company when the count is above zero, as actor "System".
- Tank shortfall suggestion of the spec is added once, as an `OTHER` line with rate empty (amount 0), when the final bill draft is created.

- [ ] **Step 1:** e2e checks (contract with back-dated dispatch 45 days ago, MONTH basis): after dispatch one DRAFT exists with rent line = share for the first period and a transport line; `prepare` creates the next period's draft(s) and is idempotent (second call creates 0); the second bill shows `missingReading` until a reading within the window is added, then shows hours run, included and extra matching the calculator; a late-dated fill appears on the next draft; deleting the reading brings `missingReading` back (Review Focus 1); `OTHER` line add/edit/delete and survives recalculation; return creates the final bill draft and cuts the open advance draft to the return date; opening contract without billing start is skipped by `prepare` and listed nowhere as a bill; DAY contract has no draft at dispatch and gets one for an ended period; rights: no `BILLING:VIEW` 403, other company 404; contract dispatched before billing with `billing-start` set bills from the next day with `billedUpToMeter` as opening and no transport line.
- [ ] **Step 2:** Run: FAIL. **Step 3:** Implement. **Step 4:** `mvn -q -o test`; script all pass. **Step 5:** Commit "Rent bill drafts and daily preparation".

### Task 6: Finalise to tax invoice, locks, reopen, close guard

**Files:**
- Create: `DocNumbering.java` (holds `nextRef(Long tenantId, DocType type)` moved out of `QuotationController`), `BillingInvoiceController.java`
- Modify: `QuotationController.java` (uses `DocNumbering`; guards for `rentalBillId`), `RentalBillService.java`, `RentalBillController.java`, `RentalService.close`, `RentalHandoverService` (correction lock), `RentalReadingService.usedByFinalBill`
- Test: e2e section "Rent bill to invoice"

**Interfaces:**
- Produces:
  - `POST /api/billing/bills/{id}/finalise` (`BILLING:EDIT`; body `{lateReadingReason?}`), `POST /api/billing/bills/{id}/reopen` (administrator; body `{reason}`).
  - `RentalBillService.finalise(AuthUser me, Long billId, String lateReadingReason)`: locks the contract; refuses while an earlier bill of the contract is DRAFT (409), while `missingReading` (409; administrator with a reason may use the first site reading after the window), or when a line has amount 0 (the unfilled shortfall line: "Fill or remove ..."); freezes; if subtotal > 0 creates the invoice exactly as the spec's Finalise bullet says and sets `invoiceId`; marks the fills it billed with `billId`.
  - `GET /api/billing/invoices/{id}` (`BILLING:VIEW`; rent invoices only, else 404) returning the invoice figures and lines; `GET /api/billing/invoices/{id}/pdf` (`BILLING:VIEW` plus PDF rights as `QuotationController.pdf`).
  - `QuotationController` update/clone/convert/delete answer 409 "Change it through the rent bill" when `rentalBillId` is set.
  - `RentalService.close`: 409 "Finalise the final bill first" unless the contract's final bill is FINAL (contracts with null `billingStart` are told to set the billing start).

- [ ] **Step 1:** e2e checks: finalise out of order 409; without closing reading 409 with the genset code and last reading date; late-reading path: non-admin 409, admin without reason 400, with reason 200; first bill finalise 200 creates `INV/<year>/<n+1>` with `docType INVOICE`, customer of the contract, GST 18, due date = today + 7, items equal to bill lines, first description containing the period, genset code and contract number, HSN `997319`; invoice total equals bill total; invoice visible in `/quotations` list for a Statements user and its PDF starts with `%PDF`; PUT/DELETE/clone/convert on it 409; `/api/billing/invoices/{id}` 200 for a `BILLING`-only user and 404 for a sale invoice id; two finalise calls at once: one 200 one 409, one invoice (Review Focus 2); final bill with no lines finalises as "no invoice"; close before the final bill 409, after it 200 (with deposit rule of phase 1 still applying); reopen by non-admin 403, not the latest 409, latest 200: invoice gone, bill DRAFT, next finalise takes a new higher number; reading and fill used by a FINAL bill cannot be deleted (409); dispatch meter correction after the first usage bill is final 409; sale invoice convert flow of the old section still green.
- [ ] **Step 2:** Run: FAIL. **Step 3:** Implement. **Step 4:** `mvn -q -o test`; script all pass. **Step 5:** Commit "Finalise rent bills into tax invoices".

### Task 7: Payments, TDS, deposit link, rent credit, refund

**Files:**
- Create: `InvoicePayment.java`, `InvoicePaymentRepo.java`, `InvoicePaymentService.java`, `InvoicePaymentController.java` (`/api/billing/payments`)
- Modify: `QuotationRepo.java` (row lock query), `QuotationController.java` (delete / total guards; `Summary` and detail gain `settled`, `balance`, `payStatus`), `RentalController.java` (deposit `ADJUSTED` with `invoiceId`; refund guard), `RentalBillService.java` (credits on final bill finalise and reopen)
- Test: e2e section "Payments and credits"

**Interfaces:**
- Produces (`InvoicePaymentService`):
  - `record Money(BigDecimal total, BigDecimal settled, BigDecimal balance, String status, int daysOverdue)`; `Money money(Quotation invoice)`; `Map<Long, Money> moneyOf(Collection<Quotation> invoices)` (one query for all payments).
  - `InvoicePayment pay(AuthUser me, Long invoiceId, PaymentIn in)`; `record PaymentIn(LocalDate date, BigDecimal amount, BigDecimal tdsAmount, String mode, String reference, String note)`.
  - `InvoicePayment credit(AuthUser me, Quotation invoice, BigDecimal grossAmount, String note, Long billId)` (`RENT_CREDIT`, may take the balance below zero); `InvoicePayment refund(AuthUser me, Long invoiceId, PaymentIn in)` (`REFUND`, at most the credit outstanding = −balance).
  - `void delete(AuthUser me, Long paymentId)` administrator; `DEPOSIT` rows go with their deposit entry.
  - Settled = sum of `amount + tdsAmount` of `MANUAL`, `DEPOSIT`, `RENT_CREDIT` − sum of `REFUND` amounts. Total = invoice total rounded to 2.
- Endpoints: `POST /api/billing/invoices/{id}/payments`, `POST /api/billing/invoices/{id}/refunds` (`BILLING:CREATE`; any INVOICE, sale or rent), `GET /api/billing/payments?from=&to=&customerId=&q=` (`BILLING:VIEW`), `DELETE /api/billing/payments/{id}`.
- Deposit: `POST /api/rentals/{id}/deposits` body gains `invoiceId` (only with `ADJUSTED`; must be an invoice of a bill of this contract with balance ≥ amount).
- Refund guard: `REFUNDED` deposit entry by a non-administrator answers 409 listing draft bills with lines and invoices with balance of the contract.
- Final bill finalise writes one `RENT_CREDIT` per `Credit` of the calculator against the invoice of the bill that invoiced that period, gross = net + net × invoice GST% ÷ 100 (each rounded to 2), note "Rent credit, early return (N days)"; reopen of the final bill deletes them, 409 if a `REFUND` exists on those invoices.

- [ ] **Step 1:** e2e checks: payment on a quotation or proforma 400; amount 0 with TDS 0 400; three decimals 400; future date 400; above balance 409; part payment gives `PART` and balance; amount + TDS to the paisa gives `PAID` (use the 4179.74-style total to prove rounding); two payments of the whole balance at once: one 200 one 409 (Review Focus 2); payment on a sale invoice works and that invoice can no longer be deleted (409) nor edited below the settled total (409) but still edited above it; delete by non-admin 403, admin 200; `BILLING:VIEW` only cannot pay (403); other company 404; deposit `ADJUSTED` with `invoiceId` creates a `DEPOSIT` payment and deleting the deposit entry removes it; `invoiceId` of another contract 400; refund guard 409 for non-admin naming the invoice, 200 for admin; early return: final bill view shows `creditPreview` 64478.57-style figure for its dates, finalise writes the credit, invoice balance falls by it; when that invoice was already paid in full the balance is negative, refund above the credit 409, refund of the credit brings balance to 0; reopen of the final bill removes credits, refused after a refund; return on the last day of a month gives no credit; return back-dated across a month end gives two credits (Review Focus 3).
- [ ] **Step 2:** Run: FAIL. **Step 3:** Implement. **Step 4:** `mvn -q -o test`; script all pass. **Step 5:** Commit "Payments, TDS, deposit settlement and rent credits".

### Task 8: Dues, to-do, dashboard tiles, customer statement and PDF

**Files:**
- Create: `BillingReportController.java` (`/api/billing`), `CustomerStatementService.java`, `CustomerStatementRenderer.java`
- Modify: `DashboardController.java` (billing tiles for `BILLING:VIEW`), `CustomerController.java` (statement endpoints)
- Test: `backend/src/test/java/com/saas/quote/CustomerStatementRendererTest.java`, e2e section "Dues and statement"

**Interfaces:**
- Consumes: Task 7 `moneyOf`.
- Produces:
  - `GET /api/billing/dues?customerId=&overdueOnly=&q=` returning `{rows: [{invoiceId, refNo, date, dueDate, customerId, customerName, contractRef, rentInvoice, total, settled, balance, daysOverdue}], totalBalance, buckets: {notDue, d1_30, d31_60, d61_90, over90}}`; invoices dated before `duesFromDate` excluded; rows with balance ≠ 0.
  - `GET /api/billing/todo` returning `{drafts: [...], readingsOverdue: [...], billingStartMissing: [...]}` (reading overdue = ON_RENT with no timeline point in the last 35 days).
  - `GET /api/customers/{id}/statement?from=&to=` (`BILLING:VIEW`): `{from, to, opening, rows: [{date, kind, ref, description, debit, credit, tds, balance}], closing, depositHeld}`; default range 1 April of the current financial year to today; kinds `INVOICE, PAYMENT, RENT_CREDIT, REFUND`; `DEPOSIT`-source payments show as `PAYMENT` with "from deposit".
  - `GET /api/customers/{id}/statement/pdf` (`BILLING:VIEW` and `PDF:DOWNLOAD`); `byte[] CustomerStatementRenderer.render(String companyName, String companyAddress, Customer c, Statement s)`.
  - `GET /api/dashboard/billing` returning `{draftBills, overdueAmount, readingsOverdue}`.

- [ ] **Step 1:** `CustomerStatementRendererTest`: renders a statement with an invoice, a payment with TDS, a rent credit and a refund; text extracted with `PdfTextExtractor` contains the customer name, each reference, "Rent credit", the closing balance and "Credit note to be issued by accounts"; file written to `backend/target/sample-customer-statement.pdf`. e2e checks: dues rows and `totalBalance` equal the sum of open balances created in Task 7's section; an invoice with a past due date lands in the right bucket; `overdueOnly` filters; an invoice dated before `duesFromDate` (set the date forward, then back) disappears and returns (Review Focus 4); customer filter; statement closing = opening + debits − credits − tds and equals the customer's dues total; `depositHeld` matches the contract; todo lists the draft, the contract without a recent reading and the opening contract without billing start; rights and other-company checks; dashboard billing endpoint needs `BILLING:VIEW`.
- [ ] **Step 2:** Run both: FAIL. **Step 3:** Implement. **Step 4:** `mvn -q -o test`; script all pass. **Step 5:** Commit "Dues list, billing to-do and customer statement".

### Task 9: Screens on the contract: readings, diesel, bills, bill page

**Files:**
- Create: `frontend/src/app/readings-card.component.ts`, `fuel-card.component.ts`, `bills-card.component.ts`, `bill-detail.component.ts`
- Modify: `frontend/src/app/api.ts`, `rental-detail.component.ts`, `app.routes.ts` (`billing/bills/:id`, guarded by `BILLING:VIEW`)

**Interfaces:**
- Consumes: endpoints of Tasks 1 to 7. `api.ts` gains types `Reading, FuelEntry, BillSummary, BillView, BillLine, InvoiceMoney` and one method per endpoint.
- Contract page: *Readings* card (shown from ON_RENT on; add form: date-time defaulting to now, hour meter, fuel %, note, camera input; "Meter was replaced" section only for administrators; list newest first with hours since previous and photo thumbnail; delete where allowed), *Diesel* card only when `fuelBy = OWNER`, *Bills* card for `BILLING:VIEW` (period, status, total, invoice number with paid badge, link to the bill). Opening form gains the two billing-start fields; contract header shows an administrator-only "Set billing start" and "Correct operator charge" where the spec allows; operator label reads "per month" or "per day" by basis.
- Bill page: period, meter working ("1,600.0 to 1,790.0 = 190.0 h, included 154.8, extra 35.2"), lines table with GST and total, `OTHER` lines editable while DRAFT, the `missingReading` message as a notice with a link to the contract, credit preview on a final bill, Finalise (with the late-reading reason box for administrators), Invoice link and PDF, Reopen for administrators.
- Deposit dialog: `ADJUSTED` offers the contract's open invoices; `REFUNDED` shows what is still open.

- [ ] **Step 1:** Add API types and methods; `npx ng build` green.
- [ ] **Step 2:** Build the four components and the contract page changes; `npx ng build` green, no warnings.
- [ ] **Step 3:** Commit "Readings, diesel and bills on the contract screen". (Browser pass is done once, in Task 10 Step 4, for Tasks 9 and 10 together.)

### Task 10: Rent billing page, payments, invoice badges, statement, settings

**Files:**
- Create: `frontend/src/app/billing.component.ts`, `payment-dialog.component.ts`, `customer-statement.component.ts`
- Modify: `app.routes.ts` (`billing`), `app.component.ts` (menu "Rent billing" for `BILLING:VIEW`), `quote-list.component.ts` and `quote-form.component.ts` (paid badge; payments list and "Record payment" on invoices for `BILLING:CREATE`; rent invoices read-only with a link to the bill), `customer-detail.component.ts` (statement section, balance due), `dashboard.component.ts` (three tiles), the company settings component (four billing fields)

- [ ] **Step 1:** Build the screens: *To do* (drafts with missing-reading flag, readings overdue, billing start missing, "Prepare bills"), *Dues* (table, ageing strip, filters, "Record payment" per row; negative balances shown as "In credit" with "Record refund"), *Payments* (list, filters, delete for administrators). Payment dialog: date, amount, TDS, mode, reference, note; shows balance and refuses more on the client too. Statement: date range, table with running balance, deposit held, PDF button.
- [ ] **Step 2:** `npx ng build` green, no warnings.
- [ ] **Step 3:** Start backend and frontend locally on a database carrying the e2e data.
- [ ] **Step 4:** Browser pass, desktop and 375 px, as administrator and as a user holding only `RENTALS:VIEW/EDIT` and as a user holding only `BILLING` rights (Review Focus 5): add a reading with a photo from the contract; see the draft bill pick it up; finalise; open invoice PDF; record a part payment and the rest with TDS; early-return contract shows the credit; dues and statement agree; statement PDF opens; no button leads to a 403; no horizontal overflow at 375 px. Look at the rent invoice PDF and statement PDF by eye. Fix what is found, each fix with a failing check first where a check can express it.
- [ ] **Step 5:** Commit "Rent billing, payments and statement screens".

### Task 11: Whole-branch verification

- [ ] **Step 1:** `cd backend && mvn -q -o test`. Expected: green.
- [ ] **Step 2:** `cd frontend && npx ng build`. Expected: complete, no errors or warnings.
- [ ] **Step 3:** e2e on a fresh database. Expected: all checks pass (501 old plus the new sections).
- [ ] **Step 4:** Upgrade check (Review Focus 4): take a database at V16 holding the phase 1 e2e data (contracts on rent, returned, opening entries, sale invoices), start the new backend on it: Flyway applies V17 without error; old invoices are not on the dues list; `prepare` skips the opening contract without billing start and bills the others from their dispatch dates; setting billing start on a returned contract lets it close.
- [ ] **Step 5:** `git status` clean; `git log --oneline main..HEAD` shows one commit per task plus the two documents.
