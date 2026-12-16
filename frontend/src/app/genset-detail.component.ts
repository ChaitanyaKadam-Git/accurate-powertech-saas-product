import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Api, GENSET_STATUSES, GensetDetail } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';

/** One genset: its details, where it is now, and the rental contracts it has served. */
@Component({
    imports: [DecimalPipe, DatePipe, IconComponent, RouterLink],
    template: `
    <p><a routerLink="/fleet">&larr; Genset fleet</a></p>
    @if (error) { <p class="error">{{ error }}</p> }
    @if (d; as d) {
      <div class="page-h">
        <div><h1>{{ d.genset.code }} <span class="badge" [class]="badge(d.genset.status)">{{ d.genset.statusLabel }}</span>@if (!d.genset.active) { <span class="badge off">Inactive</span> }</h1>
          <p class="muted">{{ d.genset.kva | number: '1.0-1' }} kVA{{ d.genset.make ? ' · ' + d.genset.make : '' }}{{ d.genset.model ? ' ' + d.genset.model : '' }}</p></div>
      </div>

      <div class="card">
        <div class="card-h"><div><h3>Details</h3></div></div>
        <div class="kv">
          <div><small>Serial number</small><b>{{ d.genset.serialNo || '-' }}</b></div>
          <div><small>Phase</small><b>{{ d.genset.phase === 'SINGLE' ? 'Single phase' : 'Three phase' }}</b></div>
          <div><small>Tank</small><b>{{ d.genset.tankLitres == null ? '-' : (d.genset.tankLitres | number: '1.0-0') + ' litres' }}</b></div>
          <div><small>Year</small><b>{{ d.genset.yearOfManufacture || '-' }}</b></div>
          <div><small>Hour meter</small><b>{{ d.genset.hourMeter == null ? '-' : (d.genset.hourMeter | number: '1.0-1') + ' h' }}</b></div>
          <div><small>Location</small><b>{{ d.genset.location || '-' }}</b></div>
        </div>
        @if (d.genset.notes) { <p style="white-space:pre-line; margin-top:12px">{{ d.genset.notes }}</p> }
      </div>

      <div class="card">
        <div class="card-h"><div><h3>Status</h3>
          <p>@if (manual(d.genset.status)) { Set by hand when the genset goes to the workshop, breaks down or is ready again. }
             @else { Held by a rental contract. It changes when that contract is dispatched, returned or cancelled. }</p></div></div>
        @if (manual(d.genset.status) && auth.can('FLEET', 'EDIT')) {
          <div class="seg">
            @for (s of manualStatuses; track s.key) { <button type="button" [class.on]="d.genset.status === s.key" [disabled]="busy" (click)="setStatus(s.key)">{{ s.label }}</button> }
          </div>
        }
        @if (d.currentContract; as c) {
          <p style="margin-top:12px">On contract <a [routerLink]="['/rentals', c.id]"><b>{{ c.refNo }}</b></a> for {{ c.customerName }}
            <span class="badge">{{ c.statusLabel }}</span>@if (c.startDate) { , from {{ c.startDate | date: 'dd MMM yyyy' }} }@if (c.expectedEndDate) { to {{ c.expectedEndDate | date: 'dd MMM yyyy' }} }</p>
        }
        @if (statusError) { <p class="error">{{ statusError }}</p> }
      </div>

      @if (auth.can('RENTALS', 'VIEW')) {
        <div class="card">
          <div class="card-h"><div><h3>Rental history</h3><p>Earlier contracts this genset served.</p></div></div>
          <div class="scroll"><table>
            <thead><tr><th>Contract</th><th>Customer</th><th>From</th><th>To</th><th>Status</th><th></th></tr></thead>
            <tbody>
              @for (c of d.pastContracts; track c.id) {
                <tr>
                  <td><b>{{ c.refNo }}</b></td>
                  <td>{{ c.customerName }}</td>
                  <td>{{ c.startDate ? (c.startDate | date: 'dd MMM yyyy') : '-' }}</td>
                  <td>{{ c.expectedEndDate ? (c.expectedEndDate | date: 'dd MMM yyyy') : '-' }}</td>
                  <td><span class="badge">{{ c.statusLabel }}</span></td>
                  <td class="actions stack-actions"><a [routerLink]="['/rentals', c.id]">Open</a></td>
                </tr>
              }
            </tbody>
          </table></div>
          @if (!d.pastContracts.length) { <p class="muted">No earlier contracts.</p> }
        </div>
      }
    }
  `
})
export class GensetDetailComponent implements OnInit {
  private api = inject(Api);
  private route = inject(ActivatedRoute);
  auth = inject(AuthService);
  d: GensetDetail | null = null;
  error = ''; statusError = ''; busy = false;
  manualStatuses = GENSET_STATUSES.filter(s => s.manual);

  manual(status?: string) { return this.manualStatuses.some(s => s.key === status); }
  badge(status?: string) { return status === 'AVAILABLE' ? 'ok' : status === 'BREAKDOWN' ? 'off' : status === 'IN_SERVICE' ? 'warn' : 'info'; }

  ngOnInit() { this.load(); }
  load() {
    this.api.genset(Number(this.route.snapshot.paramMap.get('id'))).subscribe({
      next: d => (this.d = d),
      error: e => (this.error = e.error?.message || 'Could not load the genset'),
    });
  }

  setStatus(status: string) {
    if (!this.d || this.d.genset.status === status) return;
    this.busy = true; this.statusError = '';
    this.api.setGensetStatus(this.d.genset.id!, status).subscribe({
      next: () => { this.busy = false; this.load(); },
      error: e => { this.busy = false; this.statusError = e.error?.message || 'Could not change the status'; },
    });
  }
}
