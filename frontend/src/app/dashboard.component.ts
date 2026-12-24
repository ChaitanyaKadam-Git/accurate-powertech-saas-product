import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { Api, BillingTiles, EnquiryStats, STAGES, Summary, approvalBadge, approvalLabel, isUnapproved } from './api';
import { AuthService } from './auth';
import { BrandService } from './brand';
import { IconComponent } from './icon.component';

@Component({
    imports: [RouterLink, DecimalPipe, DatePipe, IconComponent],
    template: `
    <div class="hero card">
      <div>
        <h1>{{ greeting }}, {{ (auth.userName() || brand.name()).split(' ')[0] }}</h1>
        <p class="muted">Turn a client enquiry into a finished proposal PDF.</p>
        <span class="chip"><app-icon name="calendar" [size]="16" /> {{ today | date: 'EEEE, d MMM y' }}</span>
      </div>
      @if (auth.can('QUOTATIONS', 'CREATE')) { <a class="btn big" routerLink="/quote/new"><app-icon name="plus" [size]="18" /> New statement</a> }
    </div>
    @if (waiting.length) {
      <div class="card">
        <div class="card-h"><div><h3>Quotations waiting for approval ({{ waiting.length }})</h3><p>Check each one, then approve it or send it back.</p></div></div>
        <div class="scroll"><table>
          <thead><tr><th>Ref</th><th>Client</th><th>Submitted by</th><th>Submitted</th><th class="r">Total (incl. GST)</th><th></th></tr></thead>
          <tbody>
            @for (r of waiting; track r.id) {
              <tr>
                <td><a [routerLink]="['/quote', r.id]">{{ r.refNo }}</a></td><td><b>{{ r.clientName }}</b></td><td>{{ r.submittedByName }}</td>
                <td>{{ r.submittedAt | date: 'dd MMM, h:mm a' }}</td><td class="r"><b>&#8377;{{ r.total | number: '1.2-2' }}</b></td>
                <td class="actions"><a class="btn ghost" [routerLink]="['/quote', r.id]">Review</a></td>
              </tr>
            }
          </tbody>
        </table></div>
      </div>
    }
    @if (sentBack.length) {
      <div class="card">
        <div class="card-h"><div><h3>Quotations sent back ({{ sentBack.length }})</h3><p>Open each one to see the reason, correct it and send it for approval again.</p></div></div>
        @for (r of sentBack; track r.id) {
          <div class="list-row"><a [routerLink]="['/quote', r.id]"><b>{{ r.refNo }}</b> {{ r.clientName }}</a><span class="badge off">Sent back</span></div>
        }
      </div>
    }
    @if (flow) {
      <div class="card">
        <div class="card-h"><div><h3>Customer flow</h3><p>Open enquiries by stage and follow-ups that are due.</p></div><a routerLink="/enquiries">Open enquiries</a></div>
        <div class="flowbar">
          @for (s of stages; track s.key) { <a routerLink="/enquiries" class="flowstep" [class.lost]="s.key === 'LOST'"><b>{{ flow.byStage[s.key] || 0 }}</b><small>{{ s.label }}</small></a> }
        </div>
        @if (flow.followUps.length) {
          <h4 style="margin:16px 0 6px">Follow-ups due ({{ flow.followUps.length }})</h4>
          @for (e of flow.followUps.slice(0, 6); track e.id) {
            <div class="list-row">
              <a [routerLink]="['/enquiries', e.id]"><b>{{ e.refNo }}</b> {{ e.customerName }}</a><span class="small">{{ e.title }}</span>
              <span class="badge off">{{ e.nextFollowUp | date: 'dd MMM' }}</span>
            </div>
          }
        } @else { <p class="muted" style="margin-top:12px">No follow-ups due.</p> }
      </div>
    }
    @if (billing; as b) {
      <div class="stats" style="margin-bottom:14px">
        <a class="stat amber" routerLink="/billing" [queryParams]="{ tab: 'todo' }"><span class="ic"><app-icon name="file" /></span><div><small>Rent bills to finalise</small><b>{{ b.draftBills }}</b></div></a>
        <a class="stat red" routerLink="/billing" [queryParams]="{ tab: 'dues' }"><span class="ic"><app-icon name="cash" /></span><div><small>Overdue from customers</small><b>&#8377;{{ b.overdueAmount | number: '1.0-0' }}</b></div></a>
        <a class="stat blue" routerLink="/billing" [queryParams]="{ tab: 'todo' }"><span class="ic"><app-icon name="calendar" /></span><div><small>Gensets without a recent reading</small><b>{{ b.readingsOverdue }}</b></div></a>
      </div>
    }
    @if (!auth.can('QUOTATIONS', 'VIEW') && (billing || auth.can('RENTALS', 'VIEW'))) {
    } @else if (!auth.can('QUOTATIONS', 'VIEW')) {
      <div class="card"><h3>Welcome, {{ auth.userName() }}</h3><p class="muted">Your account does not have access to quotations yet. Ask your administrator to grant the rights you need.</p></div>
    } @else {

    <div class="stats">
      <div class="stat blue"><span class="ic"><app-icon name="file" /></span><div><small>Total statements</small><b>{{ rows.length }}</b></div></div>
      <div class="stat violet"><span class="ic"><app-icon name="calendar" /></span><div><small>This month</small><b>{{ thisMonth }}</b></div></div>
      <div class="stat green"><span class="ic"><app-icon name="cash" /></span><div><small>Total value (incl. GST)</small><b>&#8377;{{ total | number: '1.0-0' }}</b></div></div>
      <div class="stat amber"><span class="ic"><app-icon name="trend" /></span><div><small>Average statement</small><b>&#8377;{{ avg | number: '1.0-0' }}</b></div></div>
    </div>

    <div class="card">
      <div class="card-h">
        <div><h3>Recent statements</h3><p>Your latest proposals.</p></div>
        <a routerLink="/statements">View all</a>
      </div>
      @if (recent.length === 0) { <p class="muted">No statements yet. Click "New statement" to create your first one.</p> }
      @else {
        <div class="scroll"><table>
          <thead><tr><th>Ref</th><th>Client</th><th>Location</th><th>Date</th><th>Status</th><th class="r">Total</th><th></th></tr></thead>
          <tbody>
            @for (r of recent; track r.id) {
              <tr>
                <td>{{ r.refNo }}</td><td>{{ r.clientName }}</td><td>{{ r.projectLocation }}</td>
                <td>{{ r.quoteDate | date: 'dd MMM yyyy' }}</td><td>@if (approvalLabel(r); as a) { <span class="badge" [class]="approvalBadge(r)">{{ a }}</span> } @else { - }</td><td class="r">&#8377;{{ r.total | number: '1.2-2' }}</td>
                <td class="actions"><a [routerLink]="['/quote', r.id]">Edit</a>@if (auth.can('PDF', 'DOWNLOAD') && !isUnapproved(r)) { <button class="link" (click)="api.download(r.id, r.refNo)">PDF</button> }</td>
              </tr>
            }
          </tbody>
        </table></div>
      }
    </div>
    }
  `
})
export class DashboardComponent implements OnInit {
  api = inject(Api);
  auth = inject(AuthService);
  brand = inject(BrandService);
  rows: Summary[] = [];
  flow: EnquiryStats | null = null;
  billing: BillingTiles | null = null;
  stages = STAGES;
  approvalLabel = approvalLabel; approvalBadge = approvalBadge; isUnapproved = isUnapproved;
  today = new Date();

