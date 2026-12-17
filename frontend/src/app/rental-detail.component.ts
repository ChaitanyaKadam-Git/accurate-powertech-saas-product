import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Api, BillSummary, Customer, Genset, RentalContract, RentalDetail, periodLabel, rentalBadge } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';
import { PhotoGridComponent } from './photo-grid.component';
import { HandoverCardComponent } from './handover-card.component';
import { ReadingsCardComponent } from './readings-card.component';
import { FuelCardComponent } from './fuel-card.component';
import { BillsCardComponent } from './bills-card.component';

function today() { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 10); }
const EMPTY: RentalContract = { customerId: null, gensetId: null, siteAddress: '', siteContact: '', sitePhone: '', startDate: null, expectedEndDate: null,
  rentBasis: 'MONTH', rentAmount: null, hoursIncluded: null, extraHourRate: null, fuelBy: 'CUSTOMER', depositRequired: null, transportCharge: null,
  operatorCharge: null, signedOn: null, notes: '', openingHourMeter: null, billedUpTo: null, billedUpToMeter: null };

/** One rental contract: terms, genset, signed copy, deposit, dispatch and return. Also the "new contract" form. */
@Component({
    imports: [FormsModule, DecimalPipe, DatePipe, IconComponent, RouterLink, PhotoGridComponent, HandoverCardComponent, ReadingsCardComponent, FuelCardComponent, BillsCardComponent],
    template: `
    <p><a routerLink="/rentals">&larr; Rental contracts</a></p>
    @if (error) { <p class="error">{{ error }}</p> }

    @if (isNew) {
      <div class="page-h"><div><h1>{{ opening ? 'Rental already running' : 'New rental contract' }}</h1>
        <p class="muted">{{ opening ? 'For a genset that was already at a customer site before you started using this software. It is entered directly as On rent.' : 'It starts as a draft. The genset is held only when you confirm the contract.' }}</p></div></div>
    } @else if (d; as d) {
      <div class="page-h">
        <div><h1>{{ d.contract.refNo }} <span class="badge" [class]="badge(d.contract.status)">{{ d.statusLabel }}</span></h1>
          <p class="muted">{{ d.customer?.name }}@if (d.genset) { · {{ d.genset.code }}, {{ d.genset.kva | number: '1.0-1' }} kVA }
            @if (d.quotationRef; as q) { · from quotation <a [routerLink]="['/quote', q.id]">{{ q.refNo }}</a> }
            @if (d.enquiryRef; as e) { · enquiry <a [routerLink]="['/enquiries', e.id]">{{ e.refNo }}</a> }</p></div>
        @if (canEdit) {
          <div>
            @if (can('CONFIRM')) { <button [disabled]="busy" (click)="act('confirm')">Confirm and reserve genset</button> }
            @if (can('SWAP')) { <button class="ghost" [disabled]="busy" (click)="openSwap()">Swap genset</button> }
            @if (can('CLOSE')) { <button [disabled]="busy" (click)="act('close')">Close contract</button> }
            @if (can('CANCEL')) { <button class="ghost danger" [disabled]="busy" (click)="act('cancel')">Cancel contract</button> }
          </div>
        }
      </div>
      @if (actionError) { <p class="error">{{ actionError }}</p> }
      @if (d.contract.status === 'DRAFT') { <p class="notice">Draft: nothing is held yet. Choose the genset, save, then confirm to reserve it.</p> }
      @if (d.contract.status === 'CONFIRMED') { <p class="notice">{{ d.genset?.code }} is reserved. To dispatch: mark the agreement as signed, record the deposit, then complete the dispatch below.</p> }
      @if (d.contract.status === 'RETURNED') { <p class="notice">The genset is back. Finalise the bills, adjust or refund the deposit, then close the contract.</p> }
      @if (d.contract.openingEntry) { <p class="hint">Entered as a rental that was already running.</p> }
      @if (needsBillingStart) {
        <p class="notice"><b>Billing start not set.</b> This rental was entered as already running, so the software does not know up to which day rent was billed outside it. No bills are prepared until an administrator sets it.
          @if (auth.isAdmin()) { <button class="link" (click)="openStart()">Set billing start</button> }</p>
      } @else if (d.contract.billedUpTo) {
        <p class="hint">Billed outside the software up to {{ d.contract.billedUpTo | date: 'dd MMM yyyy' }} (hour meter {{ d.contract.billedUpToMeter | number: '1.1-1' }}); bills here start the next day.
          @if (canSetStart) { <button class="link" (click)="openStart()">Change</button> }</p>
      } @else if (canSetStart) {
        <p class="hint">Rent already billed by hand for part of this contract? <button class="link" (click)="openStart()">Set billing start</button></p>
      }
      @if (d.contract.overrideReason) { <p class="notice"><b>Dispatch allowed by {{ d.contract.overrideBy }}</b> without the signed agreement or the full deposit. Reason: {{ d.contract.overrideReason }}</p> }
    }

    @if (f) {
      <div class="card">
        <div class="card-h"><div><h3>Contract terms</h3>
          <p>@if (locked) { The genset has been dispatched: only the expected return date, site contact, signed date and notes can change. } @else { What was agreed with the customer for this genset. }</p></div></div>
        <fieldset class="plain" [disabled]="readOnly">
          <div class="grid">
            @if (isNew) {
              <label class="wide"><span>Customer <span class="req">*</span></span>
                <select [(ngModel)]="f.customerId" (ngModelChange)="pickCustomer()"><option [ngValue]="null">Choose a customer</option>@for (c of customers; track c.id) { <option [ngValue]="c.id">{{ c.name }} ({{ c.code }})</option> }</select></label>
            }
            @if (isNew || d?.contract?.status === 'DRAFT') {
              <label class="wide"><span>Genset @if (opening) { <span class="req">*</span> }</span>
                <select [(ngModel)]="f.gensetId"><option [ngValue]="null">{{ opening ? 'Choose the genset' : 'Decide later' }}</option>
                  @for (g of pickable; track g.id) { <option [ngValue]="g.id">{{ g.code }} · {{ g.kva }} kVA{{ g.make ? ' · ' + g.make : '' }}{{ g.model ? ' ' + g.model : '' }}{{ g.status !== 'AVAILABLE' ? ' (' + g.statusLabel + ')' : '' }}</option> }
                </select>
                <span class="muted small">Only gensets that are free now are listed.</span></label>
            }
            <label class="wide">Site address<textarea rows="2" [(ngModel)]="f.siteAddress" [disabled]="locked" placeholder="Where the genset will run"></textarea></label>
            <label>Site contact person<input [(ngModel)]="f.siteContact" /></label>
            <label>Site contact phone<input [(ngModel)]="f.sitePhone" inputmode="tel" maxlength="40" /></label>
            <label><span>Start date @if (opening) { <span class="req">*</span> }</span><input type="date" [(ngModel)]="f.startDate" [disabled]="locked" [max]="opening ? todayStr : null" /></label>
            <label>Expected return date<input type="date" [(ngModel)]="f.expectedEndDate" /></label>
            <label>Rent charged per<select [(ngModel)]="f.rentBasis" [disabled]="locked"><option value="MONTH">Month</option><option value="DAY">Day</option></select></label>
            <label><span>Rent (&#8377;, excl. GST) <span class="req">*</span></span><input type="number" min="0" [(ngModel)]="f.rentAmount" [disabled]="locked" /></label>
            <label>Running hours included per {{ f.rentBasis === 'DAY' ? 'day' : 'month' }}<input type="number" min="0" [(ngModel)]="f.hoursIncluded" [disabled]="locked" /></label>
            <label>Extra hour rate (&#8377;)<input type="number" min="0" [(ngModel)]="f.extraHourRate" [disabled]="locked" /></label>
            <label>Diesel by<select [(ngModel)]="f.fuelBy" [disabled]="locked"><option value="CUSTOMER">Customer</option><option value="OWNER">Us (charged at actuals)</option></select></label>
            <label>Security deposit required (&#8377;)<input type="number" min="0" [(ngModel)]="f.depositRequired" [disabled]="locked" /></label>
            <label>Transport charge (&#8377;)<input type="number" min="0" [(ngModel)]="f.transportCharge" [disabled]="locked" /></label>
            <label>Operator charge (&#8377; per {{ f.rentBasis === 'DAY' ? 'day' : 'month' }})<input type="number" min="0" [(ngModel)]="f.operatorCharge" [disabled]="locked" />
              @if (canFixOperator) { <span class="small"><button type="button" class="link" (click)="openOperator()">Correct operator charge</button></span> }</label>
            @if (!opening) { <label>Agreement signed on<input type="date" [(ngModel)]="f.signedOn" [max]="todayStr" />@if (!locked) { <span class="muted small">Needed before dispatch.</span> }</label> }
            @if (opening) {
              <label><span>Hour meter when it went out <span class="req">*</span></span><input type="number" min="0" step="0.1" [(ngModel)]="f.openingHourMeter" /></label>
              <label><span>Rent already billed up to <span class="req">*</span></span><input type="date" [(ngModel)]="f.billedUpTo" [max]="todayStr" /><span class="muted small">Bills made here start the next day.</span></label>
              <label><span>Hour meter on that day <span class="req">*</span></span><input type="number" min="0" step="0.1" [(ngModel)]="f.billedUpToMeter" /></label>
            }
            <label class="wide">Notes<textarea rows="2" [(ngModel)]="f.notes"></textarea></label>
          </div>
        </fieldset>
        @if (formError) { <p class="error">{{ formError }}</p> }
        @if (saved) { <p class="ok">Saved.</p> }
        @if (!readOnly) {
          <div style="margin-top:12px">
            <button [disabled]="busy" (click)="save()">{{ isNew ? (opening ? 'Enter as on rent' : 'Create draft contract') : 'Save changes' }}</button>
            @if (isNew) { <a class="btn ghost" routerLink="/rentals">Cancel</a> }
          </div>
        }
        @if (!isNew && canDelete) {
          <div style="margin-top:12px"><button class="ghost danger" [disabled]="busy" (click)="remove()">Delete contract</button></div>
        }
      </div>
    }

    @if (d; as d) {
      <div class="card">
        <div class="card-h"><div><h3>Signed agreement ({{ d.photos.length }})</h3><p>Photo of each page of the agreement the customer signed{{ d.contract.signedOn ? '. Signed on ' + (d.contract.signedOn | date: 'dd MMM yyyy') + '.' : '. Not marked as signed yet.' }}</p></div></div>
        <photo-grid [photos]="d.photos" [canEdit]="canEdit && d.contract.status !== 'CLOSED'" addLabel="Add pages" emptyText="No pages added yet."
                    [uploader]="uploadPage" [remover]="removePage" (changed)="set($event)" />
      </div>

      <div class="card">
        <div class="card-h"><div><h3>Security deposit</h3><p>Money received, kept against dues or damage, and given back.</p></div>
          @if (canEdit && d.contract.status !== 'CLOSED') { <button (click)="openDeposit()"><app-icon name="plus" [size]="18" /> Add entry</button> }</div>
        <div class="stats" style="margin-bottom:14px">
          <div class="stat blue"><div><small>Required</small><b>&#8377;{{ d.contract.depositRequired | number: '1.0-2' }}</b></div></div>
          <div class="stat green"><div><small>Held now</small><b>&#8377;{{ d.depositHeld | number: '1.0-2' }}</b></div></div>
          @if (short > 0 && beforeDispatch) { <div class="stat amber"><div><small>Still to receive</small><b>&#8377;{{ short | number: '1.0-2' }}</b></div></div> }
        </div>
        @if (d.deposits.length) {
          <div class="scroll"><table>
            <thead><tr><th>Date</th><th>Entry</th><th class="r">Amount</th><th>Mode</th><th>Reference</th><th>Note</th><th>By</th><th></th></tr></thead>
            <tbody>
              @for (e of d.deposits; track e.id) {
                <tr>
                  <td class="nowrap">{{ e.entryDate | date: 'dd MMM yyyy' }}</td>
                  <td><span class="badge" [class.ok]="e.type === 'RECEIVED'" [class.warn]="e.type === 'ADJUSTED'">{{ depLabel(e.type) }}</span></td>
                  <td class="r nowrap"><b>{{ e.type === 'RECEIVED' ? '+' : '−' }} &#8377;{{ e.amount | number: '1.2-2' }}</b></td>
                  <td>{{ e.mode || '-' }}</td><td>{{ e.reference || '-' }}</td><td>{{ e.note || '-' }}</td><td>{{ e.userName || '-' }}</td>
                  <td class="actions">@if (auth.isAdmin() && d.contract.status !== 'CLOSED') { <button class="link danger" (click)="removeDeposit(e.id)">Delete</button> }</td>
                </tr>
              }
            </tbody>
          </table></div>
        } @else { <p class="muted">No deposit entries yet.</p> }
        @if (depositError) { <p class="error">{{ depositError }}</p> }
      </div>

      @if (showReadings) { <readings-card [contractId]="d.contract.id!" [readings]="d.readings" [canAdd]="canEdit && status === 'ON_RENT'" [canDelete]="(canEdit && status === 'ON_RENT') || (auth.isAdmin() && status === 'RETURNED')" (changed)="reload()" /> }
      @if (showFuel) { <fuel-card [contractId]="d.contract.id!" [entries]="d.fuelEntries" [canAdd]="canEdit && status === 'ON_RENT'" (changed)="reload()" /> }
      @if (showBills) { <bills-card [bills]="d.bills" [emptyText]="needsBillingStart ? 'No bills until the billing start is set.' : 'No bills yet. They are prepared from the dispatch on.'" /> }

      @if (showDispatch) { <handover-card [contractId]="d.contract.id!" kind="dispatch" [handover]="d.dispatch" [canEdit]="canEdit && d.contract.status !== 'CLOSED'" (changed)="set($event)" /> }
      @if (showReturn) { <handover-card [contractId]="d.contract.id!" kind="return" [handover]="d.returned" [canEdit]="canEdit && d.contract.status !== 'CLOSED'" (changed)="set($event)" /> }
    }

    @if (dep) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Deposit entry</h3><button class="icon-btn" (click)="dep = null" aria-label="Close"><app-icon name="x" /></button></div>
        <span class="lbl">What happened</span>
        <div class="seg" style="margin-bottom:12px">
          <button type="button" [class.on]="dep.type === 'RECEIVED'" (click)="dep.type = 'RECEIVED'">Received from customer</button>
          <button type="button" [class.on]="dep.type === 'ADJUSTED'" (click)="dep.type = 'ADJUSTED'">Kept against dues / damage</button>
          <button type="button" [class.on]="dep.type === 'REFUNDED'" (click)="dep.type = 'REFUNDED'">Refunded to customer</button>
        </div>
        <div class="grid">
          <label><span>Amount (&#8377;) <span class="req">*</span></span><input type="number" min="0" step="0.01" [(ngModel)]="dep.amount" /></label>
          <label>Date<input type="date" [(ngModel)]="dep.date" [max]="todayStr" /></label>
          @if (dep.type !== 'ADJUSTED') {
            <label>Mode<select [(ngModel)]="dep.mode"><option>Bank transfer</option><option>UPI</option><option>Cheque</option><option>Cash</option></select></label>
            <label>Reference (UTR, cheque number)<input [(ngModel)]="dep.reference" /></label>
          }
          @if (dep.type === 'ADJUSTED' && openInvoices.length) {
            <label class="wide">Set against invoice<select [(ngModel)]="dep.invoiceId" (ngModelChange)="pickInvoice()"><option [ngValue]="null">None: kept for damage or other dues</option>
              @for (b of openInvoices; track b.id) { <option [ngValue]="b.invoice!.id">{{ b.invoice!.refNo }} · {{ period(b.periodFrom, b.periodTo) }} · open &#8377;{{ b.balance | number: '1.2-2' }}</option> }</select>
              <span class="muted small">The amount then counts as paid on that invoice.</span></label>
          }
          <label class="wide">Note<input [(ngModel)]="dep.note" [placeholder]="dep.type === 'ADJUSTED' ? 'What it was kept for' : ''" /></label>
        </div>
        @if (dep.type === 'REFUNDED' && stillOpen.length) {
          <p class="notice"><b>Still open on this contract:</b> {{ stillOpen.join('; ') }}. {{ auth.isAdmin() ? 'As administrator you can refund all the same.' : 'Settle these first; only an administrator can refund while they are open.' }}</p>
        }
        <p class="hint">Held now: &#8377;{{ d?.depositHeld | number: '1.0-2' }}. An entry cannot be edited later; a wrong one is deleted by an administrator and entered again.</p>
        @if (depError) { <p class="error">{{ depError }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="saveDeposit()">Add entry</button><button class="ghost" (click)="dep = null">Cancel</button></div>
      </div></div>
    }

    @if (start) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Billing start</h3><button class="icon-btn" (click)="start = null" aria-label="Close"><app-icon name="x" /></button></div>
        <p>Up to which day was rent for this contract already billed outside the software? Bills made here start the next day, and running hours are counted from the hour meter on that day.</p>
        <div class="grid">
          <label><span>Billed up to <span class="req">*</span></span><input type="date" [(ngModel)]="start.billedUpTo" [max]="todayStr" /></label>
          <label><span>Hour meter on that day <span class="req">*</span></span><input type="number" min="0" step="0.1" inputmode="decimal" [(ngModel)]="start.billedUpToMeter" /></label>
        </div>
        <p class="hint">It can be changed until the first bill of this contract is finalised.</p>
        @if (startError) { <p class="error">{{ startError }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="saveStart()">Save</button><button class="ghost" (click)="start = null">Cancel</button></div>
      </div></div>
    }

    @if (operator) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Correct operator charge</h3><button class="icon-btn" (click)="operator = null" aria-label="Close"><app-icon name="x" /></button></div>
        <p>The operator charge is billed per {{ d?.contract?.rentBasis === 'DAY' ? 'day' : 'month' }}, like the rent. If the figure on this contract meant something else, put it right here before the first bill is finalised.</p>
        <label>Operator charge (&#8377; per {{ d?.contract?.rentBasis === 'DAY' ? 'day' : 'month' }})<input type="number" min="0" step="0.01" [(ngModel)]="operator.value" /></label>
        @if (startError) { <p class="error">{{ startError }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="saveOperator()">Save</button><button class="ghost" (click)="operator = null">Cancel</button></div>
      </div></div>
    }

    @if (swap) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Swap genset</h3><button class="icon-btn" (click)="swap = false" aria-label="Close"><app-icon name="x" /></button></div>
        <p>{{ d?.genset?.code }} goes back to Available and the genset you choose is reserved for this contract.</p>
        <label>New genset<select [(ngModel)]="swapTo"><option [ngValue]="null">Choose a free genset</option>
          @for (g of gensets; track g.id) { <option [ngValue]="g.id">{{ g.code }} · {{ g.kva }} kVA{{ g.make ? ' · ' + g.make : '' }}</option> }</select></label>
        @if (!gensets.length) { <p class="muted">No other genset is free right now.</p> }
        @if (swapError) { <p class="error">{{ swapError }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy || !swapTo" (click)="doSwap()">Swap</button><button class="ghost" (click)="swap = false">Cancel</button></div>
      </div></div>
    }
  `
})
export class RentalDetailComponent implements OnInit {
  private api = inject(Api);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  auth = inject(AuthService);
  badge = rentalBadge; todayStr = today();
  isNew = false; opening = false;
  d: RentalDetail | null = null;
  f: RentalContract | null = null;
  customers: Customer[] = [];
  gensets: Genset[] = [];
  error = ''; formError = ''; actionError = ''; depositError = ''; busy = false; saved = false;
  dep: { type: string; amount: number | null; date: string | null; mode: string; reference: string; note: string; invoiceId: number | null } | null = null;
  start: { billedUpTo: string; billedUpToMeter: number | null } | null = null; startError = '';
  operator: { value: number | null } | null = null;
  period = periodLabel;
  depError = '';
  swap = false; swapTo: number | null = null; swapError = '';

