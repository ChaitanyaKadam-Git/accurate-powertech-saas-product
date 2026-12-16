import { Component, EventEmitter, Input, OnChanges, Output, SimpleChanges, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Api, Handover, HandoverLine, RentalDetail } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';
import { PhotoGridComponent } from './photo-grid.component';

function nowLocal() { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 16); }

/**
 * Dispatch or return of the genset on a rental contract. Step 1 saves the readings and checklist as a draft, step 2 adds
 * photos, step 3 "Complete" checks the rules and moves the contract and the genset.
 */
@Component({
    selector: 'handover-card',
    imports: [FormsModule, DatePipe, DecimalPipe, IconComponent, PhotoGridComponent],
    template: `
    <div class="card">
      <div class="card-h">
        <div><h3>{{ title }} @if (handover?.completed) { <span class="badge ok">Completed</span> } @else if (handover) { <span class="badge warn">Draft</span> }</h3>
          <p>@if (handover?.openingEntry) { Entered as "already on rent": no checklist or photos were recorded. }
             @else if (handover?.completed) { Recorded by {{ handover!.userName }} on {{ handover!.completedAt | date: 'dd MMM yyyy, HH:mm' }}. }
             @else { {{ dispatch ? 'Record the genset going out: readings, condition, who received it, photos.' : 'Record the genset coming back: readings, condition, photos.' }} }</p></div>
        @if (handover) { <button class="ghost" (click)="api.handoverSheet(contractId, kind)"><app-icon name="download" [size]="18" /> Print sheet</button> }
      </div>

      @if (handover?.completed && !editing) {
        <div class="kv">
          <div><small>{{ dispatch ? 'Dispatched on' : 'Returned on' }}</small><b>{{ handover!.at | date: 'dd MMM yyyy, HH:mm' }}</b></div>
          <div><small>Hour meter</small><b>{{ handover!.hourMeter | number: '1.0-1' }} h</b></div>
          <div><small>Fuel level</small><b>{{ handover!.fuelPercent == null ? '-' : handover!.fuelPercent + '%' }}</b></div>
          <div><small>{{ dispatch ? 'Received by' : 'Returned by' }}</small><b>{{ handover!.receivedBy || '-' }}{{ handover!.receivedPhone ? ', ' + handover!.receivedPhone : '' }}</b></div>
          <div><small>Vehicle</small><b>{{ handover!.vehicleNo || '-' }}</b></div>
          <div><small>Challan</small><b>{{ handover!.challanNo || '-' }}</b></div>
        </div>
        @if (notOk.length) {
          <p class="notice" style="margin-bottom:0"><b>Not OK:</b> @for (l of notOk; track l.item; let last = $last) { {{ l.item }}{{ l.remark ? ' (' + l.remark + ')' : '' }}{{ last ? '' : '; ' }} }</p>
        } @else if (!handover!.openingEntry) { <p class="ok" style="margin-top:12px">All checked items OK.</p> }
        @if (handover!.notes) { <p style="white-space:pre-line">{{ handover!.notes }}</p> }
        @if (canEdit) { <p><button class="link" (click)="startEdit()">Correct this record</button> <span class="muted small">(its author or an administrator; the change is logged)</span></p> }
      } @else if (canEdit && f) {
        <div class="grid">
          <label><span>{{ dispatch ? 'Dispatched on' : 'Returned on' }}</span><input type="datetime-local" [(ngModel)]="f.at" /></label>
          <label><span>Hour meter <span class="req">*</span></span><input type="number" min="0" step="0.1" inputmode="decimal" [(ngModel)]="f.hourMeter" placeholder="e.g. 1600.5" /></label>
          <label><span>Fuel level (%) <span class="req">*</span></span><input type="number" min="0" max="100" step="5" inputmode="numeric" [(ngModel)]="f.fuelPercent" placeholder="0 to 100" /></label>
          <label>{{ dispatch ? 'Received by (customer side)' : 'Returned by (customer side)' }}<input [(ngModel)]="f.receivedBy" /></label>
          <label>Their phone<input [(ngModel)]="f.receivedPhone" inputmode="tel" maxlength="40" /></label>
          <label>Vehicle number<input [(ngModel)]="f.vehicleNo" maxlength="60" /></label>
          <label>Delivery challan number<input [(ngModel)]="f.challanNo" maxlength="60" /></label>
        </div>
        <span class="lbl" style="margin-top:14px">Condition checklist</span>
        <div class="checks">
          @for (l of f.checklist; track l.item) {
            <div class="check-row">
              <span class="item">{{ l.item }}</span>
              <span class="seg">
                <button type="button" [class.on]="l.ok === true" (click)="l.ok = l.ok === true ? null : true">OK</button>
                <button type="button" [class.on]="l.ok === false" [class.bad]="l.ok === false" (click)="l.ok = l.ok === false ? null : false">Not OK</button>
              </span>
              <input class="remark" [(ngModel)]="l.remark" maxlength="255" [placeholder]="l.ok === false ? 'What is wrong?' : 'Remark (optional)'" [attr.aria-label]="'Remark for ' + l.item" />
            </div>
          }
        </div>
        <label style="margin-top:12px">Notes<textarea rows="2" [(ngModel)]="f.notes" placeholder="Accessories given, damage seen, anything agreed at site"></textarea></label>
        @if (error) { <p class="error">{{ error }}</p> }
        <div style="margin-top:12px">
          <button [disabled]="busy" (click)="save()">{{ handover?.completed ? 'Save correction' : (handover ? 'Save draft' : 'Save draft and add photos') }}</button>
          @if (handover?.completed) { <button class="ghost" (click)="editing = false; error = ''">Cancel</button> }
          @else if (handover) { <button class="ghost danger" [disabled]="busy" (click)="discard()">Discard draft</button> }
        </div>
      } @else if (!handover) { <p class="muted">Not recorded yet.</p> }

      @if (handover && !handover.openingEntry) {
        <span class="lbl" style="margin-top:18px">Photos ({{ handover.photos?.length || 0 }} of 30)</span>
        <photo-grid [photos]="handover.photos || []" [canEdit]="canEdit" [withCaption]="true" [uploader]="upload" [remover]="removePhoto"
                    emptyText="No photos yet. At least one is needed to complete." (changed)="changed.emit($event)" />
      }

      @if (handover && !handover.completed && canEdit) {
        <div class="done">
          @if (completeError) { <p class="error">{{ completeError }}</p> }
          @if (askOverride) {
            <label>Reason for allowing dispatch anyway (administrator)<textarea rows="2" [(ngModel)]="overrideReason" placeholder="e.g. Old customer, deposit cheque promised by Friday"></textarea></label>
            <p class="hint">The reason is shown on the contract and written to the activity log.</p>
          }
          <button [disabled]="busy" (click)="complete()">{{ askOverride ? 'Allow and complete dispatch' : (dispatch ? 'Complete dispatch' : 'Complete return') }}</button>
          <span class="muted small">{{ dispatch ? 'The contract becomes On rent and the genset leaves the free list.' : 'The contract becomes Returned and the genset goes to In service for checking.' }}</span>
        </div>
      }
    </div>
  `,
    styles: [`
      .checks { display:grid; gap:8px; }
      .check-row { display:grid; grid-template-columns:minmax(140px, 1.2fr) auto minmax(120px, 2fr); gap:10px; align-items:center; }
      .check-row .item { font-weight:500; }
      .check-row .seg button { padding:5px 12px; }
      .check-row .seg button.bad { color:var(--danger); }
      .check-row .remark { margin:0; }
      .done { margin-top:18px; padding-top:14px; border-top:1px solid var(--line); }
      .done button { margin-right:10px; }
      @media (max-width: 640px) { .check-row { grid-template-columns:1fr auto; } .check-row .remark { grid-column:1 / -1; } }
    `]
})
export class HandoverCardComponent implements OnChanges {
  api = inject(Api);
  auth = inject(AuthService);
  @Input() contractId!: number;
  @Input() kind: 'dispatch' | 'return' = 'dispatch';
  @Input() handover: Handover | null = null;
  @Input() canEdit = false;
  @Output() changed = new EventEmitter<RentalDetail>();

