import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Api, GENSET_STATUSES, Genset, GensetImportReport } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';

const EMPTY: Genset = { code: '', serialNo: '', make: '', model: '', kva: null, phase: 'THREE', tankLitres: null, yearOfManufacture: null, location: '', notes: '', active: true };

/** Masters > Genset fleet: every genset the company owns, and where each one is right now. */
@Component({
    imports: [FormsModule, DecimalPipe, DatePipe, IconComponent, RouterLink],
    template: `
    <div class="page-h">
      <div><h1>Genset fleet</h1><p class="muted">Every genset you own, and whether it is free, reserved, on rent or in the workshop.</p></div>
      @if (auth.can('FLEET', 'CREATE')) {
        <div>
          <button class="ghost" (click)="openImport()"><app-icon name="upload" [size]="18" /> Import Excel</button>
          <button (click)="open()"><app-icon name="plus" [size]="18" /> Add genset</button>
        </div>
      }
    </div>

    <div class="stats">
      @for (s of statuses; track s.key) {
        <button type="button" class="stat tile" [class]="s.tone" [class.on]="statusF === s.key" (click)="statusF = statusF === s.key ? '' : s.key"
                [attr.aria-pressed]="statusF === s.key"><div><small>{{ s.label }}</small><b>{{ counts[s.key] || 0 }}</b></div></button>
      }
    </div>

    <div class="card">
      <div class="toolbar">
        <label class="grow-field">Search<input placeholder="Code, serial number, make, model, location" [(ngModel)]="q" /></label>
        <label>Status<select [(ngModel)]="statusF"><option value="">All statuses</option>@for (s of statuses; track s.key) { <option [value]="s.key">{{ s.label }}</option> }</select></label>
        <label>Show<select [(ngModel)]="activeF"><option value="active">Active only</option><option value="">Active and inactive</option></select></label>
      </div>
      @if (error) { <p class="error">{{ error }}</p> }
      <div class="scroll"><table>
        <thead><tr><th>Code</th><th class="r">kVA</th><th>Make and model</th><th>Serial number</th><th>Status</th><th>Location</th><th class="r">Hour meter</th><th>Actions</th></tr></thead>
        <tbody>
          @for (g of shown; track g.id) {
            <tr>
              <td><a class="code" [routerLink]="['/fleet', g.id]">{{ g.code }}</a>@if (!g.active) { <span class="badge off">Inactive</span> }</td>
              <td class="r"><b>{{ g.kva | number: '1.0-1' }}</b></td>
              <td>{{ g.make || '-' }}@if (g.model) { <br /><span class="muted small">{{ g.model }}</span> }</td>
              <td>{{ g.serialNo || '-' }}</td>
              <td><span class="badge" [class]="badge(g.status)">{{ g.statusLabel }}</span></td>
              <td><span class="clip" [title]="g.location || ''">{{ g.location || '-' }}</span></td>
              <td class="r nowrap">{{ g.hourMeter == null ? '-' : (g.hourMeter | number: '1.0-1') + ' h' }}</td>
              <td class="actions">
                <a [routerLink]="['/fleet', g.id]">Open</a>
                @if (auth.can('FLEET', 'EDIT')) { <button class="link" (click)="open(g)">Edit</button> }
                @if (auth.can('FLEET', 'DELETE')) { <button class="link danger" (click)="remove(g)">Delete</button> }
              </td>
            </tr>
          }
        </tbody>
      </table></div>
      @if (loaded && shown.length === 0) { <p class="muted">{{ rows.length ? 'No gensets match.' : 'No gensets yet. Add them one by one or import your fleet list from Excel.' }}</p> }
      @if (rows.length) { <p class="hint">{{ shown.length }} of {{ rows.length }} genset(s)</p> }
    </div>

    @if (f) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><div><h3>{{ f.id ? 'Edit genset ' + f.code : 'Add genset' }}</h3>@if (f.updatedAt) { <span class="muted small">Last updated {{ f.updatedAt | date: 'dd MMM yyyy, HH:mm' }}</span> }</div>
          <button class="icon-btn" (click)="f = null" aria-label="Close"><app-icon name="x" /></button></div>
        <div class="grid">
          <label><span>Code (asset number) <span class="req">*</span></span><input [(ngModel)]="f.code" maxlength="60" placeholder="e.g. DG-001" /></label>
          <label><span>kVA <span class="req">*</span></span><input type="number" min="0" step="0.5" [(ngModel)]="f.kva" /></label>
          <label>Make<input [(ngModel)]="f.make" placeholder="Kirloskar, Cummins ..." /></label>
          <label>Model<input [(ngModel)]="f.model" /></label>
          <label>Serial number<input [(ngModel)]="f.serialNo" maxlength="120" /></label>
          <label>Phase<select [(ngModel)]="f.phase"><option value="THREE">Three phase</option><option value="SINGLE">Single phase</option></select></label>
          <label>Tank (litres)<input type="number" min="0" [(ngModel)]="f.tankLitres" /></label>
          <label>Year of manufacture<input type="number" min="1980" max="2100" [(ngModel)]="f.yearOfManufacture" /></label>
          <label class="wide">Location<input [(ngModel)]="f.location" placeholder="Yard, or where it stands now" [disabled]="f.status === 'ON_RENT'" /></label>
          <label class="wide">Notes<textarea rows="2" [(ngModel)]="f.notes"></textarea></label>
          <label class="check"><input type="checkbox" [(ngModel)]="f.active" /> Active (can be given on rent)</label>
        </div>
        <p class="hint">Status and hour meter are not typed here: the status follows the rental contract, the hour meter is written at dispatch and return.</p>
        @if (formError) { <p class="error">{{ formError }}</p> }
        <div style="margin-top:12px">
          <button [disabled]="busy" (click)="save()">{{ f.id ? 'Save changes' : 'Add genset' }}</button>
          <button class="ghost" (click)="f = null">Cancel</button>
        </div>
      </div></div>
    }

    @if (imp) {
      <div class="modal-bg"><div class="modal lg">
        <div class="modal-h"><h3>Import genset fleet from Excel</h3><button class="icon-btn" (click)="closeImport()" aria-label="Close"><app-icon name="x" /></button></div>
        @if (!report) {
          <p>1. Download the template. 2. Fill one row per genset. 3. Upload it. You see a row-by-row check before anything is saved.</p>
          <p>
            <button class="ghost" (click)="api.gensetImportTemplate('xlsx')"><app-icon name="download" [size]="18" /> Excel template</button>
            <button class="ghost" (click)="api.gensetImportTemplate('csv')"><app-icon name="download" [size]="18" /> CSV template</button>
          </p>
          <label>Filled template (.xlsx or .csv)<input type="file" accept=".xlsx,.csv" (change)="pickFile($event)" /></label>
          <p class="hint">A row whose code already exists updates that genset's details. Its status is never changed by an import.</p>
          @if (impError) { <p class="error">{{ impError }}</p> }
          <div style="margin-top:12px"><button [disabled]="!file || busy" (click)="runImport(false)">Check file</button></div>
        } @else {
          <div class="stats" style="margin-bottom:12px">
            <div class="stat blue"><div><small>Rows</small><b>{{ report.total }}</b></div></div>
            <div class="stat green"><div><small>{{ report.committed ? 'Created' : 'New gensets' }}</small><b>{{ report.committed ? report.created : report.newCount }}</b></div></div>
            <div class="stat violet"><div><small>{{ report.committed ? 'Updated' : 'Updates' }}</small><b>{{ report.committed ? report.updated : report.updateCount }}</b></div></div>
            <div class="stat amber"><div><small>With errors</small><b>{{ report.invalid }}</b></div></div>
          </div>
          @if (report.committed) { <p class="ok">Import finished: {{ report.created }} genset(s) created, {{ report.updated }} updated, {{ report.invalid }} skipped.</p> }
          @else if (report.invalid > 0) { <p class="error">{{ report.invalid }} row(s) have problems and will be skipped. Fix them in your file and upload again, or import only the valid rows.</p> }
          <div class="scroll" style="max-height:360px;overflow:auto"><table>
            <thead><tr><th>Row</th><th>Code</th><th class="r">kVA</th><th>Result</th></tr></thead>
            <tbody>
              @for (r of report.rows; track r.row) {
                <tr [class.row-err]="r.status === 'INVALID'" [class.row-ok]="r.status !== 'INVALID'">
                  <td>{{ r.row }}</td>
                  <td><b>{{ r.code || '-' }}</b></td>
                  <td class="r">{{ r.kva == null ? '-' : (r.kva | number: '1.0-1') }}</td>
                  <td class="small">@if (r.status === 'INVALID') { <span class="error">{{ r.reason }}</span> }
                    @else { <span class="badge" [class.ok]="r.status === 'NEW'" [class.warn]="r.status === 'UPDATE'">{{ r.status === 'NEW' ? (report.committed ? 'Created' : 'New') : (report.committed ? 'Updated' : 'Update') }}</span> }</td>
                </tr>
              }
            </tbody>
          </table></div>
          <div style="margin-top:12px">
            @if (!report.committed) {
              <button [disabled]="report.newCount + report.updateCount === 0 || busy" (click)="runImport(true)">Import {{ report.newCount + report.updateCount }} genset(s)</button>
              <button class="ghost" (click)="report = null; file = null">Choose another file</button>
            } @else { <button (click)="closeImport()">Close</button> }
          </div>
          @if (impError) { <p class="error">{{ impError }}</p> }
        }
      </div></div>
    }
  `,
    styles: [`
      .tile { margin:0; cursor:pointer; text-align:left; font:inherit; color:inherit; width:100%; }
      .tile.on { box-shadow:0 0 0 2px var(--c); }
      .tile.red { --c:#dc2626; }
    `]
})
export class FleetComponent implements OnInit {
  api = inject(Api);
  auth = inject(AuthService);
  statuses = GENSET_STATUSES;
  rows: Genset[] = [];
  counts: Record<string, number> = {};
  q = ''; statusF = ''; activeF = 'active'; error = ''; loaded = false;
  f: Genset | null = null;
  formError = ''; busy = false;
  imp = false; file: File | null = null; report: GensetImportReport | null = null; impError = '';

