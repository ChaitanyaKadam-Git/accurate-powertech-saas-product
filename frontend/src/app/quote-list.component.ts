import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { Api, LINES, Summary, VISIBLE_DOC_TYPES, approvalBadge, approvalLabel, docTypeOf, isUnapproved, lineOf, payBadge, payLabel } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';

@Component({
    imports: [RouterLink, DecimalPipe, DatePipe, FormsModule, IconComponent],
    template: `
    <div class="page-h">
      <div><h1>Statements</h1><p class="muted">Create, duplicate and download quotations.</p></div>
      @if (auth.can('QUOTATIONS', 'CREATE')) { <a class="btn" routerLink="/quote/new"><app-icon name="plus" [size]="18" /> New statement</a> }
    </div>
    <div class="card">
      <div class="toolbar">
        <label class="grow-field">Search<input placeholder="Client, customer code, reference or location" [(ngModel)]="query" /></label>
        <label [hidden]="types.length < 2">Type<select [(ngModel)]="typeF"><option value="">All types</option>@for (t of types; track t.key) { <option [value]="t.key">{{ t.label }}</option> }</select></label>
        <label>Business line<select [(ngModel)]="lineF"><option value="">All lines</option>@for (l of lines; track l.key) { <option [value]="l.key">{{ l.label }}</option> }</select></label>
      </div>
      @if (shown.length === 0) { <p class="muted">No statements found.</p> }
      @else {
        <div class="scroll">
          <table>
            <thead><tr><th>Ref</th>@if (types.length > 1) { <th>Type</th> }<th>Line</th><th>Status</th><th>Date</th><th>Client</th><th>Customer code</th><th>Location</th><th class="r">Total (incl. GST)</th>@if (auth.isAdmin() || showOwner) { <th>Created by</th> }<th>Actions</th></tr></thead>
            <tbody>
              @for (r of shown; track r.id) {
                <tr>
                  <td><a [routerLink]="['/quote', r.id]">{{ r.refNo }}</a></td>
                  @if (types.length > 1) { <td><span class="badge" [class.ok]="r.docType === 'INVOICE'" [class.warn]="r.docType === 'PROFORMA'">{{ typeOf(r.docType).label }}</span></td> }
                  <td><span class="badge">{{ lineOf(r.businessLine).label }}</span>@if (r.rental) { <span class="badge info">Rental</span> }@if (r.rentalBillId) { <span class="badge info">Rent</span> }@if (r.payStatus) { <span class="badge" [class]="payBadge(r.payStatus)">{{ payLabel(r.payStatus) }}</span> }</td>
                  <td>@if (approvalLabel(r); as a) { <span class="badge" [class]="approvalBadge(r)">{{ a }}</span> } @else { - }</td>
                  <td>{{ r.quoteDate | date: 'dd MMM yyyy' }}</td>
                  <td><b>{{ r.clientName || '-' }}</b></td>
                  <td>@if (r.customerCode) { <a class="code" [routerLink]="['/customers', r.customerId]">{{ r.customerCode }}</a> } @else { - }</td>
                  <td>{{ r.projectLocation || '-' }}</td>
                  <td class="r"><b>&#8377;{{ r.total | number: '1.2-2' }}</b></td>
                  @if (auth.isAdmin() || showOwner) { <td>{{ r.createdBy || '-' }}</td> }
                  <td class="actions">
                    <a [routerLink]="['/quote', r.id]">{{ auth.can('QUOTATIONS', 'EDIT') && !r.rentalBillId ? 'Edit' : 'Open' }}</a>
                    @if (r.rentalBillId && auth.can('BILLING', 'VIEW')) { <a [routerLink]="['/billing/bills', r.rentalBillId]">Rent bill</a> }
                    @if (auth.can('PDF', 'VIEW')) { <button class="link" (click)="api.preview(r.id)">Preview</button> }
                    @if (auth.can('PDF', 'DOWNLOAD') && !isUnapproved(r)) { <button class="link" (click)="api.download(r.id, r.refNo)">PDF</button> }
                    @if (auth.can('QUOTATIONS', 'CREATE') && !r.rentalBillId) { <button class="link" (click)="copy(r.id)">Duplicate</button> }
                    @if (auth.can('QUOTATIONS', 'DELETE') && !r.rentalBillId) { <button class="link danger" (click)="del(r.id)">Delete</button> }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      }
    </div>
  `
})
export class QuoteListComponent implements OnInit {
  api = inject(Api);
  auth = inject(AuthService);
  private router = inject(Router);
  rows: Summary[] = [];
  query = '';
  lineF = '';
  typeF = '';
  types = VISIBLE_DOC_TYPES;
  typeOf = docTypeOf;
  lines = LINES;
  approvalLabel = approvalLabel; approvalBadge = approvalBadge; isUnapproved = isUnapproved;
  lineOf = lineOf; payBadge = payBadge; payLabel = payLabel;
  get showOwner() { return this.rows.some(r => !!r.createdBy); }

  ngOnInit() { this.load(); }
  load() { this.api.list().subscribe(r => (this.rows = r)); }

  get shown() {
    const q = this.query.trim().toLowerCase();
    return this.rows.filter(r => (!this.typeF || (r.docType || 'QUOTATION') === this.typeF) && (!this.lineF || (r.businessLine || 'SOLAR') === this.lineF)
      && (!q || [r.refNo, r.customerCode, r.clientName, r.projectLocation].some(v => (v || '').toLowerCase().includes(q))));
  }

  copy(id: number) { this.api.clone(id).subscribe({ next: q => this.router.navigate(['/quote', q.id]), error: e => alert(e.error?.message || 'Could not duplicate the statement') }); }
  del(id: number) {
    if (confirm('Delete this statement? This cannot be undone.')) this.api.remove(id).subscribe({ next: () => this.load(), error: e => alert(e.error?.message || 'Could not delete the statement') });
  }
}
