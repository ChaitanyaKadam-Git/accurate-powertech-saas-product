# Rental Phase 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a genset fleet register, rental quotations, rental contracts tied to one genset, dispatch and return records with photos, and a deposit record.

**Architecture:** A rental module beside the sales flow in the same package (`com.saas.quote`). The existing `Quotation` gains rental terms; new tables hold genset, contract, handover and deposit. Contract actions are the only thing that sets a genset to `RESERVED` or `ON_RENT`.

**Tech Stack:** Spring Boot 3.5, Java 17, JPA (`ddl-auto: validate`), Flyway, PostgreSQL 16, OpenPDF via `PdfKit`, Angular 20 standalone components, Python end-to-end script.

**Spec:** `docs/superpowers/specs/2026-12-16-rental-phase-1-design.md`. Read it before any task; this plan does not repeat its field tables.

## Global Constraints

- Branch `rental-phase-1`. Commit locally after each task; do not push, do not merge.
- Every query is scoped by `tenantId` from `AuthUser`. An id belonging to another company answers 404.
- Every endpoint carries `@Requires(module, right)`. New modules: `FLEET` ("Genset fleet", group "Masters") and `RENTALS` ("Rental contracts", group "Workspace"); both `adminOnly=false`, `ready=true`, rights VIEW, CREATE, EDIT, DELETE.
- No migration copies grants to the new modules.
- Rentals have no own-only scope: `RENTALS:VIEW` sees every contract of the company.
- Every create, status change, handover completion or correction, deposit entry, override and delete calls `AuditService.log(me, module, action, entityType, entityId, detail)`.
- Photos: `StorageService.save(tenantId, file, 1600)`, one multipart request per photo, endpoint declares `consumes = MULTIPART_FORM_DATA_VALUE`, files removed with `StorageService.delete` when the row goes.
- Errors are `ResponseStatusException` with a plain-English message: 400 for bad input, 404 for not found, 409 for a rule that the current state refuses.
- Sale quotations, proformas and invoices must behave and print exactly as before.
- Money and meter values are `BigDecimal`; hour meter has one decimal place at most and is never negative.
- Existing checks must stay green: `mvn -q test` in `backend/`, `npx ng build` in `frontend/`, and all 298 checks of `scripts/e2e_local.py`.

**Running the end-to-end script:** it needs a backend on a fresh database. Start PostgreSQL and a backend as the script's header comment describes, then `python3 scripts/e2e_local.py`. Each task appends its checks to this script in a new section titled with the task name, using the existing `call()` and `check()` helpers. "Run the e2e script" below means: restart the backend on an empty database, run the script, expect every check `ok` and exit code 0.

## Review Focus

1. Two requests confirm two contracts for the same genset at the same moment: one succeeds, the other gets 409 "already reserved", never 500. (Task 4)
2. An id from another company (customer, genset, quotation, enquiry, contract, handover) in any rental request: 404, nothing written. (Tasks 1, 4)
3. An import sheet with the same code twice, a blank kVA, or text in a number column: those rows are refused with a reason, the other rows are imported, no 500. (Task 2)
4. Meter or fuel out of range (negative meter, two decimals, fuel 101, return meter below dispatch meter): 400 with a message naming the field. (Task 6)
5. A quotation saved before this change (rental columns null) loads, saves, converts and prints as before. (Task 3)

---

### Task 1: Rights and genset register

**Files:**
- Modify: `backend/src/main/java/com/saas/quote/AppModule.java`
- Create: `backend/src/main/resources/db/migration/V14__genset_fleet.sql`
- Create in `backend/src/main/java/com/saas/quote/`: `GensetStatus.java`, `GensetUnit.java`, `GensetRepo.java`, `GensetController.java`
- Test: `scripts/e2e_local.py`

