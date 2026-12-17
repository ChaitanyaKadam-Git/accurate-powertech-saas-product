import { Component, EventEmitter, Input, OnChanges, OnDestroy, Output, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Api, Reading, ReadingIn } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';

function nowLocal() { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 16); }

/** Hour-meter readings taken at the customer's site, each with a photo of the meter. Rent bills count running hours from them. */
@Component({
    selector: 'readings-card',
    imports: [FormsModule, DatePipe, DecimalPipe, IconComponent],
    template: `
    <div class="card">
      <div class="card-h"><div><h3>Meter readings ({{ readings.length }})</h3><p>Hour meter at site, with a photo of the meter. Take one at each month end: the bill for extra hours is worked out from it.</p></div>
        @if (canAdd && !f) { <button (click)="open()"><app-icon name="plus" [size]="18" /> Add reading</button> }</div>

      @if (f) {
        <div class="grid">
          <label>Taken on<input type="datetime-local" [(ngModel)]="f.takenAt" [max]="nowStr" /></label>
          <label><span>{{ f.meterChange ? 'New meter shows' : 'Hour meter' }} <span class="req">*</span></span><input type="number" min="0" step="0.1" inputmode="decimal" [(ngModel)]="f.hourMeter" placeholder="e.g. 1790.5" /></label>
          <label>Fuel level (%)<input type="number" min="0" max="100" step="5" inputmode="numeric" [(ngModel)]="f.fuelPercent" placeholder="0 to 100" /></label>
          <label class="wide">Note<input [(ngModel)]="f.note" maxlength="600" /></label>
        </div>
        @if (auth.isAdmin()) {
          <label class="check" style="margin-top:10px"><input type="checkbox" [(ngModel)]="f.meterChange" /> The hour meter was replaced</label>
          @if (f.meterChange) {
            <div class="grid">
              <label><span>Last value on the old meter <span class="req">*</span></span><input type="number" min="0" step="0.1" inputmode="decimal" [(ngModel)]="f.oldMeterFinal" /></label>
              <label><span>Why it was replaced <span class="req">*</span></span><input [(ngModel)]="f.meterChangeReason" maxlength="600" /></label>
            </div>
            <p class="hint">Hours up to the old meter's last value are counted; from here on the new meter is followed.</p>
          }
        }
        <div style="margin-top:10px">
          <label class="filebtn">{{ file ? 'Photo: ' + file.name : 'Take photo of the meter *' }}<input type="file" accept="image/*" capture="environment" hidden (change)="pick($event)" /></label>
        </div>
        @if (error) { <p class="error">{{ error }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="save()">{{ busy ? 'Saving ...' : 'Save reading' }}</button><button class="ghost" [disabled]="busy" (click)="f = null">Cancel</button></div>
      }

      @if (readings.length) {
        <div class="scroll" [style.margin-top.px]="f ? 16 : 0"><table>
          <thead><tr><th>Taken on</th><th class="r">Hour meter</th><th class="r">Since previous</th><th>Fuel</th><th>Photo</th><th>Note</th><th>By</th><th></th></tr></thead>
          <tbody>
            @for (r of newestFirst; track r.id) {
              <tr>
                <td class="nowrap">{{ r.takenAt | date: 'dd MMM yyyy, HH:mm' }}</td>
                <td class="r nowrap"><b>{{ r.hourMeter | number: '1.1-1' }}</b>@if (r.meterChange) { <br /><span class="badge warn">Meter replaced</span> }</td>
                <td class="r nowrap">{{ r.hoursSincePrevious == null ? '-' : (r.hoursSincePrevious | number: '1.1-1') + ' h' }}</td>
                <td>{{ r.fuelPercent == null ? '-' : r.fuelPercent + '%' }}</td>
                <td>@if (r.imageKey) { @if (thumbs[r.id]; as src) { <button type="button" class="link" (click)="view = r" aria-label="Open the photo of the meter"><img [src]="src" alt="Hour meter" class="mini" /></button> } @else { <span class="muted small">...</span> } } @else { - }</td>
                <td>{{ r.note || (r.meterChange ? 'Old meter ended at ' + r.oldMeterFinal + '. ' + (r.meterChangeReason || '') : '-') }}</td>
                <td>{{ r.userName || '-' }}</td>
                <td class="actions">@if (r.locked) { <span class="badge" title="A finalised bill was worked out from this reading">Billed</span> } @else if (canDelete && auth.mayChange(r.userId)) { <button class="link danger" (click)="remove(r)">Delete</button> }</td>
              </tr>
            }
          </tbody>
        </table></div>
      } @else if (!f) { <p class="muted">No readings yet.</p> }
      @if (listError) { <p class="error">{{ listError }}</p> }
    </div>
    @if (view; as v) {
      <div class="modal-bg" (click)="view = null"><div class="modal lg" (click)="$event.stopPropagation()">
        <div class="modal-h"><h3>{{ v.hourMeter | number: '1.1-1' }} h · {{ v.takenAt | date: 'dd MMM yyyy, HH:mm' }}</h3><button class="icon-btn" (click)="view = null" aria-label="Close"><app-icon name="x" /></button></div>
        <img [src]="thumbs[v.id]" alt="Hour meter" style="max-width:100%; max-height:75vh; display:block; margin:0 auto; border-radius:8px" />
      </div></div>
    }
  `,
    styles: [`.mini { width:56px; height:42px; object-fit:cover; border-radius:6px; display:block; } label.check { display:flex; gap:8px; align-items:center; }`]
})
export class ReadingsCardComponent implements OnChanges, OnDestroy {
  private api = inject(Api);
  auth = inject(AuthService);
  @Input() contractId!: number;
  @Input() readings: Reading[] = [];
  /** RENTALS:EDIT and the genset is on rent. */
  @Input() canAdd = false;
  /** On rent: anyone who adds readings (their own); after the return: administrators only. */
  @Input() canDelete = false;
  @Output() changed = new EventEmitter<void>();
  f: ReadingIn | null = null;
  file: File | null = null;
  thumbs: Record<number, string> = {};
  view: Reading | null = null;
  error = ''; listError = ''; busy = false; nowStr = nowLocal();

