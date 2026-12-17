import { Component, EventEmitter, Input, OnChanges, Output, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { Api, InvoiceLedger, InvoicePayment, payBadge, payEntryLabel, payLabel } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';
import { PaymentDialogComponent } from './payment-dialog.component';

/** What has been settled on one tax invoice: the figures, every entry, and the buttons to record a payment or a refund. */
@Component({
    selector: 'invoice-payments',
    imports: [DatePipe, DecimalPipe, IconComponent, PaymentDialogComponent],
    template: `
    <div class="card">
      <div class="card-h"><div><h3>Payments @if (l) { <span class="badge" [class]="payBadge(l.money.status)">{{ payLabel(l.money.status) }}</span> }</h3>
          <p>Money received against {{ l?.refNo || 'this invoice' }}, TDS kept back by the customer, deposit kept and rent credits.</p></div>
        @if (l && canRecord) {
          @if (l.money.balance > 0) { <button (click)="dialog = true"><app-icon name="plus" [size]="18" /> Record payment</button> }
          @if (l.money.balance < 0) { <button (click)="dialog = true"><app-icon name="plus" [size]="18" /> Record refund</button> }
        }</div>
      @if (l; as l) {
        <div class="stats" style="margin-bottom:14px">
          <div class="stat blue"><div><small>Invoice total</small><b>&#8377;{{ l.money.total | number: '1.2-2' }}</b></div></div>
          <div class="stat green"><div><small>Settled</small><b>&#8377;{{ l.money.settled | number: '1.2-2' }}</b></div></div>
          <div class="stat" [class.amber]="l.money.balance > 0" [class.violet]="l.money.balance < 0"><div><small>{{ l.money.balance < 0 ? 'In credit (owed to customer)' : 'Outstanding' }}</small><b>&#8377;{{ abs(l.money.balance) | number: '1.2-2' }}</b></div></div>
          @if (l.dueDate) { <div class="stat"><div><small>Due date</small><b>{{ l.dueDate | date: 'dd MMM yyyy' }}</b>@if (l.money.daysOverdue > 0) { <span class="badge off">{{ l.money.daysOverdue }} days overdue</span> }</div></div> }
        </div>
        @if (l.payments.length) {
          <div class="scroll"><table>
            <thead><tr><th>Date</th><th>Entry</th><th class="r">Amount</th><th class="r">TDS</th><th>Mode / reference</th><th>Note</th><th>By</th><th></th></tr></thead>
            <tbody>
              @for (p of l.payments; track p.id) {
                <tr>
                  <td class="nowrap">{{ p.payDate | date: 'dd MMM yyyy' }}</td>
                  <td><span class="badge" [class.ok]="p.source === 'MANUAL'" [class.warn]="p.source === 'REFUND'" [class.info]="p.source === 'RENT_CREDIT' || p.source === 'DEPOSIT'">{{ entryLabel(p.source) }}</span></td>
                  <td class="r nowrap"><b>{{ p.source === 'REFUND' ? '−' : '' }}&#8377;{{ p.amount | number: '1.2-2' }}</b></td>
                  <td class="r nowrap">{{ p.tdsAmount ? '₹' + (p.tdsAmount | number: '1.2-2') : '-' }}</td>
                  <td>{{ modeRef(p) }}</td><td>{{ p.note || '-' }}</td><td>{{ p.userName || '-' }}</td>
                  <td class="actions">@if (auth.isAdmin() && p.source !== 'RENT_CREDIT') { <button class="link danger" (click)="remove(p)">Delete</button> }</td>
                </tr>
              }
            </tbody>
          </table></div>
        } @else { <p class="muted">Nothing recorded against this invoice yet.</p> }
      }
      @if (error) { <p class="error">{{ error }}</p> }
    </div>
    @if (dialog && l) { <payment-dialog [invoiceId]="l.invoiceId" [refNo]="l.refNo" [balance]="l.money.balance" (saved)="set($event); dialog = false" (closed)="dialog = false" /> }
  `
})
export class InvoicePaymentsComponent implements OnChanges {
  private api = inject(Api);
  auth = inject(AuthService);
  @Input() invoiceId!: number;
  /** Emitted after every change, so a page around this card can refresh its own figures. */
  @Output() changed = new EventEmitter<InvoiceLedger>();
  l: InvoiceLedger | null = null;
  dialog = false; error = '';
  payBadge = payBadge; payLabel = payLabel; entryLabel = payEntryLabel; abs = Math.abs;

  get canRecord() { return this.auth.can('BILLING', 'CREATE'); }
  modeRef(p: InvoicePayment) { return [p.mode, p.reference].filter(Boolean).join(' · ') || '-'; }

  ngOnChanges() { this.load(); }
  load() { this.api.invoiceLedger(this.invoiceId).subscribe({ next: l => (this.l = l), error: e => (this.error = e.error?.message || 'Could not load the payments') }); }
  set(l: InvoiceLedger) { this.l = l; this.error = ''; this.changed.emit(l); }

  remove(p: InvoicePayment) {
    const what = p.source === 'DEPOSIT' ? 'Delete this entry? The deposit kept against the invoice goes back to "held" on the contract.' : 'Delete this entry? Enter it again if it was only wrong.';
    if (!confirm(what)) return;
    this.error = '';
    this.api.deletePayment(p.id).subscribe({
      next: () => this.api.invoiceLedger(this.invoiceId).subscribe(l => this.set(l)),
      error: e => (this.error = e.error?.message || 'Could not delete the entry'),
    });
  }
}