  get canEdit() { return this.auth.can('RENTALS', 'EDIT'); }
  get canDelete() { return this.auth.can('RENTALS', 'DELETE') && ['DRAFT', 'CANCELLED'].includes(this.d?.contract.status || ''); }
  get status() { return this.d?.contract.status || 'DRAFT'; }
  get beforeDispatch() { return this.status === 'DRAFT' || this.status === 'CONFIRMED'; }
  get locked() { return !this.isNew && !this.beforeDispatch; }
  get readOnly() { return this.isNew ? false : !this.canEdit || this.status === 'CLOSED' || this.status === 'CANCELLED'; }
  get showDispatch() { return !!this.d && (!!this.d.dispatch || this.status === 'CONFIRMED'); }
  get showReturn() { return !!this.d && (!!this.d.returned || this.status === 'ON_RENT'); }
  get showReadings() { return !!this.d && ['ON_RENT', 'RETURNED', 'CLOSED'].includes(this.status); }
  get showFuel() { return this.showReadings && this.d!.contract.fuelBy === 'OWNER'; }
  get showBills() { return this.showReadings && this.auth.can('BILLING', 'VIEW'); }
  get needsBillingStart() { const c = this.d?.contract; return !!c && !!c.openingEntry && !c.billedUpTo && ['ON_RENT', 'RETURNED'].includes(this.status); }
  private get noFinalBill() { return !(this.d?.bills || []).some(b => b.status === 'FINAL'); }
  /** Administrator, after dispatch, until the first bill is final. Without the billing right the bills are not sent, so the server decides. */
  get canSetStart() { return this.auth.isAdmin() && ['ON_RENT', 'RETURNED'].includes(this.status) && this.noFinalBill; }
  get canFixOperator() { return this.canSetStart && this.locked; }
  /** Invoices of this contract with something left to pay. */
  get openInvoices(): BillSummary[] { return (this.d?.bills || []).filter(b => !!b.invoice && Number(b.balance || 0) > 0); }
  get stillOpen(): string[] {
    const out: string[] = [];
    for (const b of this.d?.bills || []) {
      if (b.status === 'DRAFT' && Number(b.total) !== 0) out.push('draft bill for ' + periodLabel(b.periodFrom, b.periodTo));
      else if (b.invoice && Number(b.balance || 0) > 0) out.push(`${b.invoice.refNo} with ₹${Number(b.balance).toFixed(2)} outstanding`);
    }
    return out;
  }
  get short() { const c = this.d?.contract; return c ? Math.max(0, Number(c.depositRequired || 0) - Number(this.d?.depositHeld || 0)) : 0; }
  /** Free gensets, plus the one already on this draft even if it is no longer free. */
  get pickable(): Genset[] {
    const mine = this.d?.genset;
    return mine && !this.gensets.some(g => g.id === mine.id) ? [mine, ...this.gensets] : this.gensets;
  }
  can(action: string) { return !!this.d?.actions.includes(action); }
  depLabel(t: string) { return t === 'RECEIVED' ? 'Received' : t === 'ADJUSTED' ? 'Kept' : 'Refunded'; }

