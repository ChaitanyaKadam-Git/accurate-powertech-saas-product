import { Component, EventEmitter, Input, OnChanges, Output, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Api, CustomerStatement } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';

const KIND: Record<string, string> = { INVOICE: 'Invoice', PAYMENT: 'Payment', RENT_CREDIT: 'Rent credit', REFUND: 'Refund' };

/** Statement of account of one customer: invoices, payments, credits and refunds with a running balance. */
@Component({
    selector: 'customer-statement',
    imports: [FormsModule, DatePipe, DecimalPipe, IconComponent],
    template: `
    <div class="card">
      <div class="card-h"><div><h3>Statement of account</h3><p>Tax invoices, payments, TDS, rent credits and refunds. The deposit held is shown apart: it is not part of the balance.</p></div>
        <div>
          @if (s && auth.can('PDF', 'VIEW')) { <button class="ghost" (click)="pdf(true)">View PDF</button> }
          @if (s && auth.can('PDF', 'DOWNLOAD')) { <button class="ghost" (click)="pdf(false)"><app-icon name="download" [size]="18" /> Download</button> }
        </div></div>
      <div class="toolbar">
        <label>From<input type="date" [(ngModel)]="from" (ngModelChange)="load()" /></label>
        <label>To<input type="date" [(ngModel)]="to" (ngModelChange)="load()" /></label>
      </div>
      @if (error) { <p class="error">{{ error }}</p> }
      @if (s; as s) {
        <div class="stats" style="margin-bottom:14px">
          <div class="stat" [class.amber]="s.closing > 0" [class.violet]="s.closing < 0" [class.green]="s.closing === 0"><div><small>{{ s.closing < 0 ? 'In credit (owed to customer)' : 'Balance due' }}</small><b>&#8377;{{ abs(s.closing) | number: '1.2-2' }}</b></div></div>
          <div class="stat blue"><div><small>Deposit held</small><b>&#8377;{{ s.depositHeld | number: '1.2-2' }}</b></div></div>
        </div>
        <div class="scroll"><table>
          <thead><tr><th>Date</th><th>Reference</th><th>Particulars</th><th class="r">Debit</th><th class="r">Credit</th><th class="r">TDS</th><th class="r">Balance</th></tr></thead>
          <tbody>
            <tr><td></td><td></td><td><b>Opening balance</b></td><td></td><td></td><td></td><td class="r nowrap"><b>{{ bal(s.opening) }}</b></td></tr>
            @for (r of s.rows; track $index) {
              <tr>
                <td class="nowrap">{{ r.date | date: 'dd MMM yyyy' }}</td><td class="nowrap">{{ r.ref }}</td>
                <td><span class="badge" [class.ok]="r.kind === 'PAYMENT'" [class.info]="r.kind === 'RENT_CREDIT'" [class.warn]="r.kind === 'REFUND'">{{ kind(r.kind) }}</span> {{ r.description }}</td>
                <td class="r nowrap">{{ r.debit == null ? '' : (r.debit | number: '1.2-2') }}</td>
                <td class="r nowrap">{{ r.credit == null ? '' : (r.credit | number: '1.2-2') }}</td>
                <td class="r nowrap">{{ r.tds == null ? '' : (r.tds | number: '1.2-2') }}</td>
                <td class="r nowrap">{{ bal(r.balance) }}</td>
              </tr>
            }
            <tr><td></td><td></td><td><b>Closing balance</b></td><td></td><td></td><td></td><td class="r nowrap"><b>{{ bal(s.closing) }}</b></td></tr>
          </tbody>
        </table></div>
        @if (!s.rows.length) { <p class="muted">No invoices or payments in this period.</p> }
      }
    </div>
  `
})
export class CustomerStatementComponent implements OnChanges {
  private api = inject(Api);
  auth = inject(AuthService);
  @Input() customerId!: number;
  @Input() customerCode = '';
  /** The balance up to the "to" date, for the page around this card. */
  @Output() loaded = new EventEmitter<CustomerStatement>();
  s: CustomerStatement | null = null;
  from = ''; to = ''; error = '';
  abs = Math.abs;

  kind(k: string) { return KIND[k] || k; }
  bal(v: number) { return (v < 0 ? '' : '') + Math.abs(v).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }) + (v < 0 ? ' Cr' : ''); }
  private params() { const p: Record<string, string> = {}; if (this.from) p['from'] = this.from; if (this.to) p['to'] = this.to; return p; }

  ngOnChanges() { this.from = ''; this.to = ''; this.s = null; this.load(); }
  load() {
    this.error = '';
    this.api.customerStatement(this.customerId, this.params()).subscribe({
      next: s => { this.s = s; if (!this.from) this.from = s.from; if (!this.to) this.to = s.to; this.loaded.emit(s); },
      error: e => (this.error = e.error?.message || 'Could not load the statement'),
    });
  }
  pdf(inline: boolean) { this.api.customerStatementPdf(this.customerId, this.customerCode || String(this.customerId), this.params(), inline); }
}