**Interfaces — produces:**
- `enum GensetStatus { AVAILABLE, RESERVED, ON_RENT, IN_SERVICE, BREAKDOWN }` with `label` and `boolean manual()` (true for AVAILABLE, IN_SERVICE, BREAKDOWN).
- Entity `GensetUnit` (table `genset_unit`): fields as the spec's Genset table, plus `tenantId`, `createdAt`, `updatedAt`. `status` stored as string. Unique `(tenant_id, code)`; unique `(tenant_id, serial_no)` where serial_no is not null.
- `GensetRepo`: `findByTenantIdOrderByCodeAsc(Long)`, `findByIdAndTenantId(Long, Long)`, `findByTenantIdAndCodeIgnoreCase(Long, String)`.
- REST, base `/api/gensets`:
  - `GET /` (FLEET:VIEW) params `status`, `q`, `activeOnly` (default true) → list of `GensetUnit`
  - `GET /counts` (FLEET:VIEW) → `Map<String, Long>` by status, active units only
  - `GET /{id}` (FLEET:VIEW) → `{genset, currentContract, pastContracts}`; the two contract parts are empty lists until Task 4 fills them
  - `POST /` (FLEET:CREATE), `PUT /{id}` (FLEET:EDIT): body is the editable fields; `status` and `hourMeter` are ignored on PUT
  - `POST /{id}/status` (FLEET:EDIT) body `{status}`: only between manual statuses, and only when the current status is manual; otherwise 409
  - `DELETE /{id}` (FLEET:DELETE): 409 when status is not manual; Task 4 adds the "used by a contract" refusal

- [ ] **Step 1: Write failing e2e checks** in a section "Genset fleet": user without FLEET rights gets 403 on list; admin creates `DG-001` (125 kVA, THREE) → 200, status `AVAILABLE`; duplicate code → 400; blank code or kVA ≤ 0 → 400; status to `IN_SERVICE` → 200; status to `ON_RENT` by hand → 409; counts show `IN_SERVICE: 1`; second company's admin gets 404 on that id; delete → 200; role with only `PRODUCTS:*` and `ENQUIRIES:*` rights has neither `FLEET:VIEW` nor `RENTALS:VIEW` in `/api/me`.
- [ ] **Step 2: Run the e2e script.** Expected: the new checks FAIL (404 on `/api/gensets`).
- [ ] **Step 3: Implement** the enum entries, migration, entity, repository and controller.
- [ ] **Step 4: Run `mvn -q test` and the e2e script.** Expected: all pass.
- [ ] **Step 5: Commit** `Genset fleet register with FLEET and RENTALS rights`.

### Task 2: Fleet import from Excel

**Files:**
- Create: `backend/src/main/java/com/saas/quote/GensetImportService.java`
- Modify: `GensetController.java`
- Test: `scripts/e2e_local.py`

**Interfaces:**
- Consumes: `Sheets.grid(MultipartFile)`; follow `PartImportService` and the import endpoints in `PartController` for shape and report format.
- Produces: `GET /api/gensets/import/template?format=xlsx|csv` and `POST /api/gensets/import` (multipart `file`, param `commit` boolean), both FLEET:CREATE. Headers exactly: `Code`, `Serial number`, `Make`, `Model`, `kVA`, `Phase`, `Tank litres`, `Year`, `Hour meter`, `Location`, `Notes`. Max 2000 rows. Report: `{committed, total, newCount, updateCount, invalid, created, updated, rows:[{row, code, kva, status: NEW|UPDATE|INVALID, reason}]}`.
- Rules: match on code, case-insensitive; existing code updates every column except status; new rows get `AVAILABLE`; `Phase` accepts `single`/`three`/`1`/`3`, blank means THREE.

- [ ] **Step 1: Write failing e2e checks:** template downloads; CSV with 3 good rows, one repeated code, one blank kVA, one `abc` as kVA → preview reports 3 NEW and 3 INVALID with reasons; commit creates 3; re-import with a changed make → 1 UPDATE, status untouched for a unit set to `IN_SERVICE`; a non-sheet file → 400.
- [ ] **Step 2: Run the e2e script.** Expected: new checks FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `mvn -q test` and the e2e script.** Expected: all pass.
- [ ] **Step 5: Commit** `Import genset fleet from Excel or CSV`.