  get shown() {
    const q = this.q.trim().toLowerCase();
    return this.rows.filter(g =>
      (!this.statusF || g.status === this.statusF) && (!this.activeF || g.active) &&
      (!q || [g.code, g.serialNo, g.make, g.model, g.location].some(v => (v || '').toLowerCase().includes(q))));
  }
  badge(status?: string) { return status === 'AVAILABLE' ? 'ok' : status === 'BREAKDOWN' ? 'off' : status === 'IN_SERVICE' ? 'warn' : 'info'; }

  ngOnInit() { this.load(); }
  load() {
    this.api.gensets().subscribe({
      next: r => { this.rows = r; this.loaded = true; },
      error: e => { this.loaded = true; this.error = e.error?.message || 'Could not load the fleet'; },
    });
    this.api.gensetCounts().subscribe({ next: c => (this.counts = c), error: () => { } });
  }

  open(g?: Genset) {
    this.formError = '';
    this.f = g ? { ...g, serialNo: g.serialNo ?? '', make: g.make ?? '', model: g.model ?? '', location: g.location ?? '', notes: g.notes ?? '' } : { ...EMPTY };
  }

  save() {
    if (!this.f) return;
    if (!this.f.code.trim()) { this.formError = 'Enter the genset code.'; return; }
    if (this.f.kva == null || Number(this.f.kva) <= 0) { this.formError = 'Enter the kVA rating.'; return; }
    this.busy = true; this.formError = '';
    this.api.saveGenset(this.f).subscribe({
      next: () => { this.busy = false; this.f = null; this.load(); },
      error: e => { this.busy = false; this.formError = e.error?.message || 'Could not save the genset'; },
    });
  }

  remove(g: Genset) {
    if (!confirm(`Delete the genset ${g.code}? This cannot be undone.`)) return;
    this.error = '';
    this.api.deleteGenset(g.id!).subscribe({ next: () => this.load(), error: e => (this.error = e.error?.message || 'Could not delete') });
  }

  openImport() { this.imp = true; this.file = null; this.report = null; this.impError = ''; }
  closeImport() { this.imp = false; this.load(); }
  pickFile(ev: Event) { this.file = (ev.target as HTMLInputElement).files?.[0] ?? null; this.impError = ''; }
  runImport(commit: boolean) {
    if (!this.file) return;
    if (commit && !confirm(`Import ${this.report!.newCount} new genset(s)` + (this.report!.updateCount ? ` and update ${this.report!.updateCount} existing genset(s)` : '') + '?')) return;
    this.busy = true; this.impError = '';
    this.api.importGensets(this.file, commit).subscribe({
      next: r => { this.busy = false; this.report = r; },
      error: e => { this.busy = false; this.impError = e.error?.message || 'Could not read the file'; },
    });
  }
}
