# Rental phase 1: fleet register and rental contract

Date: 2026-12-16. Status: awaiting approval. Reviewed once by a builder check; its six questions are answered below.

## Intent

Accurate Powertech gives gensets on rent. The software today follows a sale (enquiry, quotation, proforma, tax invoice)
and has no record of the gensets themselves. Phase 1 gives the team one place that answers: which genset is where, with
which customer, since when, under what terms, and in what condition it left and came back.

Monthly billing, meter readings during the rental, and servicing are later phases. Phase 1 must record what those
phases will need (contract terms, opening and closing meter and fuel) so they can be added without rework.

## Goals

1. A register of individual gensets with a status the system keeps correct.
2. A quotation that can state rental terms and print them.
3. A rental contract tied to one customer and one genset.
4. A dispatch record and a return record: checklist, hour meter, fuel level, photos, who received it.
5. A record of deposit money received, adjusted and refunded.
6. Rules that stop the common mistakes: double booking, dispatch without deposit, a closing meter below the opening one.

## Non-goals (later phases)

- Rent invoices, extra-hour and diesel billing.
- Meter and diesel readings between dispatch and return.
- Service schedule, breakdown tickets, replacement genset under the same contract.
- Availability calendar by date. Phase 1 knows only the current status.
- Delivery challan and e-way bill as tax documents.
- Contract extension as its own record. In phase 1 the expected end date is simply edited.
- Solar project tracking.

## Anti-goals

- Changing how sale quotations, proformas and invoices behave or print.
- Hard-coding the commercial defaults. Every term is a field on the contract.
- A genset status that a user can set to something the contract contradicts.

## Constraints

- Existing stack and conventions: Spring Boot 3.5, Java 17, JPA with `ddl-auto: validate`, Flyway (next is V14),
  Angular 20 standalone components, package `com.saas.quote`, `@Requires(module, right)`, tenant scoping on every query.
- Photos go through `StorageService` as site photos do (re-encoded JPEG, 1600 px, 40 MP cap, one request per photo).
- Numbering uses `NumberingLock` with a new series constant and a unique index, as V11 does for statements.
- Merging to `main` deploys to the dev server; the migration must be safe on existing data.

## Approaches considered

- **A. Rental module beside sales, quotation reused (chosen).** New tables for genset, contract, handover and deposit.
  The rental quotation is the existing quotation with rental terms added. Chosen by the user: gives the asset and the
  contract proper records without copying numbering, PDF, tax and access logic.
- **B. Stretch the enquiry.** Rental fields and a genset link on the enquiry, no contract table. Smallest build, but one
  enquiry would hold one genset and one period, and phase 2 billing would need it redone.
- **C. Separate rental quotation document.** Own table, PDF and numbering. Leaves sale code untouched but duplicates it.

## Design

### Rights

Two new modules in `AppModule`, both ready, not admin-only, rights VIEW, CREATE, EDIT, DELETE:

- `FLEET` ("Genset fleet", group Masters)
- `RENTALS` ("Rental contracts", group Workspace)

V14 copies no grants. Both modules start with no rights for non-admin roles; an administrator grants them deliberately
in the rights grid. (Decided by the user.)

Visibility: anyone with `RENTALS:VIEW` sees every rental contract of the company. The own-only scope that applies to
quotations and enquiries does not apply to rentals, so yard and accounts staff can record dispatch, return and deposit
without a role that opens all sales data. Handover and deposit entries need `RENTALS:EDIT`. (Decided by the user.)

### Genset (`genset_unit`)

| Field | Notes |
|---|---|
| code | Asset number, required, unique per company (e.g. `DG-014`) |
| serialNo, make, model | Text; serialNo unique per company when given |
| kva | Required, decimal |
| phase | `SINGLE` or `THREE` |
| tankLitres | Optional, fuel tank size |
| yearOfManufacture | Optional |
| hourMeter | Latest known reading; updated by dispatch and return |
| status | See below |
| location | Free text: yard name, or the site while on rent |
| productId | Optional link to the product catalogue |
| notes, active | `active=false` hides a sold or scrapped genset without deleting history |

Statuses: `AVAILABLE`, `RESERVED`, `ON_RENT`, `IN_SERVICE`, `BREAKDOWN`.

- `RESERVED` and `ON_RENT` are set only by the contract flow, never by hand.
- A user with FLEET:EDIT may move a genset between `AVAILABLE`, `IN_SERVICE` and `BREAKDOWN` only while no open
  contract holds it.
- A genset can be deleted only if no contract ever used it; otherwise it is made inactive.

Screens: fleet list (filter by status, kVA, text search; status counts at the top), genset detail (fields, current
contract if any, past contracts).

