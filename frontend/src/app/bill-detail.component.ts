import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Api, BillLine, BillLineIn, BillView, periodLabel } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';
import { InvoicePaymentsComponent } from './invoice-payments.component';

/** One rent bill: how it was worked out, its lines, and the steps draft, finalised (tax invoice), reopened. */
@Component({
    imports: [FormsModule, DatePipe, DecimalPipe, RouterLink, IconComponent, InvoicePaymentsComponent],
    template: `
    <p><a routerLink="/billing">&larr; Rent billing</a>@if (v && auth.can('RENTALS', 'VIEW')) { · <a [routerLink]="['/rentals', v.contractId]">Contract {{ v.contractRef }}</a> }</p>
    @if (error) { <p class="error">{{ error }}</p> }
    @if (v; as v) {
      <div class="page-h">
        <div><h1>Rent bill · {{ period(v.bill.periodFrom, v.bill.periodTo) }}
            <span class="badge" [class.ok]="!draft" [class.warn]="draft">{{ draft ? 'Draft' : 'Finalised' }}</span>@if (v.bill.finalBill) { <span class="badge">Final bill</span> }</h1>
          <p class="muted">{{ v.customerName }} · {{ v.gensetLabel }} · contract {{ v.contractRef }}@if (v.invoice) { · tax invoice <b>{{ v.invoice.refNo }}</b> }</p></div>
        <div>
          @if (v.invoice && auth.can('PDF', 'VIEW')) { <button class="ghost" (click)="api.rentInvoicePdf(v.invoice.id, v.invoice.refNo, true)">View invoice PDF</button> }
          @if (v.invoice && auth.can('PDF', 'DOWNLOAD')) { <button class="ghost" (click)="api.rentInvoicePdf(v.invoice.id, v.invoice.refNo, false)"><app-icon name="download" [size]="18" /> Download</button> }
          @if (canFinalise) { <button [disabled]="busy" (click)="openFinalise()">Finalise</button> }
          @if (canReopen) { <button class="ghost danger" [disabled]="busy" (click)="reopening = true; reason = ''; actionError = ''">Reopen</button> }
        </div>
      </div>
      @if (actionError) { <p class="error">{{ actionError }}</p> }
      @if (v.missingReading) {
        <p class="notice"><b>Reading needed.</b> {{ v.missingReading }}
          @if (auth.can('RENTALS', 'VIEW')) { <a [routerLink]="['/rentals', v.contractId]">Open the contract to add it</a>. }</p>
      }
      @if (draft) { <p class="hint">A draft follows the contract, the readings and the diesel fills until it is finalised. Finalising gives it a tax invoice number.</p> }
      @if (!draft) { <p class="hint">Finalised by {{ v.bill.finalisedBy || '-' }} on {{ v.bill.finalisedAt | date: 'dd MMM yyyy, HH:mm' }}.@if (!v.invoice) { Nothing to charge, so no tax invoice was made. }</p> }
      @if (v.bill.lateReadingReason) { <p class="notice"><b>Worked out with a reading taken after the month-end window.</b> Reason: {{ v.bill.lateReadingReason }}</p> }
      @if (v.bill.creditPreview) {
        <p class="notice"><b>Rent credit for the early return: &#8377;{{ v.bill.creditPreview | number: '1.2-2' }} (incl. GST).</b>
          {{ draft ? 'It is set against the invoices of the months that were billed ahead when this bill is finalised.' : 'It was set against the invoices of the months that were billed ahead.' }} The credit note is issued by accounts.</p>
      }

      @if (v.bill.usageFrom && v.bill.hoursRun !== null) {
        <div class="card">
          <div class="card-h"><div><h3>Running hours</h3><p>{{ period(v.bill.usageFrom, v.bill.usageTo || v.bill.usageFrom) }}</p></div></div>
          <div class="kv">
            <div><small>Hour meter</small><b>{{ v.bill.openingMeter | number: '1.1-1' }} to {{ v.bill.closingMeter | number: '1.1-1' }}</b></div>
            <div><small>Hours run</small><b>{{ v.bill.hoursRun | number: '1.1-1' }} h</b></div>
            <div><small>Included in rent</small><b>{{ v.bill.hoursIncluded | number: '1.1-1' }} h</b></div>
            <div><small>Extra hours</small><b>{{ v.bill.extraHours | number: '1.1-1' }} h</b></div>
          </div>
        </div>
      }

      <div class="card">
        <div class="card-h"><div><h3>Lines</h3><p>Rent, operator, transport, extra hours and diesel come from the contract. Other lines can be added while the bill is a draft.</p></div>
          @if (canLines && !line) { <button (click)="openLine()"><app-icon name="plus" [size]="18" /> Add line</button> }</div>
        <div class="scroll"><table style="min-width:520px">
          <thead><tr><th>Description</th><th class="r">Qty</th><th>Unit</th><th class="r">Rate</th><th class="r">Amount</th><th></th></tr></thead>
          <tbody>
            @for (l of v.lines; track l.id) {
              <tr>
                <td class="w-main" style="white-space:normal">{{ l.description }}</td>
                <td class="r nowrap">{{ l.qty | number: '1.0-3' }}</td><td>{{ l.uom || '-' }}</td>
                <td class="r nowrap">{{ l.rate == null ? '-' : (l.rate | number: '1.2-2') }}</td>
                <td class="r nowrap"><b>{{ l.amount | number: '1.2-2' }}</b></td>
                <td class="actions">@if (canLines && l.kind === 'OTHER') { <button class="link" (click)="openLine(l)">Edit</button><button class="link danger" (click)="removeLine(l)">Remove</button> }</td>
              </tr>
            }
            @if (!v.lines.length) { <tr><td colspan="6" class="muted">Nothing to charge for this period.</td></tr> }
          </tbody>
          <tfoot>
            <tr><td colspan="4" class="r">Subtotal</td><td class="r nowrap">{{ v.bill.subtotal | number: '1.2-2' }}</td><td></td></tr>
            <tr><td colspan="4" class="r">GST {{ v.gstPercent | number: '1.0-2' }}%</td><td class="r nowrap">{{ v.gst | number: '1.2-2' }}</td><td></td></tr>
            <tr><td colspan="4" class="r"><b>Total</b></td><td class="r nowrap"><b>&#8377;{{ v.total | number: '1.2-2' }}</b></td><td></td></tr>
          </tfoot>
        </table></div>
        @if (line) {
          <div class="grid" style="margin-top:14px">
            <label class="wide"><span>Description <span class="req">*</span></span><input [(ngModel)]="line.description" maxlength="255" placeholder="e.g. Cable hire, Damage to canopy, Discount" /></label>
            <label>Quantity<input type="number" step="0.01" [(ngModel)]="line.qty" /></label>
            <label>Unit<input [(ngModel)]="line.uom" maxlength="20" placeholder="nos, day, lot" /></label>
            <label><span>Rate (&#8377;) <span class="req">*</span></span><input type="number" step="0.01" [(ngModel)]="line.rate" /></label>
          </div>
          <p class="hint">A discount is entered as a negative rate.</p>
          @if (lineError) { <p class="error">{{ lineError }}</p> }
          <div style="margin-top:8px"><button [disabled]="busy" (click)="saveLine()">{{ lineId ? 'Save line' : 'Add line' }}</button><button class="ghost" (click)="line = null">Cancel</button></div>
        }
      </div>

      @if (v.invoice; as inv) { <invoice-payments [invoiceId]="inv.id" /> }
    }

    @if (finalising && v) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Finalise this bill?</h3><button class="icon-btn" (click)="finalising = false" aria-label="Close"><app-icon name="x" /></button></div>
        <p>@if (v.bill.subtotal > 0) { A tax invoice for <b>&#8377;{{ v.total | number: '1.2-2' }}</b> is made in the INV series with today's date. } @else { There is nothing to charge, so no tax invoice is made. }
          Afterwards the bill no longer follows the contract; only an administrator can reopen it.</p>
        @if (v.bill.creditPreview) { <p class="notice">A rent credit of &#8377;{{ v.bill.creditPreview | number: '1.2-2' }} is set against the invoices billed ahead.</p> }
        @if (v.missingReading) {
          @if (auth.isAdmin()) {
            <p class="notice">{{ v.missingReading }} As administrator you can finalise with the first reading taken after the window.</p>
            <label><span>Reason for using a later reading <span class="req">*</span></span><input [(ngModel)]="reason" maxlength="600" /></label>
          } @else { <p class="notice">{{ v.missingReading }}</p> }
        }
        @if (actionError) { <p class="error">{{ actionError }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="finalise()">{{ busy ? 'Finalising ...' : 'Finalise' }}</button><button class="ghost" (click)="finalising = false">Cancel</button></div>
      </div></div>
    }
    @if (reopening && v) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Reopen this bill?</h3><button class="icon-btn" (click)="reopening = false" aria-label="Close"><app-icon name="x" /></button></div>
        <p>@if (v.invoice) { Tax invoice <b>{{ v.invoice.refNo }}</b> is withdrawn and its number is not used again. } The bill becomes a draft and follows the contract again.</p>
        <label><span>Reason <span class="req">*</span></span><input [(ngModel)]="reason" maxlength="600" /></label>
        @if (actionError) { <p class="error">{{ actionError }}</p> }
        <div style="margin-top:12px"><button class="danger" [disabled]="busy" (click)="reopen()">Reopen</button><button class="ghost" (click)="reopening = false">Cancel</button></div>
      </div></div>
    }
  `
})
export class BillDetailComponent implements OnInit {
  api = inject(Api);
  private route = inject(ActivatedRoute);
  auth = inject(AuthService);
  period = periodLabel;
  v: BillView | null = null;
  error = ''; actionError = ''; lineError = ''; busy = false;
  finalising = false; reopening = false; reason = '';
  line: BillLineIn | null = null; lineId: number | null = null;

