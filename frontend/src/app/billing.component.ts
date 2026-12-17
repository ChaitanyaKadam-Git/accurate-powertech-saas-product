import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe, NgTemplateOutlet } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Api, BillSummary, BillingTodo, DueRow, Dues, PaymentRow, payEntryLabel, periodLabel } from './api';
import { AuthService } from './auth';
import { PaymentDialogComponent } from './payment-dialog.component';

/** Workspace > Rent billing: what is waiting (draft bills, missing readings), every bill, what customers owe, and payments received. */
@Component({
    imports: [FormsModule, DatePipe, DecimalPipe, NgTemplateOutlet, RouterLink, PaymentDialogComponent],
    template: `
    <div class="page-h">
      <div><h1>Rent billing</h1><p class="muted">Monthly rent bills, tax invoices, payments and dues.</p></div>
      @if (auth.can('BILLING', 'CREATE')) { <button [disabled]="busy" (click)="prepare()" title="Bills are also prepared automatically every morning">Prepare bills</button> }
    </div>
    @if (message) { <p class="ok">{{ message }}</p> }
    @if (error) { <p class="error">{{ error }}</p> }
    <div class="tabs">
      <button [class.on]="tab === 'todo'" (click)="go('todo')">To do @if (todoCount) { <span class="badge warn">{{ todoCount }}</span> }</button>
      <button [class.on]="tab === 'bills'" (click)="go('bills')">All bills</button>
      <button [class.on]="tab === 'dues'" (click)="go('dues')">Dues</button>
      <button [class.on]="tab === 'payments'" (click)="go('payments')">Payments</button>
    </div>

    @if (tab === 'todo' && todo; as t) {
      <div class="card">
        <div class="card-h"><div><h3>Draft bills ({{ t.drafts.length }})</h3><p>Check each bill and finalise it: it then becomes a tax invoice. Bills of one contract are finalised in order.</p></div></div>
        @if (t.drafts.length) { <ng-container *ngTemplateOutlet="billTable; context: { rows: t.drafts }" /> } @else { <p class="muted">No draft bills. Nothing is waiting.</p> }
      </div>
      @if (t.readingsOverdue.length) {
        <div class="card">
          <div class="card-h"><div><h3>No recent meter reading ({{ t.readingsOverdue.length }})</h3><p>Gensets on rent that bill by running hours, without a reading for 35 days or more.</p></div></div>
          <div class="scroll"><table>
            <thead><tr><th>Contract</th><th>Customer</th><th>Genset</th><th>Last reading</th><th class="r">Days</th><th></th></tr></thead>
            <tbody>@for (r of t.readingsOverdue; track r.contractId) {
              <tr><td><b>{{ r.contractRef }}</b></td><td>{{ r.customerName }}</td><td>{{ r.gensetCode || '-' }}</td><td class="nowrap">{{ r.lastReading | date: 'dd MMM yyyy' }}</td><td class="r">{{ r.days }}</td>
                <td class="actions">@if (auth.can('RENTALS', 'VIEW')) { <a [routerLink]="['/rentals', r.contractId]">Open contract</a> }</td></tr>
            }</tbody>
          </table></div>
        </div>
      }
      @if (t.billingStartMissing.length) {
        <div class="card">
          <div class="card-h"><div><h3>Billing start not set ({{ t.billingStartMissing.length }})</h3><p>Rentals entered as already running. No bills are prepared for them until an administrator sets, on the contract, up to which day rent was billed outside the software.</p></div></div>
          <div class="scroll"><table>
            <thead><tr><th>Contract</th><th>Customer</th><th>Genset</th><th></th></tr></thead>
            <tbody>@for (r of t.billingStartMissing; track r.contractId) {
              <tr><td><b>{{ r.contractRef }}</b></td><td>{{ r.customerName }}</td><td>{{ r.gensetCode || '-' }}</td>
                <td class="actions">@if (auth.can('RENTALS', 'VIEW')) { <a [routerLink]="['/rentals', r.contractId]">Open contract</a> }</td></tr>
            }</tbody>
          </table></div>
        </div>
      }
    }

    @if (tab === 'bills') {
      <div class="card">
        <div class="toolbar">
          <label class="grow-field">Search<input [(ngModel)]="billQ" placeholder="Contract, customer, genset or invoice number" /></label>
          <label>Status<select [(ngModel)]="billStatus" (ngModelChange)="loadBills()"><option value="">All</option><option value="DRAFT">Draft</option><option value="FINAL">Finalised</option></select></label>
        </div>
        @if (shownBills.length) { <ng-container *ngTemplateOutlet="billTable; context: { rows: shownBills }" /> } @else { <p class="muted">No bills found.</p> }
      </div>
    }

    <ng-template #billTable let-rows="rows">
      <div class="scroll"><table>
        <thead><tr><th>Contract</th><th>Customer</th><th>Genset</th><th>Period</th><th>Status</th><th class="r">Total (incl. GST)</th><th>Tax invoice</th><th></th></tr></thead>
        <tbody>
          @for (b of $any(rows); track b.id) {
            <tr>
              <td><b>{{ b.contractRef }}</b></td><td>{{ b.customerName }}</td><td>{{ b.gensetCode || '-' }}</td>
              <td class="nowrap">{{ period(b.periodFrom, b.periodTo) }}@if (b.finalBill) { <span class="badge">Final bill</span> }</td>
              <td><span class="badge" [class.ok]="b.status === 'FINAL'" [class.warn]="b.status === 'DRAFT'">{{ b.status === 'FINAL' ? 'Finalised' : 'Draft' }}</span>
                @if (b.missingReading) { <br /><span class="small" style="color:#b45309">Reading needed</span> }</td>
              <td class="r nowrap">&#8377;{{ b.total | number: '1.2-2' }}</td>
              <td>{{ b.invoice?.refNo || '-' }}</td>
              <td class="actions"><a [routerLink]="['/billing/bills', b.id]">Open</a></td>
            </tr>
          }
        </tbody>
      </table></div>
    </ng-template>

    @if (tab === 'dues' && dues; as d) {
      <div class="stats">
        <div class="stat blue"><div><small>Not yet due</small><b>&#8377;{{ d.buckets.notDue | number: '1.0-0' }}</b></div></div>
        <div class="stat amber"><div><small>1 to 30 days overdue</small><b>&#8377;{{ d.buckets.d1_30 | number: '1.0-0' }}</b></div></div>
        <div class="stat amber"><div><small>31 to 60 days</small><b>&#8377;{{ d.buckets.d31_60 | number: '1.0-0' }}</b></div></div>
        <div class="stat red"><div><small>61 to 90 days</small><b>&#8377;{{ d.buckets.d61_90 | number: '1.0-0' }}</b></div></div>
        <div class="stat red"><div><small>Over 90 days</small><b>&#8377;{{ d.buckets.over90 | number: '1.0-0' }}</b></div></div>
        @if (d.credit > 0) { <div class="stat violet"><div><small>Customer credits</small><b>&#8377;{{ d.credit | number: '1.0-0' }}</b></div></div> }
      </div>
      <div class="card">
        <div class="toolbar">
          <label class="grow-field">Search<input [(ngModel)]="dueQ" (ngModelChange)="loadDuesSoon()" placeholder="Invoice number, customer or contract" /></label>
          <label>Customer<select [(ngModel)]="dueCustomer" (ngModelChange)="loadDues()"><option [ngValue]="null">All customers</option>@for (c of dueCustomers; track c.id) { <option [ngValue]="c.id">{{ c.name }}</option> }</select></label>
          <label class="check"><input type="checkbox" [(ngModel)]="overdueOnly" (ngModelChange)="loadDues()" /> Overdue only</label>
        </div>
        @if (d.rows.length) {
          <div class="scroll"><table>
            <thead><tr><th>Invoice</th><th>Customer</th><th>Due</th><th class="r">Total</th><th class="r">Balance</th><th></th></tr></thead>
            <tbody>
              @for (r of d.rows; track r.invoiceId) {
                <tr>
                  <td class="nowrap">@if (r.billId) { <a [routerLink]="['/billing/bills', r.billId]"><b>{{ r.refNo }}</b></a> } @else if (auth.can('QUOTATIONS', 'VIEW')) { <a [routerLink]="['/quote', r.invoiceId]"><b>{{ r.refNo }}</b></a> } @else { <b>{{ r.refNo }}</b> }<br /><span class="small muted">{{ r.rentInvoice ? (r.contractRef || 'Rent') : 'Sale' }}</span></td>
                  <td>@if (r.customerId && auth.can('CUSTOMERS', 'VIEW')) { <a [routerLink]="['/customers', r.customerId]">{{ r.customerName }}</a> } @else { {{ r.customerName || '-' }} }</td>
                  <td class="nowrap">{{ r.dueDate ? (r.dueDate | date: 'dd MMM yyyy') : '-' }}@if (r.daysOverdue > 0) { <br /><span class="badge off" title="Days past the due date">{{ r.daysOverdue }} days late</span> }</td>
                  <td class="r nowrap" [title]="'Invoice dated ' + (r.date | date: 'dd MMM yyyy') + ', settled ' + (r.settled | number: '1.2-2')">{{ r.total | number: '1.2-2' }}</td>
                  <td class="r nowrap" [title]="r.balance < 0 ? 'In credit: owed to the customer' : ''"><b>&#8377;{{ abs(r.balance) | number: '1.2-2' }}</b>@if (r.balance < 0) { <span class="small muted"> Cr</span> }</td>
                  <td class="actions">
                    @if (auth.can('BILLING', 'CREATE')) { <button class="link" (click)="pay = r">{{ r.balance < 0 ? 'Refund' : 'Payment' }}</button> }
                  </td>
                </tr>
              }
            </tbody>
            <tfoot><tr><td colspan="4" class="r"><b>Net balance of the rows shown</b></td><td class="r nowrap"><b>&#8377;{{ d.totalBalance | number: '1.2-2' }}</b></td><td></td></tr></tfoot>
          </table></div>
        } @else { <p class="muted">Nothing is outstanding.</p> }
        @if (d.duesFromDate) { <p class="hint">Tax invoices dated before {{ d.duesFromDate | date: 'dd MMM yyyy' }} are not counted (company setting "Dues counted from").</p> }
      </div>
    }

    @if (tab === 'payments') {
      <div class="card">
        <div class="toolbar">
          <label class="grow-field">Search<input [(ngModel)]="payQ" (ngModelChange)="loadPaymentsSoon()" placeholder="Invoice number, customer, reference or note" /></label>
          <label>From<input type="date" [(ngModel)]="payFrom" (ngModelChange)="loadPayments()" /></label>
          <label>To<input type="date" [(ngModel)]="payTo" (ngModelChange)="loadPayments()" /></label>
        </div>
        @if (payments.length) {
          <div class="scroll"><table>
            <thead><tr><th>Date</th><th>Invoice</th><th>Customer</th><th>Entry</th><th class="r">Amount</th><th class="r">TDS</th><th>Mode / reference</th><th>By</th><th></th></tr></thead>
            <tbody>
              @for (p of payments; track p.id) {
                <tr>
                  <td class="nowrap">{{ p.date | date: 'dd MMM yyyy' }}</td><td class="nowrap"><b>{{ p.invoiceRef }}</b></td><td>{{ p.customerName || '-' }}</td>
                  <td><span class="badge" [class.ok]="p.source === 'MANUAL'" [class.warn]="p.source === 'REFUND'" [class.info]="p.source === 'RENT_CREDIT' || p.source === 'DEPOSIT'">{{ entryLabel(p.source) }}</span></td>
                  <td class="r nowrap"><b>{{ p.source === 'REFUND' ? '−' : '' }}&#8377;{{ p.amount | number: '1.2-2' }}</b></td>
                  <td class="r nowrap">{{ p.tdsAmount ? (p.tdsAmount | number: '1.2-2') : '-' }}</td>
                  <td>{{ modeRef(p) }}@if (p.note) { <br /><span class="small muted">{{ p.note }}</span> }</td><td>{{ p.userName || '-' }}</td>
                  <td class="actions">@if (auth.isAdmin() && p.source !== 'RENT_CREDIT') { <button class="link danger" (click)="removePayment(p)">Delete</button> }</td>
                </tr>
              }
            </tbody>
            <tfoot><tr><td colspan="4" class="r"><b>Received (payments and deposit kept, less refunds)</b></td><td class="r nowrap"><b>&#8377;{{ received | number: '1.2-2' }}</b></td><td class="r nowrap"><b>{{ tdsTotal | number: '1.2-2' }}</b></td><td colspan="3"></td></tr></tfoot>
          </table></div>
        } @else { <p class="muted">No payments found.</p> }
      </div>
    }

    @if (pay; as r) { <payment-dialog [invoiceId]="r.invoiceId" [refNo]="r.refNo" [balance]="r.balance" (saved)="pay = null; loadDues()" (closed)="pay = null" /> }
  `,
    styles: [`label.check { display:flex; gap:8px; align-items:center; }`]
})
export class BillingComponent implements OnInit {
  private api = inject(Api);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  auth = inject(AuthService);
  period = periodLabel; entryLabel = payEntryLabel; abs = Math.abs;
  tab = 'todo';
  todo: BillingTodo | null = null;
  bills: BillSummary[] = []; billQ = ''; billStatus = '';
  dues: Dues | null = null; dueQ = ''; dueCustomer: number | null = null; overdueOnly = false; dueCustomers: { id: number; name: string }[] = [];
  payments: PaymentRow[] = []; payQ = ''; payFrom = ''; payTo = '';
  pay: DueRow | null = null;
  error = ''; message = ''; busy = false;
  private timer: any;