Import: the fleet can be loaded from an Excel sheet, built on `Sheets` the way parts and users are imported
(`PartImportService`). Columns: code, serial number, make, model, kVA, phase, tank litres, year, hour meter, location,
notes. Rows are matched on code: new codes are added, existing ones updated, and status is never changed by import.
The result lists rows added, updated and refused with the reason. Needs `FLEET:CREATE`; a row that updates an existing
genset also needs `FLEET:EDIT`. An empty cell or a missing column leaves the stored value, and a genset held by a
contract keeps its location and hour meter. (Import decided by the user; these limits added after review.)

### Rental quotation

`Quotation` gains `rental` (boolean, default false) and a rental terms block, all nullable:

| Field | Default offered on screen |
|---|---|
| rentBasis | `MONTH` (`MONTH` or `DAY`) |
| rentAmount | none |
| rentalPeriod | none, counted in the rent basis (months or days) |
| hoursIncluded | none; per month for `MONTH`, per day for `DAY` |
| extraHourRate | none |
| fuelBy | `CUSTOMER` (`CUSTOMER` = dry hire, `OWNER` = wet hire) |
| depositAmount | none, per genset |
| rentalQuantity | 1; number of gensets of this size |

The flag is available only when the business line is GENSET and the document type is QUOTATION. When set:

- The quotation form shows a "Rental terms" block.
- Rent, hours, extra-hour rate and deposit are per genset. A deal with different sizes is quoted as separate
  quotations. (Decided by the user.)
- One-time charges (transport, installation, operator) stay as ordinary item lines, so their totals and tax work as
  today.
- Convert to proforma or invoice is not offered for a rental quotation. Its next step is "Create rental contract",
  which may be used once per genset quoted: the action is refused when the quotation already has `rentalQuantity`
  contracts that are not cancelled.