  get draft() { return this.v?.bill.status === 'DRAFT'; }
  private has(a: string) { return !!this.v?.actions.includes(a); }
  get canLines() { return this.has('LINES') && this.auth.can('BILLING', 'CREATE'); }
  get canFinalise() { return this.has('FINALISE') && this.auth.can('BILLING', 'EDIT'); }
  get canReopen() { return this.has('REOPEN') && this.auth.isAdmin(); }

  ngOnInit() {
    this.route.paramMap.subscribe(p => {
      this.v = null; this.error = '';
      this.api.bill(Number(p.get('id'))).subscribe({ next: v => (this.v = v), error: e => (this.error = e.error?.message || 'Could not load the bill') });
    });
  }

  openFinalise() { this.finalising = true; this.reason = ''; this.actionError = ''; }
  finalise() {
    if (!this.v) return;
    if (this.v.missingReading && this.auth.isAdmin() && !this.reason.trim()) { this.actionError = 'Give the reason for using a later reading.'; return; }
    this.busy = true; this.actionError = '';
    this.api.finaliseBill(this.v.bill.id, this.reason.trim() || null).subscribe({
      next: v => { this.busy = false; this.finalising = false; this.v = v; },
      error: e => { this.busy = false; this.actionError = e.error?.message || 'Could not finalise the bill'; },
    });
  }
  reopen() {
    if (!this.v) return;
    if (!this.reason.trim()) { this.actionError = 'Give the reason.'; return; }
    this.busy = true; this.actionError = '';
    this.api.reopenBill(this.v.bill.id, this.reason.trim()).subscribe({
      next: v => { this.busy = false; this.reopening = false; this.v = v; },
      error: e => { this.busy = false; this.actionError = e.error?.message || 'Could not reopen the bill'; },
    });
  }

