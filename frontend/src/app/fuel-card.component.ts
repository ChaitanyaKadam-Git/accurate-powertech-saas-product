import { Component, EventEmitter, Input, Output, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AuthService } from './auth';
import { Api, FuelEntry } from './api';
import { IconComponent } from './icon.component';

function today() { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 10); }

/** Diesel we filled on a contract where we supply it. Each fill is charged at actuals on the bill of its month. */
@Component({
    selector: 'fuel-card',
    imports: [FormsModule, DatePipe, DecimalPipe, IconComponent],
    template: `
    <div class="card">
      <div class="card-h"><div><h3>Diesel filled ({{ entries.length }})</h3><p>On this contract we supply the diesel. Each fill is charged to the customer at actuals on the next bill.</p></div>
        @if (canAdd && !f) { <button (click)="open()"><app-icon name="plus" [size]="18" /> Add fill</button> }</div>
      @if (f) {
        <div class="grid">
          <label>Date<input type="date" [(ngModel)]="f.entryDate" [max]="todayStr" /></label>
          <label><span>Litres <span class="req">*</span></span><input type="number" min="0" step="0.01" inputmode="decimal" [(ngModel)]="f.litres" /></label>
          <label><span>Rate per litre (&#8377;) <span class="req">*</span></span><input type="number" min="0" step="0.01" inputmode="decimal" [(ngModel)]="f.rate" /></label>
          <label class="wide">Note (pump, bill number)<input [(ngModel)]="f.note" maxlength="600" /></label>
        </div>
        <div style="margin-top:10px">
          <label class="filebtn">{{ file ? 'Photo: ' + file.name : 'Photo of the fuel bill (optional)' }}<input type="file" accept="image/*" capture="environment" hidden (change)="pick($event)" /></label>
        </div>
        @if (amount > 0) { <p class="hint">Amount: &#8377;{{ amount | number: '1.2-2' }}</p> }
        @if (error) { <p class="error">{{ error }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="save()">{{ busy ? 'Saving ...' : 'Save fill' }}</button><button class="ghost" [disabled]="busy" (click)="f = null">Cancel</button></div>
      }
      @if (entries.length) {
        <div class="scroll" [style.margin-top.px]="f ? 16 : 0"><table>
          <thead><tr><th>Date</th><th class="r">Litres</th><th class="r">Rate</th><th class="r">Amount</th><th>Note</th><th>By</th><th></th></tr></thead>
          <tbody>
            @for (e of newestFirst; track e.id) {
              <tr>
                <td class="nowrap">{{ e.entryDate | date: 'dd MMM yyyy' }}</td>
                <td class="r nowrap">{{ e.litres | number: '1.0-2' }}</td>
                <td class="r nowrap">&#8377;{{ e.rate | number: '1.2-2' }}</td>
                <td class="r nowrap"><b>&#8377;{{ e.amount | number: '1.2-2' }}</b></td>
                <td>{{ e.note || '-' }}@if (e.imageKey) { <button class="link" (click)="show(e)">Photo</button> }</td>
                <td>{{ e.userName || '-' }}</td>
                <td class="actions">@if (e.locked) { <span class="badge" title="Charged on a finalised bill">Billed</span> } @else if (canAdd && auth.mayChange(e.userId)) { <button class="link danger" (click)="remove(e)">Delete</button> }</td>
              </tr>
            }
          </tbody>
        </table></div>
      } @else if (!f) { <p class="muted">No diesel fills recorded.</p> }
      @if (listError) { <p class="error">{{ listError }}</p> }
    </div>
    @if (photo) {
      <div class="modal-bg" (click)="closePhoto()"><div class="modal lg" (click)="$event.stopPropagation()">
        <div class="modal-h"><h3>Fuel bill</h3><button class="icon-btn" (click)="closePhoto()" aria-label="Close"><app-icon name="x" /></button></div>
        <img [src]="photo" alt="Fuel bill" style="max-width:100%; max-height:75vh; display:block; margin:0 auto; border-radius:8px" />
      </div></div>
    }
  `
})
export class FuelCardComponent {
  private api = inject(Api);
  auth = inject(AuthService);
  @Input() contractId!: number;
  @Input() entries: FuelEntry[] = [];
  @Input() canAdd = false;
  @Output() changed = new EventEmitter<void>();
  f: { entryDate: string; litres: number | null; rate: number | null; note: string } | null = null;
  file: File | null = null;
  photo: string | null = null;
  error = ''; listError = ''; busy = false; todayStr = today();

  get newestFirst() { return [...this.entries].reverse(); }
  get amount() { return Math.round(Number(this.f?.litres || 0) * Number(this.f?.rate || 0) * 100) / 100; }

  open() { this.f = { entryDate: today(), litres: null, rate: null, note: '' }; this.file = null; this.error = ''; }
  pick(ev: Event) { const i = ev.target as HTMLInputElement; this.file = i.files?.[0] ?? null; i.value = ''; }
  show(e: FuelEntry) { this.api.image(e.imageKey!).subscribe({ next: b => (this.photo = URL.createObjectURL(b)), error: () => (this.listError = 'Could not load the photo') }); }
  closePhoto() { if (this.photo) URL.revokeObjectURL(this.photo); this.photo = null; }

  save() {
    const f = this.f;
    if (!f) return;
    const litres = Number(f.litres || 0), rate = Number(f.rate || 0);
    if (litres <= 0 || rate <= 0) { this.error = 'Enter the litres and the rate per litre.'; return; }
    this.busy = true; this.error = '';
    this.api.addFuel(this.contractId, { ...f, litres, rate }, this.file).subscribe({
      next: () => { this.busy = false; this.f = null; this.file = null; this.changed.emit(); },
      error: e => { this.busy = false; this.error = e.status === 413 ? 'The photo is larger than 20 MB.' : e.error?.message || 'Could not save the fill'; },
    });
  }

  remove(e: FuelEntry) {
    if (!confirm('Delete this diesel fill?')) return;
    this.listError = '';
    this.api.deleteFuel(this.contractId, e.id).subscribe({ next: () => this.changed.emit(), error: err => (this.listError = err.error?.message || 'Could not delete the fill') });
  }
}