  uploadPage = (file: File) => this.api.addRentalPhoto(this.d!.contract.id!, file);
  removePage = (photoId: number) => this.api.deleteRentalPhoto(this.d!.contract.id!, photoId);

  ngOnInit() {
    this.route.paramMap.subscribe(p => {
      const id = p.get('id');
      this.isNew = !id;
      this.opening = this.isNew && !!this.route.snapshot.queryParamMap.get('opening') && this.auth.isAdmin();
      this.d = null; this.error = ''; this.saved = false;
      if (this.isNew) {
        const q = this.route.snapshot.queryParamMap;
        this.f = { ...EMPTY, customerId: Number(q.get('customerId')) || null, enquiryId: Number(q.get('enquiryId')) || null, startDate: this.opening ? null : today() };
        this.api.customers().subscribe({ next: c => { this.customers = c; if (this.f?.customerId) this.pickCustomer(); }, error: () => (this.error = 'You need the right to view customers to create a contract by hand.') });
        this.loadGensets();
      } else {
        this.api.rental(Number(id)).subscribe({ next: d => this.set(d), error: e => (this.error = e.error?.message || 'Could not load the contract') });
      }
    });
  }

  /** Every answer of the server carries the whole contract; the form follows it unless the user is in the middle of typing. */
  set(d: RentalDetail, resetForm = false) {
    const first = !this.d || this.d.contract.id !== d.contract.id || this.d.contract.status !== d.contract.status;
    this.d = d;
    if (first || resetForm) {
      this.f = { ...EMPTY, ...d.contract, siteAddress: d.contract.siteAddress ?? '', siteContact: d.contract.siteContact ?? '', sitePhone: d.contract.sitePhone ?? '', notes: d.contract.notes ?? '' };
      if (d.contract.status === 'DRAFT' && this.canEdit) this.loadGensets();
    }
  }
  /** Readings and diesel fills change the draft bills too, so the whole contract is read again. */
  reload() { if (this.d) this.api.rental(this.d.contract.id!).subscribe({ next: d => this.set(d), error: () => { } }); }