  openLine(l?: BillLine) {
    this.lineError = ''; this.lineId = l?.id ?? null;
    this.line = l ? { description: l.description, qty: l.qty, uom: l.uom || '', rate: l.rate } : { description: '', qty: 1, uom: '', rate: null };
  }
  saveLine() {
    if (!this.v || !this.line) return;
    const n = (x: unknown) => (x === '' || x == null ? null : Number(x));
    const body: BillLineIn = { description: this.line.description.trim(), qty: n(this.line.qty), uom: this.line.uom.trim(), rate: n(this.line.rate) };
    if (!body.description) { this.lineError = 'Enter the description.'; return; }
    if (body.rate == null) { this.lineError = 'Enter the rate.'; return; }
    this.busy = true; this.lineError = '';
    (this.lineId ? this.api.updateBillLine(this.v.bill.id, this.lineId, body) : this.api.addBillLine(this.v.bill.id, body)).subscribe({
      next: v => { this.busy = false; this.line = null; this.v = v; },
      error: e => { this.busy = false; this.lineError = e.error?.message || 'Could not save the line'; },
    });
  }
  removeLine(l: BillLine) {
    if (!this.v || !confirm(`Remove "${l.description}" from the bill?`)) return;
    this.api.deleteBillLine(this.v.bill.id, l.id).subscribe({ next: v => (this.v = v), error: e => (this.actionError = e.error?.message || 'Could not remove the line') });
  }
}