  get todoCount() { const t = this.todo; return t ? t.drafts.length + t.readingsOverdue.length + t.billingStartMissing.length : 0; }
  get shownBills() {
    const q = this.billQ.trim().toLowerCase();
    return !q ? this.bills : this.bills.filter(b => [b.contractRef, b.customerName, b.gensetCode, b.invoice?.refNo].some(v => (v || '').toLowerCase().includes(q)));
  }
  get received() { return this.payments.filter(p => p.source !== 'RENT_CREDIT').reduce((s, p) => s + (p.source === 'REFUND' ? -p.amount : p.amount), 0); }
  get tdsTotal() { return this.payments.reduce((s, p) => s + (p.tdsAmount || 0), 0); }
  modeRef(p: PaymentRow) { return [p.mode, p.reference].filter(Boolean).join(' · ') || '-'; }

  ngOnInit() {
    this.route.queryParamMap.subscribe(q => {
      this.tab = ['todo', 'bills', 'dues', 'payments'].includes(q.get('tab') || '') ? q.get('tab')! : 'todo';
      this.error = '';
      this.load();
    });
  }
  go(tab: string) { this.message = ''; this.router.navigate([], { relativeTo: this.route, queryParams: { tab }, replaceUrl: true }); }
  private fail = (e: any) => (this.error = e.error?.message || 'Could not load');

