import { Component, EventEmitter, Input, OnInit, Output, inject } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Api, InvoiceLedger, PAY_MODES, PaymentIn } from './api';
import { IconComponent } from './icon.component';

function today() { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 10); }

/** Records money received against a tax invoice (with the TDS the customer kept back), or money given back on an invoice in credit. */
@Component({
    selector: 'payment-dialog',
    imports: [FormsModule, DecimalPipe, IconComponent],
    template: `
    <div class="modal-bg"><div class="modal">
      <div class="modal-h"><h3>{{ refund ? 'Record refund' : 'Record payment' }} · {{ refNo }}</h3><button class="icon-btn" (click)="closed.emit()" aria-label="Close"><app-icon name="x" /></button></div>
      <p class="hint">@if (refund) { In credit: <b>&#8377;{{ limit | number: '1.2-2' }}</b>. This is the most that can be given back. }
        @else { Outstanding: <b>&#8377;{{ limit | number: '1.2-2' }}</b>. Amount received and TDS together cannot be more. }</p>
      <div class="grid">
        <label><span>{{ refund ? 'Amount given back' : 'Amount received' }} (&#8377;) <span class="req">*</span></span><input type="number" min="0" step="0.01" inputmode="decimal" [(ngModel)]="f.amount" /></label>
        @if (!refund) { <label>TDS deducted by customer (&#8377;)<input type="number" min="0" step="0.01" inputmode="decimal" [(ngModel)]="f.tdsAmount" /></label> }
        <label>Date<input type="date" [(ngModel)]="f.date" [max]="todayStr" /></label>
        <label>Mode<select [(ngModel)]="f.mode">@for (m of modes; track m) { <option>{{ m }}</option> }</select></label>
        <label>Reference (UTR, cheque number)<input [(ngModel)]="f.reference" maxlength="255" /></label>
        <label class="wide">Note<input [(ngModel)]="f.note" maxlength="600" /></label>
      </div>
      @if (!refund && left !== null) { <p class="hint">Left after this entry: &#8377;{{ left | number: '1.2-2' }}</p> }
      @if (error) { <p class="error">{{ error }}</p> }
      <div style="margin-top:12px"><button [disabled]="busy" (click)="save()">{{ refund ? 'Record refund' : 'Record payment' }}</button><button class="ghost" (click)="closed.emit()">Cancel</button></div>
    </div></div>
  `
})
export class PaymentDialogComponent implements OnInit {
  private api = inject(Api);
  @Input() invoiceId!: number;
  @Input() refNo = '';
  /** The invoice's balance: above zero is owed by the customer, below zero is owed to the customer. */
  @Input() balance = 0;
  @Output() saved = new EventEmitter<InvoiceLedger>();
  @Output() closed = new EventEmitter<void>();
  modes = PAY_MODES; todayStr = today();
  f: PaymentIn = { date: today(), amount: null, tdsAmount: null, mode: 'Bank transfer', reference: '', note: '' };
  error = ''; busy = false;

  get refund() { return this.balance < 0; }
  get limit() { return Math.abs(this.balance); }
  get entered() { return Math.round((Number(this.f.amount || 0) + (this.refund ? 0 : Number(this.f.tdsAmount || 0))) * 100) / 100; }
  get left() { return this.entered > 0 ? Math.round((this.limit - this.entered) * 100) / 100 : null; }

  ngOnInit() { if (!this.refund) this.f.amount = null; else this.f.amount = this.limit; }

  save() {
    const amount = Number(this.f.amount || 0), tds = this.refund ? 0 : Number(this.f.tdsAmount || 0);
    if (amount < 0 || tds < 0) { this.error = 'Amounts cannot be negative.'; return; }
    if (this.entered <= 0) { this.error = this.refund ? 'Enter the amount given back.' : 'Enter the amount received, or the TDS.'; return; }
    if (this.entered > this.limit + 0.001) { this.error = this.refund ? 'That is more than the credit on this invoice.' : 'That is more than what is outstanding on this invoice.'; return; }
    this.busy = true; this.error = '';
    const body: PaymentIn = { ...this.f, amount, tdsAmount: this.refund ? null : tds, date: this.f.date || null };
    (this.refund ? this.api.refundInvoice(this.invoiceId, body) : this.api.payInvoice(this.invoiceId, body)).subscribe({
      next: l => { this.busy = false; this.saved.emit(l); },
      error: e => { this.busy = false; this.error = e.error?.message || 'Could not save the entry'; },
    });
  }
}