  openStart() {
    const c = this.d!.contract;
    this.startError = '';
    this.start = { billedUpTo: c.billedUpTo || '', billedUpToMeter: c.billedUpToMeter ?? null };
  }
  saveStart() {
    if (!this.d || !this.start) return;
    const meter = (this.start.billedUpToMeter as unknown) === '' || this.start.billedUpToMeter == null ? null : Number(this.start.billedUpToMeter);
    if (!this.start.billedUpTo || meter == null) { this.startError = 'Enter the date and the hour meter on that day.'; return; }
    this.busy = true; this.startError = '';
    this.api.setBillingStart(this.d.contract.id!, this.start.billedUpTo, meter).subscribe({
      next: d => { this.busy = false; this.start = null; this.set(d, true); },
      error: e => { this.busy = false; this.startError = e.error?.message || 'Could not save the billing start'; },
    });
  }
  openOperator() { this.startError = ''; this.operator = { value: this.d!.contract.operatorCharge }; }
  saveOperator() {
    if (!this.d || !this.operator) return;
    const v = (this.operator.value as unknown) === '' || this.operator.value == null ? null : Number(this.operator.value);
    this.busy = true; this.startError = '';
    this.api.setOperatorCharge(this.d.contract.id!, v).subscribe({
      next: d => { this.busy = false; this.operator = null; this.set(d, true); },
      error: e => { this.busy = false; this.startError = e.error?.message || 'Could not save the operator charge'; },
    });
  }
  pickInvoice() {
    const b = this.openInvoices.find(x => x.invoice!.id === this.dep?.invoiceId);
    if (b && this.dep && !this.dep.amount) this.dep.amount = Math.min(Number(b.balance), Number(this.d?.depositHeld || 0)) || null;
  }