  load() {
    if (this.tab === 'todo' || !this.todo) this.api.billingTodo().subscribe({ next: t => (this.todo = t), error: this.fail });
    if (this.tab === 'bills') this.loadBills();
    if (this.tab === 'dues') this.loadDues();
    if (this.tab === 'payments') this.loadPayments();
  }
  loadBills() { this.api.bills(this.billStatus ? { status: this.billStatus } : {}).subscribe({ next: b => (this.bills = b), error: this.fail }); }
  loadDues() {
    const p: Record<string, string> = {};
    if (this.dueQ.trim()) p['q'] = this.dueQ.trim();
    if (this.dueCustomer) p['customerId'] = String(this.dueCustomer);
    if (this.overdueOnly) p['overdueOnly'] = 'true';
    this.api.dues(p).subscribe({
      next: d => {
        this.dues = d;
        if (!Object.keys(p).length) {     // the customer filter offers everybody who owes or is owed something
          const seen = new Map<number, string>();
          d.rows.forEach(r => { if (r.customerId) seen.set(r.customerId, r.customerName); });
          this.dueCustomers = [...seen].map(([id, name]) => ({ id, name })).sort((a, b) => a.name.localeCompare(b.name));
        }
      }, error: this.fail,
    });
  }
  loadDuesSoon() { clearTimeout(this.timer); this.timer = setTimeout(() => this.loadDues(), 300); }
  loadPayments() {
    const p: Record<string, string> = {};
    if (this.payQ.trim()) p['q'] = this.payQ.trim();
    if (this.payFrom) p['from'] = this.payFrom;
    if (this.payTo) p['to'] = this.payTo;
    this.api.payments(p).subscribe({ next: r => (this.payments = r), error: this.fail });
  }
  loadPaymentsSoon() { clearTimeout(this.timer); this.timer = setTimeout(() => this.loadPayments(), 300); }

  prepare() {
    this.busy = true; this.message = ''; this.error = '';
    this.api.prepareBills().subscribe({
      next: r => { this.busy = false; this.message = r.created ? `${r.created} new draft bill${r.created === 1 ? '' : 's'} prepared.` : 'Bills are up to date. No new bill was due.'; this.todo = null; this.load(); },
      error: e => { this.busy = false; this.error = e.error?.message || 'Could not prepare the bills'; },
    });
  }
  removePayment(p: PaymentRow) {
    if (!confirm(`Delete this entry on ${p.invoiceRef}?` + (p.source === 'DEPOSIT' ? ' The deposit kept goes back to "held" on the contract.' : ''))) return;
    this.error = '';
    this.api.deletePayment(p.id).subscribe({ next: () => this.loadPayments(), error: e => (this.error = e.error?.message || 'Could not delete the entry') });
  }
}