  ngOnInit() {
    if (this.auth.can('QUOTATIONS', 'VIEW')) this.api.list().subscribe(r => (this.rows = r));
    if (this.auth.can('BILLING', 'VIEW')) this.api.billingTiles().subscribe({ next: b => (this.billing = b), error: () => (this.billing = null) });
    if (this.auth.can('ENQUIRIES', 'VIEW')) this.api.enquiryStats().subscribe({ next: s => (this.flow = s), error: () => (this.flow = null) });
  }

  get greeting() { const h = new Date().getHours(); return h < 12 ? 'Good morning' : h < 17 ? 'Good afternoon' : 'Good evening'; }
  get total() { return this.rows.reduce((s, r) => s + (r.total || 0), 0); }
  get avg() { return this.rows.length ? this.total / this.rows.length : 0; }
  get thisMonth() { const d = new Date(), m = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`; return this.rows.filter(r => (r.quoteDate || '').startsWith(m)).length; }
  /** For people who may approve. The others see what came back to them. */
  get waiting() { return this.auth.can('QUOTATIONS', 'APPROVE') ? this.rows.filter(r => r.approvalStatus === 'PENDING') : []; }
  get sentBack() { return this.auth.can('QUOTATIONS', 'EDIT') && !this.auth.can('QUOTATIONS', 'APPROVE') ? this.rows.filter(r => r.approvalStatus === 'SENT_BACK') : []; }
  get recent() { return this.rows.slice(0, 6); }
}