  get newestFirst() { return [...this.readings].reverse(); }

  ngOnChanges() {
    const keep = new Set(this.readings.map(r => r.id));
    for (const id of Object.keys(this.thumbs).map(Number)) if (!keep.has(id)) { URL.revokeObjectURL(this.thumbs[id]); delete this.thumbs[id]; }
    for (const r of this.readings) {
      if (!r.imageKey || this.thumbs[r.id]) continue;
      this.api.image(r.imageKey).subscribe({ next: b => (this.thumbs[r.id] = URL.createObjectURL(b)), error: () => { } });
    }
  }
  ngOnDestroy() { Object.values(this.thumbs).forEach(u => URL.revokeObjectURL(u)); }

  open() { this.nowStr = nowLocal(); this.f = { takenAt: this.nowStr, hourMeter: null, fuelPercent: null, note: '', meterChange: false, oldMeterFinal: null, meterChangeReason: '' }; this.file = null; this.error = ''; }
  pick(ev: Event) { const i = ev.target as HTMLInputElement; this.file = i.files?.[0] ?? null; i.value = ''; }

  save() {
    const f = this.f;
    if (!f) return;
    const n = (v: unknown) => (v === '' || v == null ? null : Number(v));
    const body: ReadingIn = { ...f, hourMeter: n(f.hourMeter), fuelPercent: n(f.fuelPercent), oldMeterFinal: n(f.oldMeterFinal) };
    if (body.hourMeter == null) { this.error = 'Enter the hour meter.'; return; }
    if (!this.file) { this.error = 'Take a photo of the meter: a reading is saved only with its photo.'; return; }
    if (body.meterChange && (body.oldMeterFinal == null || !body.meterChangeReason.trim())) { this.error = 'Enter the last value on the old meter and why it was replaced.'; return; }
    this.busy = true; this.error = '';
    this.api.addReading(this.contractId, body, this.file).subscribe({
      next: () => { this.busy = false; this.f = null; this.file = null; this.changed.emit(); },
      error: e => { this.busy = false; this.error = e.status === 413 ? 'The photo is larger than 20 MB.' : e.error?.message || 'Could not save the reading'; },
    });
  }

  remove(r: Reading) {
    if (!confirm('Delete this reading? Enter it again if only the value was wrong.')) return;
    this.listError = '';
    this.api.deleteReading(this.contractId, r.id).subscribe({ next: () => this.changed.emit(), error: e => (this.listError = e.error?.message || 'Could not delete the reading') });
  }
}