  private loadGensets() { this.api.rentalGensets().subscribe({ next: g => (this.gensets = g), error: () => { } }); }

  pickCustomer() {
    const c = this.customers.find(x => x.id === this.f?.customerId);
    if (!c || !this.f) return;
    if (!this.f.siteAddress) this.f.siteAddress = [c.address, c.city].filter(Boolean).join(', ');
    if (!this.f.siteContact) this.f.siteContact = c.contactPerson || '';
    if (!this.f.sitePhone) this.f.sitePhone = c.phone || '';
  }

  private body(): RentalContract {
    const f = this.f!, n = (v: unknown) => (v === '' || v == null ? null : Number(v)), s = (v: string | null) => v || null;
    return { ...f, rentAmount: n(f.rentAmount), hoursIncluded: n(f.hoursIncluded), extraHourRate: n(f.extraHourRate), depositRequired: n(f.depositRequired),
      transportCharge: n(f.transportCharge), operatorCharge: n(f.operatorCharge), openingHourMeter: n(f.openingHourMeter),
      billedUpTo: s(f.billedUpTo ?? null), billedUpToMeter: n(f.billedUpToMeter),
      startDate: s(f.startDate), expectedEndDate: s(f.expectedEndDate), signedOn: s(f.signedOn) };
  }