### Task 3: Rental quotation

**Files:**
- Create: `backend/src/main/resources/db/migration/V15__rental_quotation.sql`
- Modify: `Quotation.java`, `QuotationController.java`, `QuotationPdfRenderer.java`
- Test: `backend/src/test/java/com/saas/quote/QuotationPdfRendererTest.java`, `scripts/e2e_local.py`

**Interfaces — produces:**
- `Quotation` fields: `boolean rental` (column `rental boolean not null default false`), `String rentBasis` (`MONTH`|`DAY`), `BigDecimal rentAmount`, `Integer rentalPeriod`, `BigDecimal hoursIncluded`, `BigDecimal extraHourRate`, `String fuelBy` (`CUSTOMER`|`OWNER`), `BigDecimal depositAmount`, `Integer rentalQuantity`.
- Save rules in `QuotationController`: `rental=true` only when business line is GENSET and doc type is QUOTATION, else 400; when rental, `rentAmount > 0` required, `rentBasis` defaults `MONTH`, `fuelBy` defaults `CUSTOMER`, `rentalQuantity` defaults 1 and must be 1 to 50; when not rental, all rental fields are stored null. Clone copies the rental fields. Convert on a rental quotation → 409 "A rental quotation becomes a rental contract, not an invoice".
- PDF for `rental=true`, as the spec's "PDF of a rental quotation": cover text `GENSET RENTAL OFFER`; `offer()` replaced by a new `rentalTerms(Document, Quotation)`; `bom()` heading `One-time charges`, skipped when there are no items; the string `TOTAL PROJECT PRICE` absent.

- [ ] **Step 1: Write failing unit tests** in `QuotationPdfRendererTest` (extract text the way the existing tests do): `rentalQuotationPrintsTermsAndNoProjectTotal` asserts the text contains `GENSET RENTAL OFFER`, `Rental terms`, the rent amount, `GST extra as applicable`, and does not contain `TOTAL PROJECT PRICE`; `rentalQuotationWithoutItemsOmitsCharges` asserts `One-time charges` absent; `saleGensetQuotationUnchanged` asserts `SUPPLY & COMMISSIONING OFFER` and `TOTAL PROJECT PRICE` present and `Rental terms` absent.
- [ ] **Step 2: Write failing e2e checks:** create rental quotation (GENSET) → 200 with defaults filled; rental on SOLAR → 400; rental with no rent → 400; rental quantity 0 → 400; convert → 409; clone keeps terms; PDF of it → 200 `%PDF`; an existing sale quotation created earlier in the script still saves, converts and prints (Review Focus 5).
- [ ] **Step 3: Run `mvn -q test` and the e2e script.** Expected: new tests and checks FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run `mvn -q test` and the e2e script.** Expected: all pass.
- [ ] **Step 6: Commit** `Rental terms on genset quotations`.

### Task 4: Rental contract

**Files:**
- Create: `backend/src/main/resources/db/migration/V16__rental_contracts.sql` (all rental tables of Tasks 4 to 6: `rental_contract`, `rental_contract_photo`, `rental_deposit_entry`, `rental_handover`, `rental_handover_photo`)
- Create in `com/saas/quote/`: `RentalStatus.java`, `RentalContract.java`, `RentalContractRepo.java`, `RentalContractPhoto.java`, `RentalContractPhotoRepo.java`, `RentalService.java`, `RentalController.java`; also the entities and repositories for deposit and handover (`RentalDepositEntry`, `RentalHandover`, `RentalHandoverPhoto` and their repos) so `validate` passes
- Modify: `NumberingLock.java` (add `RENTALS = 3`), `GensetController.java` (detail lists contracts; delete refused with 409 when any contract references the genset), `EnquiryController.java` (`Detail` gains `List<RentalRef> rentals`)
- Test: `scripts/e2e_local.py`