  f: Handover | null = null;
  editing = false; busy = false; error = ''; completeError = '';
  askOverride = false; overrideReason = '';

  get dispatch() { return this.kind === 'dispatch'; }
  get title() { return this.dispatch ? 'Dispatch' : 'Return'; }
  get notOk(): HandoverLine[] { return (this.handover?.checklist ?? []).filter(l => l.ok === false); }

  upload = (file: File, caption: string) => this.api.addHandoverPhoto(this.contractId, this.kind, file, caption);
  removePhoto = (photoId: number) => this.api.deleteHandoverPhoto(this.contractId, this.kind, photoId);

  ngOnChanges(ch: SimpleChanges) {
    if (!ch['handover']) return;
    const before: Handover | null = ch['handover'].previousValue ?? null;
    // photos coming and going must not wipe what is being typed: rebuild the form only when the record itself changed
    if (this.f && before && this.handover && before.id === this.handover.id && before.completed === this.handover.completed && !this.justSaved) return;
    this.justSaved = false;
    this.build();
  }
  private justSaved = false;

  private build() {
    const h = this.handover;
    if (h) {
      this.f = { at: (h.at || nowLocal()).slice(0, 16), hourMeter: h.hourMeter, fuelPercent: h.fuelPercent, checklist: h.checklist.map(l => ({ ...l, remark: l.remark || '' })),
        receivedBy: h.receivedBy || '', receivedPhone: h.receivedPhone || '', vehicleNo: h.vehicleNo || '', challanNo: h.challanNo || '', notes: h.notes || '' };
    } else {
      this.f = { at: nowLocal(), hourMeter: null, fuelPercent: null, checklist: [], receivedBy: '', receivedPhone: '', vehicleNo: '', challanNo: '', notes: '' };
      this.api.rentalChecklist().subscribe({ next: items => { if (this.f && !this.f.checklist.length) this.f.checklist = items.map(item => ({ item, ok: null, remark: '' })); }, error: () => { } });
    }
  }

