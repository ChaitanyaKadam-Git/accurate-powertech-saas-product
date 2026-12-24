import { Component, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Api, Enquiry, EnquiryDetail, EnquiryPhoto, LINES, SOURCES, STAGES, approvalBadge, approvalLabel, docTypeOf, isWon, lineOf, stageOf } from './api';
import { AuthService } from './auth';
import { IconComponent } from './icon.component';
import { SolarItemsComponent } from './solar-items.component';

const today = () => { const d = new Date(); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`; };
const KIND: Record<string, string> = { CREATED: 'Created', STAGE: 'Stage', CALL: 'Call', VISIT: 'Visit', NOTE: 'Note', QUOTATION: 'Statement', APPROVAL: 'Approval', SENT_BACK: 'Approval' };

/** One enquiry: where it is in the customer flow, its details and dates, its statements and its timeline. */
@Component({
    imports: [FormsModule, DatePipe, DecimalPipe, RouterLink, IconComponent, SolarItemsComponent],
    template: `
    <p><a routerLink="/enquiries">&larr; All enquiries</a></p>
    @if (d; as d) {
      <div class="page-h">
        <div>
          <h1>{{ d.enquiry.refNo }} <span class="badge">{{ lineOf(d.enquiry.businessLine).label }}</span>
            <span class="badge" [class.ok]="won" [class.off]="d.enquiry.stage === 'LOST'">{{ d.stageLabel }}</span></h1>
          <p class="muted">{{ d.enquiry.title }} · <a [routerLink]="['/customers', d.enquiry.customerId]">{{ d.customer?.name }}</a> <span class="code">{{ d.customer?.code }}</span>@if (d.customer?.city) { , {{ d.customer?.city }} } · Owner: {{ d.ownerName || '-' }}</p>
        </div>
        <div>
          @if (canEdit && next) { <button (click)="openMove(next.key)"><app-icon name="check" [size]="18" /> {{ next.label }}</button> }
          @if (auth.can('QUOTATIONS', 'CREATE') && d.enquiry.stage !== 'LOST') {
            <a class="btn ghost" [routerLink]="['/quote/new']" [queryParams]="{ enquiry: d.enquiry.id }"><app-icon name="file" [size]="18" /> New statement</a>
          }
        </div>
      </div>

      <div class="card">
        <ol class="stepper">
          @for (s of flow; track s.key; let i = $index) {
            <li [class.done]="i < pos" [class.cur]="i === pos" [class.lost]="d.enquiry.stage === 'LOST'">
              <span class="dot">{{ i < pos ? '✓' : i + 1 }}</span><span class="small">{{ s.label }}</span>
              @if (stageDate(s.key); as dt) { <span class="muted small">{{ dt | date: 'dd MMM' }}</span> }
            </li>
          }
        </ol>
        @if (pendingStep; as s) { <p class="notice"><a [routerLink]="['/quote', s.id]">{{ s.refNo }}</a> {{ s.text }}</p> }
        @if (d.enquiry.stage === 'LOST') { <p class="error">Lost on {{ d.enquiry.stageDate | date: 'dd MMM yyyy' }}: {{ d.enquiry.lostReason }}</p> }
        @if (canEdit) {
          <div class="row" style="margin-top:10px; justify-content:flex-start">
            <label>Move to stage
              <select #mv (change)="mv.value && openMove(mv.value); mv.value = ''">
                <option value="">Choose a stage</option>
                @for (s of stages; track s.key) { @if (s.key !== d.enquiry.stage && s.key !== 'APPROVAL') { <option [value]="s.key">{{ s.label }}</option> } }
              </select>
            </label>
          </div>
        }
      </div>

      <div>
        <div class="card">
          <div class="card-h"><div><h3>Details</h3></div>@if (canEdit) { <button class="ghost" (click)="openEdit()">Edit</button> }</div>
          <div class="kv">
            <div><small>Customer</small><b><a [routerLink]="['/customers', d.enquiry.customerId]">{{ d.customer?.name }}</a></b><br /><span class="code">{{ d.customer?.code }}</span></div>
            <div><small>Contact</small><b>{{ contactLine || '-' }}</b></div>
            <div><small>Capacity</small><b>{{ d.enquiry.capacity != null ? (d.enquiry.capacity | number: '1.0-2') + ' ' + lineOf(d.enquiry.businessLine).unit : '-' }}</b></div>
            <div><small>Source</small><b>{{ d.enquiry.source || '-' }}</b></div>
            <div><small>Expected value</small><b>{{ d.enquiry.expectedValue != null ? '₹' + (d.enquiry.expectedValue | number: '1.0-0') : '-' }}</b></div>
            <div><small>Next follow-up</small><b [class.error]="followUpDue">{{ d.enquiry.nextFollowUp ? (d.enquiry.nextFollowUp | date: 'dd MMM yyyy') : '-' }}</b></div>
            <div><small>Order</small><b>{{ d.enquiry.orderNo || '-' }}{{ d.enquiry.orderValue != null ? ' · ₹' + (d.enquiry.orderValue | number: '1.0-0') : '' }}</b></div>
            <div><small>Order date</small><b>{{ (d.enquiry.orderDate | date: 'dd MMM yyyy') || '-' }}</b></div>
            <div><small>Delivered</small><b>{{ (d.enquiry.deliveryDate | date: 'dd MMM yyyy') || '-' }}</b></div>
            <div><small>Installed</small><b>{{ (d.enquiry.installationDate | date: 'dd MMM yyyy') || '-' }}</b></div>
            <div><small>Commissioned</small><b>{{ (d.enquiry.commissioningDate | date: 'dd MMM yyyy') || '-' }}</b></div>
            <div><small>Warranty until</small><b>{{ (d.enquiry.warrantyUntil | date: 'dd MMM yyyy') || '-' }}</b></div>
            <div><small>AMC until</small><b>{{ (d.enquiry.amcUntil | date: 'dd MMM yyyy') || '-' }}</b></div>
          </div>
          @if (d.enquiry.notes) { <p class="small" style="white-space:pre-line;margin-top:12px">{{ d.enquiry.notes }}</p> }
          @if (d.enquiry.businessLine === 'SOLAR' && d.enquiry.productIds?.length) {
            <app-solar-items [readonly]="true" [ids]="d.enquiry.productIds!" />
          }
        </div>

        <div class="card">
          <div class="card-h"><div><h3>Documents ({{ d.quotations.length }})</h3><p>Quotations, proforma invoices and tax invoices for this enquiry.</p></div></div>
          @for (q of d.quotations; track q.id) {
            <div class="list-row">
              <a [routerLink]="['/quote', q.id]"><b>{{ q.refNo }}</b></a><span class="badge">{{ typeLabel(q.docType) }}</span>@if (approvalLabel(q); as a) { <span class="badge" [class]="approvalBadge(q)">{{ a }}</span> }<span class="muted small">{{ q.quoteDate | date: 'dd MMM yyyy' }}</span><b>&#8377;{{ q.total | number: '1.0-0' }}</b>
            </div>
          }
          @if (!d.quotations.length) { <p class="muted">No statement yet. "New statement" fills in this customer and links it here.</p> }
        </div>

        @if (auth.can('RENTALS', 'VIEW') && (d.rentals.length || rentable)) {
          <div class="card">
            <div class="card-h"><div><h3>Rental contracts ({{ d.rentals.length }})</h3><p>Gensets given on rent for this enquiry.</p></div>
              @if (rentable && auth.can('RENTALS', 'CREATE')) { <a class="btn" routerLink="/rentals/new" [queryParams]="{ enquiryId: d.enquiry.id, customerId: d.enquiry.customerId }">Create rental contract</a> }</div>
            @for (r of d.rentals; track r.id) {
              <div class="list-row">
                <a [routerLink]="['/rentals', r.id]"><b>{{ r.refNo }}</b></a><span class="badge">{{ r.statusLabel }}</span>
                <span class="muted small">{{ r.gensetCode || 'Genset not chosen' }}{{ r.startDate ? ' · from ' + (r.startDate | date: 'dd MMM yyyy') : '' }}</span>
              </div>
            }
            @if (!d.rentals.length) { <p class="muted">No rental contract yet.</p> }
          </div>
        }
      </div>

      <div class="card">
        <div class="card-h">
          <div><h3>Site photos ({{ d.photos.length }})</h3><p>Photos of the customer's site from the site visit / survey.</p></div>
          @if (canEdit) {
            <label class="filebtn">{{ uploading ? 'Uploading ' + uploadDone + ' of ' + uploadTotal + ' ...' : 'Add photos' }}
              <input type="file" accept="image/*" multiple hidden [disabled]="uploading > 0" (change)="pickPhotos($event)" />
            </label>
          }
        </div>
        <div class="photos">
          @for (p of d.photos; track p.id) {
            <div class="thumb">
              @if (thumbs[p.id]; as src) {
                <button type="button" class="link" (click)="view = p" [attr.aria-label]="'Open photo added by ' + (p.userName || 'unknown')"><img [src]="src" alt="Site photo" /></button>
              } @else { <span class="muted small">Loading ...</span> }
              <span class="muted small">{{ p.at | date: 'dd MMM' }} · {{ p.userName }}</span>
              @if (canEdit) { <button type="button" class="link danger" (click)="removePhoto(p)">Remove</button> }
            </div>
          }
        </div>
        @if (!d.photos.length) { <p class="muted">No site photos yet.</p> }
        @if (photoError) { <p class="error">{{ photoError }}</p> }
      </div>

      <div class="card">
        <div class="card-h"><div><h3>Timeline</h3><p>Calls, visits, notes and every stage change.</p></div></div>
        @if (canEdit) {
          <div class="note-form">
            <div class="seg">
              @for (k of ['CALL', 'VISIT', 'NOTE']; track k) { <button type="button" [class.on]="note.kind === k" (click)="note.kind = k">{{ kindLabel(k) }}</button> }
            </div>
            <textarea rows="2" [(ngModel)]="note.text" placeholder="What happened? e.g. Spoke to purchase manager, wants revised price by Friday"></textarea>
            <div class="toolbar" style="margin:0">
              <label>Date<input type="date" [(ngModel)]="note.date" [max]="todayStr" /></label>
              <label>Next follow-up<input type="date" [(ngModel)]="note.nextFollowUp" /></label>
              <button [disabled]="busy || !note.text.trim()" (click)="addNote()">Add to timeline</button>
            </div>
          </div>
        }
        <ul class="timeline">
          @for (ev of d.events; track ev.id) {
            <li [class]="'k-' + ev.kind.toLowerCase()">
              <span class="badge">{{ kindLabel(ev.kind) }}</span>
              <div><div>{{ ev.text }}</div><span class="muted small">{{ ev.eventDate | date: 'dd MMM yyyy' }} · {{ ev.userName }}</span></div>
            </li>
          }
        </ul>
      </div>
      @if (error) { <p class="error">{{ error }}</p> }
      @if (auth.can('ENQUIRIES', 'DELETE')) { <button class="link danger" (click)="remove()">Delete enquiry</button> }
    }

    @if (mv) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Move to: {{ stageLabel(mv.stage) }}</h3><button class="icon-btn" (click)="mv = null" aria-label="Close"><app-icon name="x" /></button></div>
        <div class="grid">
          <label>Date<input type="date" [(ngModel)]="mv.date" [max]="todayStr" /></label>
          @if (mv.stage === 'ORDER') {
            <label>Order / PO number<input [(ngModel)]="mv.orderNo" /></label>
            <label>Order value (&#8377;)<input type="number" min="0" [(ngModel)]="mv.orderValue" /></label>
          }
          @if (mv.stage === 'COMMISSIONED') {
            <label>Warranty until<input type="date" [(ngModel)]="mv.warrantyUntil" /></label>
            <label>AMC / maintenance contract until<input type="date" [(ngModel)]="mv.amcUntil" /></label>
          }
          @if (mv.stage === 'LOST') { <label class="wide"><span>Why was it lost? <span class="req">*</span></span><input [(ngModel)]="mv.lostReason" placeholder="Price, competitor, project dropped, no response ..." /></label> }
          <label class="wide">Note<textarea rows="2" [(ngModel)]="mv.note"></textarea></label>
          @if (mv.stage === 'SITE_VISIT') {
            <label class="wide">Site photos (you can choose several)
              <input type="file" accept="image/*" multiple (change)="mvFiles = filesOf($event)" />
              @if (mvFiles.length) { <span class="muted small">{{ mvFiles.length }} photo(s) will be added to the enquiry.</span> }
            </label>
          }
        </div>
        @if (formError) { <p class="error">{{ formError }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="move()">Save</button><button class="ghost" (click)="mv = null">Cancel</button></div>
      </div></div>
    }

    @if (view; as v) {
      <div class="modal-bg" (click)="view = null"><div class="modal" (click)="$event.stopPropagation()">
        <div class="modal-h"><h3>Site photo · {{ v.at | date: 'dd MMM yyyy' }} · {{ v.userName }}</h3><button class="icon-btn" (click)="view = null" aria-label="Close"><app-icon name="x" /></button></div>
        <img [src]="thumbs[v.id]" alt="Site photo" style="max-width:100%; max-height:75vh; display:block; margin:0 auto; border-radius:8px" />
      </div></div>
    }

    @if (f) {
      <div class="modal-bg"><div class="modal">
        <div class="modal-h"><h3>Edit enquiry</h3><button class="icon-btn" (click)="f = null" aria-label="Close"><app-icon name="x" /></button></div>
        <span class="lbl">Business line</span>
        <div class="seg" style="margin-bottom:12px">@for (l of lines; track l.key) { <button type="button" [class.on]="f.businessLine === l.key" (click)="f.businessLine = l.key">{{ l.label }}</button> }</div>
        <div class="grid">
          <label class="wide"><span>Requirement <span class="req">*</span></span><input [(ngModel)]="f.title" /></label>
          <label>Capacity ({{ lineOf(f.businessLine).unit }})<input type="number" min="0" [(ngModel)]="f.capacity" /></label>
          <label>Source<select [(ngModel)]="f.source"><option value="">Select</option>@for (s of sources; track s) { <option [value]="s">{{ s }}</option> }</select></label>
          <label>Expected value (&#8377;)<input type="number" min="0" [(ngModel)]="f.expectedValue" /></label>
          <label>Next follow-up<input type="date" [(ngModel)]="f.nextFollowUp" /></label>
          @if (owners.length > 1) { <label>Owner<select [(ngModel)]="f.ownerId">@for (o of owners; track o.id) { <option [ngValue]="o.id">{{ o.name }}</option> }</select></label> }
          <label>Order / PO number<input [(ngModel)]="f.orderNo" /></label>
          <label>Order value (&#8377;)<input type="number" min="0" [(ngModel)]="f.orderValue" /></label>
          <label>Order date<input type="date" [(ngModel)]="f.orderDate" /></label>
          <label>Delivered<input type="date" [(ngModel)]="f.deliveryDate" /></label>
          <label>Installed<input type="date" [(ngModel)]="f.installationDate" /></label>
          <label>Commissioned<input type="date" [(ngModel)]="f.commissioningDate" /></label>
          <label>Warranty until<input type="date" [(ngModel)]="f.warrantyUntil" /></label>
          <label>AMC until<input type="date" [(ngModel)]="f.amcUntil" /></label>
          <label class="wide">Notes<textarea rows="3" [(ngModel)]="f.notes"></textarea></label>
        </div>
        @if (f.businessLine === 'SOLAR') { <app-solar-items [ids]="f.productIds ?? []" (idsChange)="f.productIds = $event" /> }
        @if (formError) { <p class="error">{{ formError }}</p> }
        <div style="margin-top:12px"><button [disabled]="busy" (click)="saveEdit()">Save changes</button><button class="ghost" (click)="f = null">Cancel</button></div>
      </div></div>
    }
  `
})
export class EnquiryDetailComponent implements OnInit {
  private api = inject(Api);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  auth = inject(AuthService);
  lines = LINES; stages = STAGES; sources = SOURCES; lineOf = lineOf;
  flow = STAGES.filter(s => s.key !== 'LOST');
  todayStr = today();
  /** A rental contract can be started from a genset enquiry once the order is in. */
  get rentable() { const e = this.d?.enquiry; return !!e && e.businessLine === 'GENSET' && ['ORDER', 'DELIVERED', 'INSTALLED', 'COMMISSIONED'].includes(e.stage || ''); }
  d: EnquiryDetail | null = null;
  owners: { id: number; name: string }[] = [];
  note = { kind: 'CALL', text: '', date: today(), nextFollowUp: '' as string | null };
  mv: { stage: string; date: string; note: string; lostReason: string; orderNo: string; orderValue: number | null; warrantyUntil: string | null; amcUntil: string | null } | null = null;
  f: Enquiry | null = null;
  error = ''; formError = ''; busy = false;
  /** Picture of each photo, by photo id (fetched with the sign-in token, so a plain image address would not work). */
  thumbs: Record<number, string> = {};
  view: EnquiryPhoto | null = null;
  mvFiles: File[] = [];
  uploading = 0; uploadDone = 0; uploadTotal = 0; photoError = '';

  get canEdit() { return this.auth.can('ENQUIRIES', 'EDIT'); }
  get pos() { return this.d ? (this.d.enquiry.stage === 'LOST' ? -1 : this.flow.findIndex(s => s.key === this.d!.enquiry.stage)) : 0; }
  /** The next stage, as a button. The approval and "Quotation sent" stages are reached from the quotation itself, so they get none. */
  get next() { const p = this.pos, n = p >= 0 && p < this.flow.length - 1 ? this.flow[p + 1] : null; return n?.key === 'APPROVAL' || n?.key === 'QUOTED' ? null : n; }
  /** While the enquiry waits for approval: which quotation needs what. */
  get pendingStep() {
    if (this.d?.enquiry.stage !== 'APPROVAL') return null;
    const q = ['APPROVED', 'SENT_BACK', 'PENDING', 'DRAFT'].map(st => this.d!.quotations.find(x => x.docType === 'QUOTATION' && x.approvalStatus === st)).find(Boolean);
    if (!q) return null;
    const text = { APPROVED: 'is approved. Open it, send it to the customer and mark it as sent.', SENT_BACK: 'was sent back. Open it to see the reason and correct it.',
      PENDING: 'is waiting for approval.', DRAFT: 'is a draft. Open it and send it for approval.' }[q.approvalStatus!];
    return { id: q.id, refNo: q.refNo, text };
  }
  get won() { return !!this.d && isWon(this.d.enquiry.stage); }
  approvalLabel = approvalLabel; approvalBadge = approvalBadge;
  get followUpDue() { return !!this.d?.enquiry.nextFollowUp && this.d.enquiry.nextFollowUp <= today(); }
  get contactLine() { const c = this.d?.customer; return [c?.contactPerson, c?.phone].filter(Boolean).join(' · '); }
  typeLabel(k: string) { return docTypeOf(k).label; }
  kindLabel(k: string) { return KIND[k] ?? k; }
  stageLabel(k: string) { return stageOf(k).label; }
  /** Date a stage was reached, from the timeline (latest move into it). */
  stageDate(key: string) { return this.d?.events.find(e => e.kind === 'STAGE' && e.stage === key)?.eventDate ?? (key === 'NEW' ? this.d?.events.find(e => e.kind === 'CREATED')?.eventDate : null); }

  ngOnInit() {
    this.route.paramMap.subscribe(p => this.load(+p.get('id')!));
    this.api.enquiryOwners().subscribe(o => (this.owners = o));
  }
  load(id: number) { this.api.enquiry(id).subscribe({ next: d => { this.d = d; this.loadThumbs(); }, error: e => (this.error = e.error?.message || 'Could not load the enquiry') }); }

  openMove(stage: string) {
    const e = this.d!.enquiry;
    this.formError = ''; this.mvFiles = [];
    this.mv = { stage, date: today(), note: '', lostReason: '', orderNo: e.orderNo ?? '', orderValue: e.orderValue ?? e.expectedValue ?? null,
      warrantyUntil: e.warrantyUntil ?? null, amcUntil: e.amcUntil ?? null };
  }
  move() {
    if (!this.mv || !this.d) return;
    if (this.mv.stage === 'LOST' && !this.mv.lostReason.trim()) { this.formError = 'Enter why the enquiry was lost.'; return; }
    this.busy = true; this.formError = '';
    this.api.moveEnquiry(this.d.enquiry.id!, this.mv).subscribe({
      next: d => { this.busy = false; this.d = d; this.mv = null; this.uploadPhotos(this.mvFiles); this.mvFiles = []; },
      error: e => { this.busy = false; this.formError = e.error?.message || 'Could not change the stage'; },
    });
  }

  filesOf(ev: Event) { return Array.from((ev.target as HTMLInputElement).files ?? []); }
  pickPhotos(ev: Event) {
    const input = ev.target as HTMLInputElement;
    this.uploadPhotos(this.filesOf(ev));
    input.value = '';   // choosing the same file again must fire "change"
  }
  /** One request per photo, one after another: several phone photos together would pass the upload size limit. */
  uploadPhotos(files: File[]) {
    if (!this.d || !files.length || this.uploading) return;
    const id = this.d.enquiry.id!;
    const failed: string[] = [];
    this.photoError = ''; this.uploading = files.length; this.uploadTotal = files.length; this.uploadDone = 0;
    const step = (i: number) => {
      if (i >= files.length) {
        this.uploading = 0;
        if (failed.length) this.photoError = 'Not added: ' + failed.join('; ');
        return;
      }
      this.uploadDone = i + 1;
      this.api.addEnquiryPhoto(id, files[i]).subscribe({
        next: d => { if (this.d?.enquiry.id === id) { this.d = d; this.loadThumbs(); } step(i + 1); },
        error: e => { failed.push(files[i].name + ' (' + (e.status === 413 ? 'larger than 20 MB' : e.error?.message || 'upload failed') + ')'); step(i + 1); },
      });
    };
    step(0);
  }
  removePhoto(p: EnquiryPhoto) {
    if (!this.d || !confirm('Remove this site photo?')) return;
    this.photoError = '';
    this.api.deleteEnquiryPhoto(this.d.enquiry.id!, p.id).subscribe({
      next: d => { this.d = d; this.loadThumbs(); },
      error: e => (this.photoError = e.error?.message || 'Could not remove the photo'),
    });
  }
  private loadThumbs() {
    const keep = new Set((this.d?.photos ?? []).map(p => p.id));
    for (const id of Object.keys(this.thumbs).map(Number)) if (!keep.has(id)) { URL.revokeObjectURL(this.thumbs[id]); delete this.thumbs[id]; }
    for (const p of this.d?.photos ?? []) {
      if (this.thumbs[p.id]) continue;
      this.api.image(p.imageKey).subscribe({ next: b => (this.thumbs[p.id] = URL.createObjectURL(b)), error: () => { } });
    }
  }

  addNote() {
    if (!this.d) return;
    this.busy = true; this.error = '';
    this.api.addEnquiryNote(this.d.enquiry.id!, { ...this.note, nextFollowUp: this.note.nextFollowUp || null }).subscribe({
      next: d => { this.busy = false; this.d = d; this.note = { kind: this.note.kind, text: '', date: today(), nextFollowUp: '' }; },
      error: e => { this.busy = false; this.error = e.error?.message || 'Could not add the note'; },
    });
  }

  openEdit() {
    const e = this.d!.enquiry;
    this.formError = '';
    this.f = { ...e, source: e.source ?? '', notes: e.notes ?? '' };
  }
  saveEdit() {
    if (!this.f) return;
    if (!this.f.title.trim()) { this.formError = 'Describe the requirement.'; return; }
    this.busy = true; this.formError = '';
    const clean = Object.fromEntries(Object.entries(this.f).map(([k, v]) => [k, v === '' && k !== 'title' && k !== 'notes' && k !== 'source' ? null : v])) as unknown as Enquiry;
    this.api.saveEnquiry(clean).subscribe({
      next: d => { this.busy = false; this.d = d; this.f = null; },
      error: e => { this.busy = false; this.formError = e.error?.message || 'Could not save'; },
    });
  }

  remove() {
    if (!this.d || !confirm(`Delete enquiry ${this.d.enquiry.refNo}? Its statements are kept but no longer linked.`)) return;
    this.api.deleteEnquiry(this.d.enquiry.id!).subscribe({ next: () => this.router.navigate(['/enquiries']), error: e => (this.error = e.error?.message || 'Could not delete') });
  }
}
