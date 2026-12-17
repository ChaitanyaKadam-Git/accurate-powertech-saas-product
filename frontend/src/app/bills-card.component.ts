import { Component, Input } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { BillSummary, payBadge, payLabel, periodLabel } from './api';

/** The rent bills of one contract, oldest first, each with its tax invoice and what is still open on it. */
@Component({
    selector: 'bills-card',
    imports: [DecimalPipe, RouterLink],
    template: `
    <div class="card">
      <div class="card-h"><div><h3>Rent bills ({{ bills.length }})</h3><p>One bill per calendar month, prepared from this contract. A finalised bill becomes a tax invoice.</p></div></div>
      @if (bills.length) {
        <div class="scroll"><table>
          <thead><tr><th>Period</th><th>Status</th><th class="r">Total (incl. GST)</th><th>Tax invoice</th><th></th></tr></thead>
          <tbody>
            @for (b of bills; track b.id) {
              <tr>
                <td class="nowrap"><b>{{ period(b.periodFrom, b.periodTo) }}</b>@if (b.finalBill) { <span class="badge">Final bill</span> }</td>
                <td><span class="badge" [class.ok]="b.status === 'FINAL'" [class.warn]="b.status === 'DRAFT'">{{ b.status === 'FINAL' ? 'Finalised' : 'Draft' }}</span>
                  @if (b.missingReading) { <br /><span class="small" style="color:#b45309">Reading needed</span> }</td>
                <td class="r nowrap">&#8377;{{ b.total | number: '1.2-2' }}</td>
                <td>@if (b.invoice) { {{ b.invoice.refNo }} <span class="badge" [class]="payBadge(b.payStatus)">{{ payLabel(b.payStatus) }}</span>
                    @if (b.balance && b.payStatus !== 'PAID') { <br /><span class="small muted">{{ b.balance > 0 ? 'Open' : 'In credit' }}: &#8377;{{ abs(b.balance) | number: '1.2-2' }}</span> } }
                  @else { {{ b.status === 'FINAL' ? 'Nothing to charge' : '-' }} }</td>
                <td class="actions"><a [routerLink]="['/billing/bills', b.id]">Open</a></td>
              </tr>
            }
          </tbody>
        </table></div>
      } @else { <p class="muted">{{ emptyText }}</p> }
    </div>
  `
})
export class BillsCardComponent {
  @Input() bills: BillSummary[] = [];
  @Input() emptyText = 'No bills yet.';
  period = periodLabel; payBadge = payBadge; payLabel = payLabel; abs = Math.abs;
}