**Interfaces — produces:**
- `enum RentalStatus { DRAFT, CONFIRMED, ON_RENT, RETURNED, CLOSED, CANCELLED }` with `label`.
- `RentalContract` fields per spec, plus `tenantId`, `openingEntry` boolean, `overrideReason`, `overrideBy`. Unique `(tenant_id, ref_no)`. Partial unique index: `create unique index uq_rental_open_genset on rental_contract (genset_id) where status in ('CONFIRMED','ON_RENT')`.
- `RentalService` (transactional; the only code that writes `GensetUnit.status` to `RESERVED`/`ON_RENT` or releases it):
  - `RentalContract confirm(AuthUser me, Long contractId)`
  - `RentalContract swapGenset(AuthUser me, Long contractId, Long gensetId)`
  - `RentalContract cancel(AuthUser me, Long contractId)`
  - `RentalContract close(AuthUser me, Long contractId)`
  - `BigDecimal depositHeld(Long contractId)` (returns zero until Task 5 fills it)
  - A unique-index violation on confirm or swap is caught and rethrown as 409 "This genset is already reserved for another contract".
- REST, base `/api/rentals`:
  - `GET /` (VIEW) params `status`, `q` (customer name, genset code, ref) → rows `{id, refNo, status, statusLabel, customerId, customerName, gensetId, gensetCode, kva, startDate, expectedEndDate, rentBasis, rentAmount, depositRequired, depositHeld}`
  - `GET /{id}` (VIEW) → `{contract, customer, genset, statusLabel, depositHeld, deposits, dispatch, returned, photos, quotationRef, enquiryRef, actions}` where `actions` is the list of action names valid now (`CONFIRM`, `SWAP`, `CANCEL`, `DISPATCH`, `RETURN`, `CLOSE`)
  - `POST /` (CREATE) body: contract fields plus optional `quotationId`, `enquiryId`. With `quotationId`: the quotation must be rental, terms are copied from it, and the request is refused with 409 when the quotation already has `rentalQuantity` contracts not `CANCELLED`
  - `PUT /{id}` (EDIT): terms editable while `DRAFT` or `CONFIRMED`; after dispatch only `expectedEndDate`, site contact fields and `notes`
  - `POST /{id}/confirm`, `/{id}/swap` body `{gensetId}`, `/{id}/cancel`, `/{id}/close` (all EDIT)
  - `POST /{id}/photos` (EDIT, multipart, max 20), `DELETE /{id}/photos/{photoId}` (EDIT): signed-copy pages
  - `DELETE /{id}` (DELETE): only `DRAFT` or `CANCELLED`
- Ref number `RNT/<year>/<n>` under `numbering.lock(tenantId, NumberingLock.RENTALS)`.

- [ ] **Step 1: Write failing e2e checks:** create draft for a customer → `RNT/<year>/1`; confirm without genset → 409; confirm with `DG` available → `CONFIRMED`, genset `RESERVED`; second contract confirm on same genset → 409 (Review Focus 1, sequential form); two confirms fired from two threads on a fresh genset → exactly one 200 and one 409 (Review Focus 1); manual status change on reserved genset → 409; swap to another available genset → first becomes `AVAILABLE`; cancel → genset `AVAILABLE`, contract `CANCELLED`; create from rental quotation with quantity 2 → third create 409; create from sale quotation → 400; another company's customer, genset or quotation id → 404 (Review Focus 2); user with `RENTALS:VIEW` and own-only role sees a contract created by someone else; user without RENTALS rights → 403; delete of a genset that had a contract → 409; enquiry detail lists the contract created with `enquiryId`.
- [ ] **Step 2: Run the e2e script.** Expected: new checks FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `mvn -q test` and the e2e script.** Expected: all pass.
- [ ] **Step 5: Commit** `Rental contracts with genset reservation`.