  save() {
    if (!this.f) return;
    const b = this.body();
    if (!b.customerId) { this.formError = 'Choose the customer.'; return; }
    if (!b.rentAmount || b.rentAmount <= 0) { this.formError = 'Enter the rent amount.'; return; }
    if (this.opening && (!b.gensetId || !b.startDate || b.openingHourMeter == null)) { this.formError = 'Choose the genset and enter the start date and the hour meter when it went out.'; return; }
    if (this.opening && (!b.billedUpTo || b.billedUpToMeter == null)) { this.formError = 'Enter up to which day rent was already billed, and the hour meter on that day.'; return; }
    this.busy = true; this.formError = ''; this.saved = false;
    const done = { error: (e: any) => { this.busy = false; this.formError = e.error?.message || 'Could not save the contract'; } };
    if (this.isNew) {
      (this.opening ? this.api.createOpeningRental(b) : this.api.createRental(b)).subscribe({ next: d => { this.busy = false; this.router.navigate(['/rentals', d.contract.id]); }, ...done });
    } else {
      this.api.updateRental(this.d!.contract.id!, b).subscribe({ next: d => { this.busy = false; this.saved = true; this.set(d, true); }, ...done });
    }
  }

  act(action: 'confirm' | 'cancel' | 'close') {
    if (!this.d) return;
    const c = this.d.contract;
    const ask = action === 'confirm' ? `Confirm ${c.refNo} and reserve ${this.d.genset?.code || 'the genset'}?`
      : action === 'cancel' ? `Cancel ${c.refNo}? A reserved genset becomes available again.` : `Close ${c.refNo}? Nothing can be changed afterwards.`;
    if (action === 'confirm' && !c.gensetId) { this.actionError = 'Choose the genset in the contract terms and save, then confirm.'; return; }
    if (!confirm(ask)) return;
    this.busy = true; this.actionError = ''; this.saved = false;
    this.api.rentalAction(c.id!, action).subscribe({
      next: d => { this.busy = false; this.set(d, true); },
      error: e => { this.busy = false; this.actionError = e.error?.message || 'Could not do that'; },
    });
  }

