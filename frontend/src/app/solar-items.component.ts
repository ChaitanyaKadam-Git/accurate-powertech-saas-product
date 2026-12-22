import { Component, EventEmitter, Input, OnInit, Output, inject } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Api, Product, lineOf } from './api';

/** Search and pick solar capacity items (Solar products) for an enquiry. With readonly it only lists the chosen ones. */
@Component({
    selector: 'app-solar-items',
    imports: [FormsModule, DecimalPipe],
    template: `
    <div style="margin-top:12px">
      <span class="lbl">Solar items / Solar capacity</span>
      @if (loading) { <p class="muted">Loading solar items ...</p> }
      @else if (error) { <p class="error">{{ error }} <button type="button" class="link" (click)="load()">Try again</button></p> }
      @else {
        @if (!readonly) {
          @if (!available.length) { <p class="muted">No solar products are available. Add them under Masters &gt; Products.</p> }
          @else {
            <input [(ngModel)]="q" [ngModelOptions]="{ standalone: true }" (focus)="open = true" (input)="open = true"
                   (keydown.escape)="open = false" placeholder="Search capacity or name, e.g. 10" aria-label="Search solar items" />
            @if (open) {
              <div style="max-height:200px;overflow:auto;margin-top:6px">
                @for (p of matches; track p.id) {
                  <button type="button" class="list-row" style="width:100%;color:inherit;background:var(--surface);border:1px solid var(--line)" (click)="add(p)">
                    <span>{{ p.name }}</span><span class="muted small">{{ p.capacity }} {{ unit }}</span></button>
                } @empty { <p class="muted">No matching item.</p> }
              </div>
            }
          }
        }
        <span class="lbl" style="margin-top:8px">Statement items ({{ chosen.length }})</span>
        @for (p of chosen; track p.id) {
          <div class="list-row">
            <span><b>{{ p.name }}</b>@if (!p.active) { <span class="badge off">Inactive</span> }<br />
              <span class="muted small">{{ p.capacity != null ? p.capacity + ' ' + unit : '' }} · GST {{ p.gstPercent ?? defaultGst }}%</span></span>
            <span>@if (p.total) { &#8377;{{ p.total | number: '1.2-2' }} } @else { <span class="badge warn">Price not set</span> }</span>
            @if (!readonly) { <button type="button" class="link danger" (click)="remove(p)">Remove</button> }
          </div>
        } @empty { <p class="muted">No solar item selected.</p> }
      }
    </div>
  `
})
export class SolarItemsComponent implements OnInit {
  private api = inject(Api);
  @Input() ids: number[] = [];
  @Input() readonly = false;
  @Output() idsChange = new EventEmitter<number[]>();
  unit = lineOf('SOLAR').unit; defaultGst = lineOf('SOLAR').gst;
  products: Product[] = [];
  q = ''; open = false; loading = true; error = '';

  get available() { return this.products.filter(p => p.active); }
  get matches() {
    const q = this.q.trim().toLowerCase().replace(/\s*kwp$/, '');
    return this.available.filter(p => !this.ids.includes(p.id!) &&
      (!q || String(p.capacity ?? '').startsWith(q) || p.name.toLowerCase().includes(q)));
  }
  get chosen() { return this.products.filter(p => this.ids.includes(p.id!)); }

  ngOnInit() { this.load(); }
  load() {
    this.loading = true; this.error = '';
    this.api.products('SOLAR').subscribe({
      next: r => { this.products = [...r].sort((a, b) => (a.capacity ?? Infinity) - (b.capacity ?? Infinity) || a.name.localeCompare(b.name)); this.loading = false; },
      error: e => { this.loading = false; this.error = e.error?.message || 'Could not load solar items.'; },
    });
  }
  add(p: Product) { this.q = ''; this.open = false; if (!this.ids.includes(p.id!)) this.idsChange.emit([...this.ids, p.id!]); }
  remove(p: Product) { this.idsChange.emit(this.ids.filter(i => i !== p.id)); }
}