### Task 5: Deposit record

**Files:**
- Modify: `RentalService.java`, `RentalController.java`
- Test: `scripts/e2e_local.py`

**Interfaces — produces:**
- `RentalService.depositHeld(Long contractId)` = RECEIVED − ADJUSTED − REFUNDED; `BigDecimal depositReceived(Long contractId)` = sum of RECEIVED.
- `POST /api/rentals/{id}/deposits` (RENTALS:EDIT) body `{type: RECEIVED|ADJUSTED|REFUNDED, amount, date, mode, reference, note}`; amount > 0; ADJUSTED or REFUNDED larger than held → 409; contract `CLOSED` or `CANCELLED` → 409, except REFUNDED on `CANCELLED`.
- `DELETE /api/rentals/{id}/deposits/{entryId}`: admin only (`me.admin()`), else 403; refused with 409 if removing it would make held negative.
- `close` (Task 4) now refuses with 409 "Deposit of ₹ … is still held" when held is not zero.

- [ ] **Step 1: Write failing e2e checks:** receive 50000 → held 50000; refund 60000 → 409; adjust 10000, refund 40000 → held 0; amount 0 or negative → 400; non-admin delete → 403; admin delete of the RECEIVED entry while refunds exist → 409; close with held > 0 → 409; list row shows `depositHeld`.
- [ ] **Step 2: Run the e2e script.** Expected: new checks FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run `mvn -q test` and the e2e script.** Expected: all pass.
- [ ] **Step 5: Commit** `Deposit entries on rental contracts`.

### Task 6: Dispatch, return and existing rentals

**Files:**
- Create: `com/saas/quote/HandoverChecklist.java`, `com/saas/quote/HandoverSheetRenderer.java`
- Modify: `RentalService.java`, `RentalController.java`
- Test: `backend/src/test/java/com/saas/quote/HandoverSheetRendererTest.java`, `scripts/e2e_local.py`

**Interfaces — produces:**
- `HandoverChecklist.ITEMS`: the 12 items of the spec, in that order, as `List<String>`. `GET /api/rentals/checklist` (VIEW) returns it.
- `RentalHandover`: fields per spec plus `completed` boolean, `completedAt`, `openingEntry` boolean. Unique `(contract_id, kind)`.
- REST under `/api/rentals/{id}/handovers/{kind}` where kind is `dispatch` or `return` (all RENTALS:EDIT):
  - `PUT` body `{at, hourMeter, fuelPercent, checklist:[{item, ok, remark}], receivedBy, receivedPhone, vehicleNo, challanNo, notes}` → creates or updates the draft; on a completed handover it is a correction, allowed only to its author or an admin while the contract is not `CLOSED`, and is logged with the old and new meter and fuel
  - `DELETE` → discards a draft; 409 once completed
  - `POST /photos` (multipart, param `caption`, max 30), `DELETE /photos/{photoId}`
  - `POST /complete` body `{overrideReason}` (optional) → runs the rules, then changes contract and genset as the spec's status list says, and writes `GensetUnit.hourMeter`
  - `GET /sheet` (RENTALS:VIEW) → one-page PDF from `HandoverSheetRenderer.render(RentalContract, Customer, GensetUnit, RentalHandover) : byte[]`
- Completion rules: at least one photo; `hourMeter` ≥ 0 with at most one decimal; `fuelPercent` 0 to 100; dispatch needs contract `CONFIRMED`, `signedOn` set and `depositReceived ≥ depositRequired` unless `me.admin()` and `overrideReason` is non-blank (stored on the contract and logged); return needs contract `ON_RENT`, a completed dispatch, and return meter ≥ dispatch meter. A draft return may be saved only when the contract is `ON_RENT`.
- `POST /api/rentals/opening` (admin only, else 403) body: contract fields with `gensetId`, `startDate` (may be past), `openingHourMeter` → contract `ON_RENT` with `openingEntry=true`, a completed dispatch handover with `openingEntry=true`, genset `ON_RENT`; genset must be `AVAILABLE` and active.