  startEdit() { this.build(); this.editing = true; this.error = ''; }

  save() {
    if (!this.f) return;
    const meter = this.f.hourMeter as number | string | null, fuel = this.f.fuelPercent as number | string | null;
    this.busy = true; this.error = '';
    const body: Handover = { ...this.f, hourMeter: meter === '' ? null : meter as number | null, fuelPercent: fuel === '' ? null : fuel as number | null };
    this.api.saveHandover(this.contractId, this.kind, body).subscribe({
      next: d => { this.busy = false; this.editing = false; this.justSaved = true; this.changed.emit(d); },
      error: e => { this.busy = false; this.error = e.error?.message || 'Could not save'; },
    });
  }

  discard() {
    if (!confirm(`Discard this ${this.kind} draft and its photos?`)) return;
    this.busy = true; this.error = '';
    this.api.discardHandover(this.contractId, this.kind).subscribe({
      next: d => { this.busy = false; this.justSaved = true; this.changed.emit(d); },
      error: e => { this.busy = false; this.error = e.error?.message || 'Could not discard'; },
    });
  }

  /** Saves what is on the form first, so "Complete" never works on readings older than the screen shows. */
  complete() {
    if (!this.f) return;
    if (this.askOverride && !this.overrideReason.trim()) { this.completeError = 'Write the reason for allowing this dispatch.'; return; }
    this.busy = true; this.completeError = ''; this.error = '';
    const meter = this.f.hourMeter as number | string | null, fuel = this.f.fuelPercent as number | string | null;
    const body: Handover = { ...this.f, hourMeter: meter === '' ? null : meter as number | null, fuelPercent: fuel === '' ? null : fuel as number | null };
    this.api.saveHandover(this.contractId, this.kind, body).subscribe({
      next: () => this.api.completeHandover(this.contractId, this.kind, this.askOverride ? this.overrideReason.trim() : undefined).subscribe({
        next: d => { this.busy = false; this.askOverride = false; this.overrideReason = ''; this.justSaved = true; this.changed.emit(d); },
        error: e => {
          this.busy = false;
          this.completeError = e.error?.message || 'Could not complete';
          // signature or deposit missing: an administrator may allow it with a written reason
          if (this.dispatch && e.status === 409 && this.auth.isAdmin() && /administrator can allow/i.test(this.completeError)) this.askOverride = true;
        },
      }),
      error: e => { this.busy = false; this.completeError = e.error?.message || 'Could not save the readings'; },
    });
  }
}