  remove() {
    if (!this.d || !confirm(`Delete ${this.d.contract.refNo}? This cannot be undone.`)) return;
    this.busy = true;
    this.api.deleteRental(this.d.contract.id!).subscribe({
      next: () => this.router.navigate(['/rentals']),
      error: e => { this.busy = false; this.formError = e.error?.message || 'Could not delete'; },
    });
  }

  openSwap() { this.swap = true; this.swapTo = null; this.swapError = ''; this.loadGensets(); }
  doSwap() {
    if (!this.d || !this.swapTo) return;
    this.busy = true; this.swapError = '';
    this.api.swapRentalGenset(this.d.contract.id!, this.swapTo).subscribe({
      next: d => { this.busy = false; this.swap = false; this.set(d, true); },
      error: e => { this.busy = false; this.swapError = e.error?.message || 'Could not swap'; },
    });
  }

  openDeposit() {
    this.depError = '';
    this.dep = { type: this.beforeDispatch || this.status === 'ON_RENT' ? 'RECEIVED' : 'REFUNDED', amount: this.beforeDispatch && this.short > 0 ? this.short : null, date: today(), mode: 'Bank transfer', reference: '', note: '', invoiceId: null };
  }
  saveDeposit() {
    if (!this.d || !this.dep) return;
    if (!this.dep.amount || Number(this.dep.amount) <= 0) { this.depError = 'Enter the amount.'; return; }
    this.busy = true; this.depError = '';
    const e = { ...this.dep, amount: Number(this.dep.amount), mode: this.dep.type === 'ADJUSTED' ? '' : this.dep.mode, invoiceId: this.dep.type === 'ADJUSTED' ? this.dep.invoiceId : null };
    this.api.addRentalDeposit(this.d.contract.id!, e).subscribe({
      next: d => { this.busy = false; this.dep = null; this.set(d); },
      error: err => { this.busy = false; this.depError = err.error?.message || 'Could not add the entry'; },
    });
  }
  removeDeposit(entryId: number) {
    if (!this.d || !confirm('Delete this deposit entry? Enter it again if it was only wrong.')) return;
    this.depositError = '';
    this.api.deleteRentalDeposit(this.d.contract.id!, entryId).subscribe({ next: d => this.set(d), error: e => (this.depositError = e.error?.message || 'Could not delete the entry') });
  }
}