- [ ] **Step 1: Write failing unit test** `HandoverSheetRendererTest.sheetListsContractGensetAndChecklist`: rendered bytes start with `%PDF`; extracted text contains the contract ref, genset code, `Hour meter`, `Fuel level`, the first and last checklist item, and `Received by`.
- [ ] **Step 2: Write failing e2e checks:** save dispatch draft → contract still `CONFIRMED`, genset `RESERVED`; complete with no photo → 409; add photo; complete without `signedOn` → 409; set `signedOn`, deposit short → 409; non-admin with override reason → 409; admin with blank reason → 409; admin with reason → 200, contract `ON_RENT`, genset `ON_RENT` with location = site and meter = dispatch meter, override shown on detail; on a second contract the normal path (signed, full deposit) → 200; return draft with meter below dispatch, then complete → 400 naming hour meter (Review Focus 4); meter −1, meter `10.25`, fuel 101 → 400 each (Review Focus 4); valid return complete → contract `RETURNED`, genset `IN_SERVICE`, location empty, meter updated; second dispatch draft on a returned contract → 409; correction by another non-admin user → 403; correction by author → 200 and an activity entry; discard completed handover → 409; sheet PDF → 200 `%PDF`; photo 31 → 400; opening entry by non-admin → 403; opening entry by admin with a start date 60 days ago → `ON_RENT` with no photo; opening entry on a reserved genset → 409; close after return with zero deposit → `CLOSED`.
- [ ] **Step 3: Run `mvn -q test` and the e2e script.** Expected: new tests and checks FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run `mvn -q test` and the e2e script.** Expected: all pass.
- [ ] **Step 6: Commit** `Dispatch and return records, handover sheet, opening entries`.

### Task 7: Fleet screens

**Files:**
- Modify: `frontend/src/app/api.ts`, `app.routes.ts`, `app.component.ts`
- Create: `frontend/src/app/fleet.component.ts`, `frontend/src/app/genset-detail.component.ts`

**Interfaces — produces:**
- `api.ts`: types `Genset`, `GensetDetail`, `ImportReport` and methods `gensets(params)`, `gensetCounts()`, `genset(id)`, `saveGenset(g)`, `setGensetStatus(id, status)`, `deleteGenset(id)`, `gensetImportTemplate(format)`, `importGensets(file, commit)`.
- Routes `fleet` and `fleet/:id` guarded by `permGuard('FLEET', 'VIEW')`; sidebar link "Genset fleet" under Masters (the Masters heading condition also includes `FLEET:VIEW`).
- `fleet.component.ts`: status count tiles that filter on click, search box, table (code, kVA, make and model, serial, status badge, location, hour meter), add and edit dialog, import dialog modelled on the parts import (preview, then commit). Buttons shown by `auth.can('FLEET', …)`.
- `genset-detail.component.ts`: fields, manual status buttons only for manual statuses, current contract link, past contracts table.

- [ ] **Step 1: Implement**, following `parts.component.ts` for list, dialog and import patterns.
- [ ] **Step 2: Run `npx ng build`.** Expected: build succeeds with no errors.
- [ ] **Step 3: Check in the browser** against the local backend: add a genset, edit it, change status, import the template with two rows, open detail; at 375 px width nothing overflows; a user without FLEET rights sees no menu link and is redirected from `/fleet`.
- [ ] **Step 4: Commit** `Genset fleet screens`.

### Task 8: Rental contract screens

**Files:**
- Modify: `frontend/src/app/api.ts`, `app.routes.ts`, `app.component.ts`
- Create: `frontend/src/app/rentals.component.ts`, `frontend/src/app/rental-detail.component.ts`, `frontend/src/app/handover-card.component.ts`

