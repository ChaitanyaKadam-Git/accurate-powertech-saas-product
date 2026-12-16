import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Api, RENTAL_STATUSES, RentalRow, rentalBadge } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';

/** Workspace > Rental contracts: every genset given on rent, from draft to closed. */
@Component({
    imports: [FormsModule, DecimalPipe, DatePipe, IconComponent, RouterLink],
    template: `
    <div class="page-h">
      <div><h1>Rental contracts</h1><p class="muted">One contract per genset on rent: terms, deposit, dispatch and return.</p></div>
      <div>
        @if (auth.isAdmin()) { <a class="btn ghost" routerLink="/rentals/new" [queryParams]="{ opening: 1 }" title="For gensets that were on rent before you started using this software">Already on rent</a> }
        @if (auth.can('RENTALS', 'CREATE')) { <a class="btn" routerLink="/rentals/new"><app-icon name="plus" [size]="18" /> New contract</a> }
      </div>
    </div>

    <div class="card">
      <div class="seg" style="margin-bottom:14px">
        <button type="button" [class.on]="statusF === ''" (click)="statusF = ''">All ({{ rows.length }})</button>
        @for (s of statuses; track s.key) { <button type="button" [class.on]="statusF === s.key" (click)="statusF = s.key">{{ s.label }} ({{ count(s.key) }})</button> }
      </div>
      <div class="toolbar">
        <label class="grow-field">Search<input placeholder="Contract number, customer, genset code" [(ngModel)]="q" /></label>
      </div>
      @if (error) { <p class="error">{{ error }}</p> }
      <div class="scroll"><table>
        <thead><tr><th>Contract</th><th>Customer</th><th>Genset</th><th>From</th><th>Expected back</th><th class="r">Rent</th><th class="r">Deposit held</th><th>Status</th><th></th></tr></thead>
        <tbody>
          @for (r of shown; track r.id) {
            <tr>
              <td><a class="code" [routerLink]="['/rentals', r.id]">{{ r.refNo }}</a></td>
              <td>{{ r.customerName }}</td>
              <td>@if (r.gensetCode) { <b>{{ r.gensetCode }}</b> <span class="muted small">{{ r.kva | number: '1.0-1' }} kVA</span> } @else { <span class="muted">Not chosen</span> }</td>
              <td class="nowrap">{{ r.startDate ? (r.startDate | date: 'dd MMM yyyy') : '-' }}</td>
              <td class="nowrap">{{ r.expectedEndDate ? (r.expectedEndDate | date: 'dd MMM yyyy') : '-' }}@if (overdue(r)) { <br /><span class="badge off">Due back</span> }</td>
              <td class="r nowrap">&#8377;{{ r.rentAmount | number: '1.0-2' }} <span class="muted small">/ {{ r.rentBasis === 'DAY' ? 'day' : 'month' }}</span></td>
              <td class="r nowrap">&#8377;{{ r.depositHeld | number: '1.0-2' }}@if (r.depositRequired) { <br /><span class="muted small">of &#8377;{{ r.depositRequired | number: '1.0-2' }}</span> }</td>
              <td><span class="badge" [class]="badge(r.status)">{{ r.statusLabel }}</span></td>
              <td class="actions stack-actions"><a [routerLink]="['/rentals', r.id]">Open</a></td>
            </tr>
          }
        </tbody>
      </table></div>
      @if (loaded && shown.length === 0) { <p class="muted">{{ rows.length ? 'No contracts match.' : 'No rental contracts yet. Create one here, or from a rental quotation.' }}</p> }
      @if (rows.length) { <p class="hint">{{ shown.length }} of {{ rows.length }} contract(s)</p> }
    </div>
  `
})
export class RentalsComponent implements OnInit {
  private api = inject(Api);
  auth = inject(AuthService);
  statuses = RENTAL_STATUSES; badge = rentalBadge;
  rows: RentalRow[] = [];
  q = ''; statusF = ''; error = ''; loaded = false;
  private today = new Date().toISOString().slice(0, 10);

  get shown() {
    const q = this.q.trim().toLowerCase();
    return this.rows.filter(r => (!this.statusF || r.status === this.statusF) &&
      (!q || [r.refNo, r.customerName, r.gensetCode].some(v => (v || '').toLowerCase().includes(q))));
  }
  count(status: string) { return this.rows.filter(r => r.status === status).length; }
  overdue(r: RentalRow) { return r.status === 'ON_RENT' && !!r.expectedEndDate && r.expectedEndDate < this.today; }

  ngOnInit() {
    this.api.rentals().subscribe({
      next: r => { this.rows = r; this.loaded = true; },
      error: e => { this.loaded = true; this.error = e.error?.message || 'Could not load rental contracts'; },
    });
  }
}