PDF of a rental quotation (designer's call):

- Cover title reads "GENSET RENTAL OFFER" in place of the supply and commissioning wording.
- The offer chapter (`offer()`) is replaced by a "Rental terms" table: genset size and quantity, rent per month or
  day per genset, period, running hours included, extra-hour rate, who supplies diesel, security deposit, and a line
  "GST extra as applicable" using the quotation's GST percent. No "TOTAL PROJECT PRICE" figure is printed.
- The Bill of Material table (`bom()`) is retitled "One-time charges" with its own total and GST, and is omitted when
  the quotation has no item lines.
- Sections and letter come from the template as today. No separate default rental template is seeded; the company can
  create one under Templates.

Sale quotations are unchanged: the flag is false and the block is absent from screen and PDF.

### Rental contract (`rental_contract`)

| Field | Notes |
|---|---|
| refNo | `RNT/<year>/<n>`, per company, new `NumberingLock` series, unique index |
| customerId | Required |
| enquiryId, quotationId | Optional links; filled when created from either |
| gensetId | Optional while draft, required to confirm |
| siteAddress, siteContact, sitePhone | Where the genset goes |
| startDate, expectedEndDate | Planned dates |
| rentBasis, rentAmount, hoursIncluded, extraHourRate, fuelBy | Copied from the quotation, editable until dispatch |
| depositRequired | Amount; 0 allowed |
| transportCharge, operatorCharge | Optional amounts, informational in phase 1 |
| signedOn | Date the customer signed the rental agreement |
| status | See below |
| ownerId, notes, createdBy, createdAt, updatedAt | As on enquiries |

Statuses and what moves them:

1. `DRAFT`: created by hand, from an enquiry, or from a rental quotation. Genset not yet held.
2. `CONFIRMED`: action "Confirm and reserve". Needs a genset that is `AVAILABLE` and active. Genset becomes `RESERVED`.
3. `ON_RENT`: set by saving the dispatch record. Genset becomes `ON_RENT`, its location becomes the site address.
4. `RETURNED`: set by saving the return record. Genset becomes `IN_SERVICE` (it must pass a yard check before the next
   hire) and its location is cleared.
5. `CLOSED`: action "Close contract". Allowed only when the deposit balance held is zero.
6. `CANCELLED`: allowed from `DRAFT` or `CONFIRMED`; releases the genset to `AVAILABLE`.

A partial unique index on `rental_contract (genset_id)` where status is `CONFIRMED` or `ON_RENT` guarantees one open
contract per genset even under concurrent requests.

The rental agreement itself is prepared and signed outside the system in phase 1; no contract document is generated.
Pages of the signed copy are uploaded as images (`rental_contract_photo`, same mechanics as site photos, up to 20).
PDF upload is not supported. (Designer's call.)

The genset on a `CONFIRMED` contract may be swapped for another available one (the first is released). After dispatch
it cannot be changed in phase 1.

Existing rentals at go-live: an administrator may create a contract with "Already on rent". It needs customer, genset
(`AVAILABLE`), site, terms, the real start date (may be in the past) and the opening hour meter. It goes straight to
`ON_RENT` with a dispatch record marked "opening entry" that needs no photo, checklist, signature date or deposit; the
genset becomes `ON_RENT`. Deposit already held is entered as an ordinary `RECEIVED` entry with its real date. The
opening entry is logged. (Decided by the user.)

The enquiry's stage is not changed automatically. The enquiry detail screen shows its rental contracts and offers
"Create rental contract" for GENSET enquiries at stage Order received or later.

### Dispatch and return (`rental_handover`, `rental_handover_photo`)

One dispatch record and at most one return record per contract.

| Field | Notes |
|---|---|
| contractId, kind | `DISPATCH` or `RETURN` |
| at | Date and time |
| hourMeter | Required. Return must be greater than or equal to dispatch |
| fuelPercent | Required, 0 to 100 |
| checklist | JSON list of `{item, ok, remark}` |
| receivedBy, receivedPhone | Customer's person at dispatch; yard person at return |
| vehicleNo, challanNo | Optional text |
| notes | Damage and missing items go here at return |
| userId, userName | Who recorded it |

Checklist items are a fixed list in code for phase 1: canopy and body, doors and locks, battery, control panel and
meters, radiator and coolant, engine oil level, exhaust and silencer, fuel tank and cap, cables and lugs, earthing
kit, tool kit and manual, emergency stop.

Photos: same mechanics as site photos, up to 30 per handover, each with an optional caption.

A handover is saved in two steps, because photos travel one request each (designer's call):

1. Save as draft (`completed=false`). Nothing else changes. Photos are then added to the draft.
2. "Complete dispatch" or "Complete return" checks the rules (at least one photo, meter and fuel present, dispatch
   gate below, return meter not below dispatch meter) and only then changes the contract and genset status.

A draft can be edited or discarded freely. An abandoned draft leaves contract and genset as they were.

Completing a dispatch is refused unless the contract is `CONFIRMED`, `signedOn` is set, and deposit held (received less adjusted and refunded) is at least
`depositRequired`. A user with the Admin role may override with a written reason; the override and reason go to the
activity log and show on the contract.

A completed handover can be corrected by its author or an admin until the contract is closed; every correction is logged.

A one-page printable handover sheet (PDF via `PdfKit`) lists contract, genset, meter, fuel, checklist and a signature
line, so the driver can get a signature on paper. A photo of the signed sheet is uploaded like any other photo.

### Deposit (`rental_deposit_entry`)

| Field | Notes |
|---|---|
| contractId, type | `RECEIVED`, `ADJUSTED` (kept against dues or damage), `REFUNDED` |
| amount, date | Positive amount |
| mode, reference | Cash, bank transfer, cheque, UPI; reference text |
| note, userId, userName | |

Balance held = received minus adjusted minus refunded. It may not go below zero. Entries are not edited; a wrong entry
is deleted by an admin (logged) and re-entered. The deposit is a record only: it creates no invoice and no accounting
entry.

### Screens

- Sidebar: "Genset fleet" under Masters, "Rental contracts" under Workspace, each shown by its VIEW right.
- Rental contracts list: filter by status, search by customer, genset code or reference.
- Rental contract detail: terms, genset, deposit entries with balance, dispatch card, return card, activity timeline,
  and the actions valid for the current status.
- Quotation form: rental switch and terms block.
- Enquiry detail: linked contracts and the create action.

### Activity log

Every create, status change, handover save or correction, deposit entry, override and delete is written through
`AuditService`, as the existing modules do.

## Left to the builder

- Class, endpoint and component names and file layout, following the existing code.
- Exact column types and index names.
- Layout of the screens and of the handover sheet, in the existing visual style.
- Wording of validation messages.
- How the tests are split between unit tests and `scripts/e2e_local.py`; both must cover the rules in Goals item 6.

## Calls made by the designer, not confirmed by the client

- Commercial defaults: monthly basis, dry hire, deposit optional per contract.
- A returned genset goes to `IN_SERVICE`, not straight to `AVAILABLE`.
- Dispatch override is for the Admin role only.
- At least one photo per handover, with the draft-then-complete flow.
- Rental quotation PDF layout as described.
- Rental agreement made outside the system; signed pages uploaded as images only.
- Fixed checklist items, listed above.
- No automatic enquiry stage change.
- Rental quotations cannot be converted to proforma or tax invoice.