**Interfaces:**
- Consumes: Task 7's `Genset` type and `gensets({status: 'AVAILABLE'})` for the genset picker.
- Produces: `api.ts` types `RentalRow`, `RentalDetail`, `DepositEntry`, `Handover`, `HandoverPhoto` and one method per endpoint of Tasks 4 to 6. Routes `rentals`, `rentals/new`, `rentals/:id` guarded by `permGuard('RENTALS', 'VIEW')` (`new` by CREATE); sidebar link "Rental contracts" under Workspace.
- `rentals.component.ts`: status filter, search, table of `RentalRow`, "New contract" and (admin only) "Already on rent" buttons.
- `rental-detail.component.ts`: terms form, genset picker, signed date and signed-copy photos, deposit table with balance and add-entry dialog, two `handover-card` instances, action buttons taken from `detail.actions`, override reason dialog when dispatch is refused for signature or deposit and the user is admin.
- `handover-card.component.ts` inputs `contractId`, `kind`, `handover`, `canEdit`; output `changed`. Shows draft form (date, meter, fuel, 12 checklist rows with OK switch and remark, receiver, vehicle, challan, notes), photo grid with caption and remove (reuse the thumbnail and large-view pattern of `enquiry-detail.component.ts`, including sequential upload with a per-file error list), "Print sheet" and "Complete" buttons.

- [ ] **Step 1: Implement.**
- [ ] **Step 2: Run `npx ng build`.** Expected: build succeeds with no errors.
- [ ] **Step 3: Check in the browser:** create contract, confirm with a genset, record deposit, save dispatch draft, add two photos, complete (refusal message shown when deposit is short), print sheet opens a PDF, return with a lower meter shows the server message, valid return, refund deposit, close. Check 375 px width.
- [ ] **Step 4: Commit** `Rental contract screens`.

### Task 9: Quotation form and enquiry links

**Files:**
- Modify: `frontend/src/app/api.ts`, `quote-form.component.ts`, `quote-list.component.ts`, `enquiry-detail.component.ts`

**Interfaces — consumes:** Task 3's quotation fields; Task 4's `POST /api/rentals` with `quotationId` or `enquiryId`; route `rentals/:id`.

- `quote-form.component.ts`: a "Rental quotation" switch, visible only for GENSET quotations; when on, a "Rental terms" block (basis, rent, period, hours included, extra-hour rate, diesel by, deposit, quantity), the items heading reads "One-time charges", convert buttons are hidden and "Create rental contract" appears on a saved rental quotation (needs `RENTALS:CREATE`) and navigates to the new contract.
- `quote-list.component.ts`: a "Rental" tag on rental quotations; convert action hidden for them.
- `enquiry-detail.component.ts`: a "Rental contracts" card listing `detail.rentals` with links, and "Create rental contract" for GENSET enquiries at stage ORDER or later (needs `RENTALS:CREATE`).

- [ ] **Step 1: Implement.**
- [ ] **Step 2: Run `npx ng build`.** Expected: build succeeds with no errors.
- [ ] **Step 3: Check in the browser:** rental quotation saves and its PDF shows the terms; a SOLAR quotation shows no switch; a sale GENSET quotation still converts to proforma; contract created from quotation carries its terms; second contract from a quantity-1 quotation shows the refusal message; enquiry card lists the contract.
- [ ] **Step 4: Commit** `Rental terms on the quotation form, contract links on enquiries`.

### Task 10: Whole-branch verification

- [ ] **Step 1:** `mvn -q test` in `backend/`. Expected: all pass.
- [ ] **Step 2:** `npx ng build` in `frontend/`. Expected: success.
- [ ] **Step 3:** Run the e2e script on a fresh database. Expected: every check `ok`, exit code 0, total above 298.
- [ ] **Step 4:** Start the backend on a copy of a database that is at V13 with data. Expected: V14 to V16 apply, startup healthy, existing quotations open and print.
- [ ] **Step 5:** `git status` clean; `git log --oneline origin/main..HEAD` lists one commit per task.
