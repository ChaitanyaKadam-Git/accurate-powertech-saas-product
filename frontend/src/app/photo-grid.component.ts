import { Component, EventEmitter, Input, OnChanges, OnDestroy, Output, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { Api, PhotoItem } from './api';
import { IconComponent } from './icon.component';

/**
 * A row of photo thumbnails with "add" and "remove". Photos are sent one request each, one after another, because several
 * phone photos together would pass the upload size limit. The parent gives the two server calls; each answer is passed on.
 */
@Component({
    selector: 'photo-grid',
    imports: [DatePipe, FormsModule, IconComponent],
    template: `
    @if (canEdit) {
      <div class="add">
        @if (withCaption) { <label class="cap">Caption for the next photo(s)<input [(ngModel)]="caption" maxlength="255" placeholder="e.g. Hour meter, fuel gauge, left side" /></label> }
        <label class="filebtn">{{ uploading ? 'Uploading ' + done + ' of ' + total + ' ...' : addLabel }}
          <input type="file" accept="image/*" multiple hidden [disabled]="uploading" (change)="pick($event)" />
        </label>
      </div>
    }
    <div class="photos">
      @for (p of photos; track p.id) {
        <div class="thumb">
          @if (thumbs[p.id]; as src) {
            <button type="button" class="link" (click)="view = p" [attr.aria-label]="'Open photo ' + (p.caption || '')"><img [src]="src" [alt]="p.caption || 'Photo'" /></button>
          } @else { <span class="muted small">Loading ...</span> }
          @if (p.caption) { <span class="small cap-text" [title]="p.caption">{{ p.caption }}</span> }
          @if (canEdit) { <button type="button" class="link danger" (click)="remove(p)">Remove</button> }
        </div>
      }
    </div>
    @if (!photos.length) { <p class="muted">{{ emptyText }}</p> }
    @if (error) { <p class="error">{{ error }}</p> }
    @if (view; as v) {
      <div class="modal-bg" (click)="view = null"><div class="modal lg" (click)="$event.stopPropagation()">
        <div class="modal-h"><h3>{{ v.caption || 'Photo' }} · {{ v.at | date: 'dd MMM yyyy, HH:mm' }}{{ v.userName ? ' · ' + v.userName : '' }}</h3>
          <button class="icon-btn" (click)="view = null" aria-label="Close"><app-icon name="x" /></button></div>
        <img [src]="thumbs[v.id]" [alt]="v.caption || 'Photo'" style="max-width:100%; max-height:75vh; display:block; margin:0 auto; border-radius:8px" />
      </div></div>
    }
  `,
    styles: [`
      .add { display:flex; flex-wrap:wrap; gap:12px; align-items:flex-end; margin-bottom:12px; }
      .cap { flex:1 1 220px; margin:0; }
      .cap-text { max-width:90px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
    `]
})
export class PhotoGridComponent implements OnChanges, OnDestroy {
  private api = inject(Api);
  @Input() photos: PhotoItem[] = [];
  @Input() canEdit = false;
  @Input() withCaption = false;
  @Input() addLabel = 'Add photos';
  @Input() emptyText = 'No photos yet.';
  @Input() uploader!: (file: File, caption: string) => Observable<unknown>;
  @Input() remover!: (photoId: number) => Observable<unknown>;
  @Output() changed = new EventEmitter<any>();

  thumbs: Record<number, string> = {};
  view: PhotoItem | null = null;
  caption = ''; error = '';
  uploading = false; done = 0; total = 0;

  ngOnChanges() {
    const keep = new Set(this.photos.map(p => p.id));
    for (const id of Object.keys(this.thumbs).map(Number)) if (!keep.has(id)) { URL.revokeObjectURL(this.thumbs[id]); delete this.thumbs[id]; }
    for (const p of this.photos) {
      if (this.thumbs[p.id]) continue;
      this.api.image(p.imageKey).subscribe({ next: b => (this.thumbs[p.id] = URL.createObjectURL(b)), error: () => { } });
    }
  }
  ngOnDestroy() { Object.values(this.thumbs).forEach(u => URL.revokeObjectURL(u)); }

  pick(ev: Event) {
    const input = ev.target as HTMLInputElement;
    const files = Array.from(input.files ?? []);
    input.value = '';   // choosing the same file again must fire "change"
    if (!files.length || this.uploading) return;
    const failed: string[] = [];
    const caption = this.caption.trim();
    this.error = ''; this.uploading = true; this.total = files.length; this.done = 0;
    const step = (i: number) => {
      if (i >= files.length) {
        this.uploading = false;
        if (failed.length) this.error = 'Not added: ' + failed.join('; '); else this.caption = '';
        return;
      }
      this.done = i + 1;
      this.uploader(files[i], caption).subscribe({
        next: r => { this.changed.emit(r); step(i + 1); },
        error: e => { failed.push(files[i].name + ' (' + (e.status === 413 ? 'larger than 20 MB' : e.error?.message || 'upload failed') + ')'); step(i + 1); },
      });
    };
    step(0);
  }

  remove(p: PhotoItem) {
    if (!confirm('Remove this photo?')) return;
    this.error = '';
    this.remover(p.id).subscribe({ next: r => this.changed.emit(r), error: e => (this.error = e.error?.message || 'Could not remove the photo') });
  }
}
