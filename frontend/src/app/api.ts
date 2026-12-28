import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';

export interface Item {
  equipment: string; specification: string; make: string; uom: string; hsn?: string | null;
  qty: number; unitPrice: number; imageKey: string | null;
}
/** Business lines: each has its own standard text, capacity unit, default GST and PDF wording (server: BusinessLine). */
export const LINES = [
  { key: 'SOLAR', label: 'Solar EPC', unit: 'kWp', gst: 8.9, capacity: 30 },
  { key: 'GENSET', label: 'Genset', unit: 'kVA', gst: 18, capacity: 62.5 },
] as const;
export type LineKey = typeof LINES[number]['key'];
export const lineOf = (k?: string | null) => LINES.find(l => l.key === k) ?? LINES[0];

/** Document types (server: DocType). */
export const DOC_TYPES = [
  { key: 'QUOTATION', label: 'Quotation', prefix: 'QTN' },
  { key: 'PROFORMA', label: 'Proforma invoice', prefix: 'PI' },
  { key: 'INVOICE', label: 'Tax invoice', prefix: 'INV' },
] as const;
export const docTypeOf = (k?: string | null) => DOC_TYPES.find(t => t.key === k) ?? DOC_TYPES[0];
/** Proforma and tax invoices are built but switched off for now: only quotations show in the app. */
export const INVOICES_ENABLED = false;
export const VISIBLE_DOC_TYPES = INVOICES_ENABLED ? DOC_TYPES : DOC_TYPES.filter(t => t.key === 'QUOTATION');

export interface TemplateSection { id?: number; position?: number; kind: string; title: string; content: string; style: string; visible: boolean; }
export interface DocTemplate {
  id?: number; docType: string; businessLine: string; name: string; isDefault: boolean; active: boolean; pdfTitle: string;
  showCover: boolean; showLetter: boolean; letterText?: string | null; showPrices: boolean; description: string; sections: TemplateSection[]; updatedAt?: string;
}

/** Customer flow stages, in order (server: EnquiryStage). */
export const STAGES = [
  { key: 'NEW', label: 'New enquiry' },
  { key: 'SITE_VISIT', label: 'Site visit / survey' },
  { key: 'APPROVAL', label: 'Waiting for approval' },
  { key: 'QUOTED', label: 'Quotation sent' },
  { key: 'NEGOTIATION', label: 'Negotiation' },
  { key: 'ORDER', label: 'Order received' },
  { key: 'DELIVERED', label: 'Delivered' },
  { key: 'INSTALLED', label: 'Installed' },
  { key: 'COMMISSIONED', label: 'Commissioned' },
  { key: 'LOST', label: 'Lost' },
] as const;
export const stageOf = (k?: string | null) => STAGES.find(s => s.key === k) ?? STAGES[0];
/** Won: the order is in (or the work is further along). */
export const isWon = (k?: string | null) => k !== 'LOST' && STAGES.findIndex(s => s.key === k) >= STAGES.findIndex(s => s.key === 'ORDER');

/** Approval step of a quotation (server: ApprovalStatus). Proforma and tax invoices have none. */
export interface Approval { docType?: string; approvalStatus?: 'DRAFT' | 'PENDING' | 'SENT_BACK' | 'APPROVED' | null; sentAt?: string | null; }
const APPROVAL = { DRAFT: ['Draft', ''], PENDING: ['Waiting for approval', 'warn'], SENT_BACK: ['Sent back', 'off'], APPROVED: ['Approved', 'ok'] };
export const approvalLabel = (q: Approval) => !q.approvalStatus ? '' : q.sentAt ? 'Sent to customer' : APPROVAL[q.approvalStatus][0];
export const approvalBadge = (q: Approval) => q.approvalStatus ? APPROVAL[q.approvalStatus][1] : '';
/** The final PDF exists only for an approved quotation. */
export const isUnapproved = (q: Approval) => (q.docType || 'QUOTATION') === 'QUOTATION' && q.approvalStatus !== 'APPROVED';
export const SOURCES = ['Website', 'Phone call', 'Email', 'Referral', 'Repeat customer', 'Walk-in', 'Tender', 'Exhibition', 'Other'];

export interface Enquiry {
  id?: number; refNo?: string; businessLine: string; customerId: number | null; title: string; capacity: number | null; source: string;
  productIds?: number[]; ownerId: number | null; stage?: string; stageDate?: string; expectedValue: number | null; nextFollowUp: string | null; lostReason?: string | null;
  orderNo?: string | null; orderDate?: string | null; orderValue?: number | null; deliveryDate?: string | null; installationDate?: string | null;
  commissioningDate?: string | null; warrantyUntil?: string | null; amcUntil?: string | null; notes: string; createdAt?: string; updatedAt?: string;
}
export interface EnquiryRow {
  id: number; refNo: string; businessLine: string; customerId: number; customerCode: string | null; customerName: string; city: string | null; title: string;
  capacity: number | null; source: string | null; ownerId: number | null; ownerName: string | null; stage: string; stageLabel: string;
  stageDate: string | null; expectedValue: number | null; nextFollowUp: string | null; orderValue: number | null; quotationCount: number; updatedAt: string;
}
export interface EnquiryEvent { id: number; kind: string; stage: string | null; eventDate: string; text: string; userName: string; at: string; }
export interface EnquiryPhoto { id: number; imageKey: string; userName: string | null; at: string; }
export interface EnquiryDetail {
  enquiry: Enquiry; customer: Customer | null; ownerName: string | null; stageLabel: string; events: EnquiryEvent[];
  quotations: ({ id: number; docType: string; refNo: string; quoteDate: string; total: number } & Approval)[];
  photos: EnquiryPhoto[];
  rentals: { id: number; refNo: string; status: string; statusLabel: string; gensetCode: string | null; startDate: string | null }[];
}
export interface EnquiryStats { byStage: Record<string, number>; openValue: number; wonValueThisYear: number; wonThisYear: number; lostThisYear: number; followUps: EnquiryRow[]; }
export interface CustomerHistory { customer: Customer; enquiryIds: number[]; statements: { id: number; refNo: string; businessLine: string; quoteDate: string; total: number; enquiryId: number | null }[]; }

export interface QSection {
  id?: number; position?: number; kind: string; title: string; content: string; style: string;
  visible: boolean; imageColumns: number; imageKeys: string[];
}
export interface Quote extends Approval {
  readonly submittedAt?: string | null; readonly submittedByName?: string | null; readonly decidedAt?: string | null; readonly decidedByName?: string | null; readonly decisionNote?: string | null;
  id?: number; sourceId?: number | null; poNo?: string; dueDate?: string | null; templateId?: number | null; pdfTitle?: string; showCover?: boolean; showLetter?: boolean; letterText?: string | null;
  businessLine: string; enquiryId?: number | null; customerId?: number | null; refNo: string; quoteDate: string; clientName: string; clientAddress: string;
  contactPerson: string; phone: string; projectLocation: string; capacityKw: number; gstPercent: number;
  showItemPrices: boolean; sections: QSection[];
  coverImageKey: string; signatoryName: string; signatoryTitle: string; signatoryPhone: string; signatoryEmail: string;
  items: Item[];
}
export interface Summary extends Approval { submittedAt?: string | null; submittedByName?: string | null; id: number; docType: string; sourceId?: number | null; businessLine: string; enquiryId?: number | null; customerId?: number | null; customerCode?: string | null; refNo: string; clientName: string; projectLocation: string; quoteDate: string; total: number; createdBy: string; rental?: boolean;
  rentalBillId?: number | null; settled?: number | null; balance?: number | null; payStatus?: string | null; }
export interface Section { id: number; sectionKey: string; businessLine?: string; title: string; content: string; }
export interface Company {
  companyName: string; address: string; logoKey: string | null; coverImageKey: string | null; diagramImageKey: string | null;
  signatoryName: string; signatoryTitle: string; signatoryPhone: string; signatoryEmail: string; gstin?: string;
  rentGstPercent?: number | null; rentSacCode?: string | null; invoiceCreditDays?: number | null; duesFromDate?: string | null;
}
export interface Customer {
  id?: number; code?: string; name: string; contactPerson: string; phone: string; email: string; gstin: string;
  address: string; city: string; notes: string; createdAt?: string; updatedAt?: string;
}
/** Masters > Parts. businessLine is SOLAR, GENSET or BOTH. */
export interface Part {
  id?: number; name: string; category: string; businessLine: string; specification: string; make: string; uom: string;
  unitPrice: number; hsnCode: string; imageKey: string | null; active: boolean; updatedAt?: string; usedIn?: number;
}
export interface PartImportRow { row: number; name: string; make: string | null; category: string | null; uom: string | null; unitPrice: number; line: string; status: 'NEW' | 'UPDATE' | 'ERROR'; errors: string[]; }
export interface PartImportReport { committed: boolean; update: boolean; total: number; newCount: number; updateCount: number; invalid: number; created: number; updated: number; rows: PartImportRow[]; }
/** Masters > Genset fleet: one row per physical genset the company owns. status and hourMeter are written by the server. */
export interface Genset {
  id?: number; code: string; serialNo: string | null; make: string | null; model: string | null; kva: number | null; phase: string;
  tankLitres: number | null; yearOfManufacture: number | null; hourMeter?: number | null; status?: string; statusLabel?: string;
  location: string | null; productId?: number | null; notes: string | null; active: boolean; createdAt?: string; updatedAt?: string;
}
export interface GensetContractRef { id: number; refNo: string; status: string; statusLabel: string; customerName: string; startDate: string | null; expectedEndDate: string | null; }
export interface GensetDetail { genset: Genset; currentContract: GensetContractRef | null; pastContracts: GensetContractRef[]; }
export interface GensetImportRow { row: number; code: string | null; kva: number | null; status: 'NEW' | 'UPDATE' | 'INVALID'; reason: string | null; }
export interface GensetImportReport { committed: boolean; total: number; newCount: number; updateCount: number; invalid: number; created: number; updated: number; rows: GensetImportRow[]; }
/** Genset statuses. "manual" ones can be set by hand; Reserved and On rent are set only by a rental contract. */
export const GENSET_STATUSES = [
  { key: 'AVAILABLE', label: 'Available', manual: true, tone: 'green' },
  { key: 'RESERVED', label: 'Reserved', manual: false, tone: 'violet' },
  { key: 'ON_RENT', label: 'On rent', manual: false, tone: 'blue' },
  { key: 'IN_SERVICE', label: 'In service', manual: true, tone: 'amber' },
  { key: 'BREAKDOWN', label: 'Breakdown', manual: true, tone: 'red' },
];
/** Workspace > Rental contracts: one genset on rent to one customer. */
export interface RentalContract {
  id?: number; refNo?: string; customerId: number | null; enquiryId?: number | null; quotationId?: number | null; gensetId: number | null;
  siteAddress: string | null; siteContact: string | null; sitePhone: string | null; startDate: string | null; expectedEndDate: string | null;
  rentBasis: string; rentAmount: number | null; hoursIncluded: number | null; extraHourRate: number | null; fuelBy: string;
  depositRequired: number | null; transportCharge: number | null; operatorCharge: number | null; signedOn: string | null; notes: string | null;
  status?: string; openingEntry?: boolean; overrideReason?: string | null; overrideBy?: string | null; createdAt?: string; updatedAt?: string;
  openingHourMeter?: number | null; billedUpTo?: string | null; billedUpToMeter?: number | null;
}
export interface RentalRow {
  id: number; refNo: string; status: string; statusLabel: string; customerId: number; customerName: string; gensetId: number | null;
  gensetCode: string | null; kva: number | null; startDate: string | null; expectedEndDate: string | null; rentBasis: string; rentAmount: number;
  depositRequired: number; depositHeld: number;
}
export interface DepositEntry { id: number; type: string; amount: number; entryDate: string; mode: string | null; reference: string | null; note: string | null; userName: string | null; at: string; }
export interface PhotoItem { id: number; imageKey: string; caption?: string | null; userName: string | null; at: string; }
export interface HandoverLine { item: string; ok: boolean | null; remark: string; }
export interface Handover {
  id?: number; kind?: string; at: string | null; hourMeter: number | null; fuelPercent: number | null; checklist: HandoverLine[];
  receivedBy: string | null; receivedPhone: string | null; vehicleNo: string | null; challanNo: string | null; notes: string | null;
  completed?: boolean; completedAt?: string | null; openingEntry?: boolean; userId?: number; userName?: string | null; photos?: PhotoItem[];
}
export interface RentalDetail {
  contract: RentalContract; customer: Customer | null; genset: Genset | null; statusLabel: string; depositHeld: number; deposits: DepositEntry[];
  dispatch: Handover | null; returned: Handover | null; photos: PhotoItem[]; quotationRef: { id: number; refNo: string } | null;
  enquiryRef: { id: number; refNo: string } | null; actions: string[];
  readings: Reading[]; fuelEntries: FuelEntry[]; bills: BillSummary[];
}
/** A hour-meter reading taken at the customer's site. locked: a final bill was worked out from it. */
export interface Reading {
  id: number; takenAt: string; hourMeter: number; fuelPercent: number | null; imageKey: string | null; note: string | null; meterChange: boolean;
  oldMeterFinal: number | null; meterChangeReason: string | null; userId: number | null; userName: string | null; hoursSincePrevious: number | null; locked: boolean;
}
export interface ReadingIn { takenAt: string; hourMeter: number | null; fuelPercent: number | null; note: string; meterChange: boolean; oldMeterFinal: number | null; meterChangeReason: string; }
/** Diesel we filled on a contract where we supply it. locked: already charged on a final bill. */
export interface FuelEntry { id: number; entryDate: string; litres: number; rate: number; amount: number; note: string | null; imageKey: string | null; userId: number | null; userName: string | null; locked: boolean; }
export interface InvoiceRef { id: number; refNo: string; }
/** One rent bill in a list. balance and payStatus are those of its tax invoice, once it has one. */
export interface BillSummary {
  id: number; contractId: number; contractRef: string; customerName: string; gensetCode: string | null; periodFrom: string; periodTo: string; finalBill: boolean;
  status: string; subtotal: number; total: number; missingReading: boolean; invoice: InvoiceRef | null; balance: number | null; payStatus: string | null;
}
export interface BillLine { id: number; position: number; kind: string; description: string; qty: number; uom: string | null; rate: number | null; amount: number; fuelEntryId: number | null; }
export interface Bill {
  id: number; contractId: number; periodFrom: string; periodTo: string; finalBill: boolean; status: string; usageFrom: string | null; usageTo: string | null;
  openingMeter: number | null; closingMeter: number | null; hoursRun: number | null; hoursIncluded: number | null; extraHours: number | null;
  lateReadingReason: string | null; creditPreview: number | null; invoiceId: number | null; subtotal: number; finalisedBy: string | null; finalisedAt: string | null;
}
export interface BillView {
  bill: Bill; lines: BillLine[]; contractRef: string; contractId: number; customerName: string; gensetLabel: string; missingReading: string | null;
  gstPercent: number; gst: number; total: number; invoice: InvoiceRef | null; actions: string[];
}
export interface BillLineIn { description: string; qty: number | null; uom: string; rate: number | null; }
/** What is settled on a tax invoice. status: UNPAID, PART, PAID, or CREDIT when the customer is owed money on it. */
export interface InvoiceMoney { total: number; settled: number; balance: number; status: string; daysOverdue: number; }
export interface InvoicePayment {
  id: number; quotationId: number; customerId: number | null; payDate: string; amount: number; tdsAmount: number; mode: string | null; reference: string | null;
  note: string | null; source: string; userName: string | null; createdAt: string;
}
export interface InvoiceLedger {
  invoiceId: number; refNo: string; date: string; dueDate: string | null; customerId: number | null; clientName: string; rentInvoice: boolean; money: InvoiceMoney;
  payments: InvoicePayment[];
}
export interface PaymentIn { date: string | null; amount: number | null; tdsAmount: number | null; mode: string; reference: string; note: string; }
export interface PaymentRow {
  id: number; invoiceId: number; invoiceRef: string; rentInvoice: boolean; customerId: number | null; customerName: string; date: string; amount: number;
  tdsAmount: number; mode: string | null; reference: string | null; note: string | null; source: string; userName: string | null;
}
export interface DueRow {
  invoiceId: number; refNo: string; date: string; dueDate: string | null; customerId: number | null; customerName: string; billId: number | null; contractId: number | null;
  contractRef: string | null; rentInvoice: boolean; total: number; settled: number; balance: number; daysOverdue: number;
}
export interface Dues {
  rows: DueRow[]; totalBalance: number; credit: number; duesFromDate: string | null;
  buckets: { notDue: number; d1_30: number; d31_60: number; d61_90: number; over90: number };
}
export interface BillingContractRef { contractId: number; contractRef: string; customerName: string; gensetCode: string; lastReading: string | null; days: number | null; }
export interface BillingTodo { drafts: BillSummary[]; readingsOverdue: BillingContractRef[]; billingStartMissing: BillingContractRef[]; }
export interface BillingTiles { draftBills: number; overdueAmount: number; readingsOverdue: number; }
export interface StatementLine { date: string; kind: string; ref: string; description: string; debit: number | null; credit: number | null; tds: number | null; balance: number; }
export interface CustomerStatement { customerId: number; customerName: string; from: string; to: string; opening: number; rows: StatementLine[]; closing: number; depositHeld: number; }
export interface RentInvoice {
  id: number; refNo: string; date: string; dueDate: string | null; customerId: number | null; clientName: string; projectLocation: string | null; gstPercent: number;
  subtotal: number; gst: number; total: number; billId: number; contractId: number | null; contractRef: string | null;
  items: { description: string; detail: string | null; sac: string | null; qty: number; uom: string | null; rate: number; amount: number }[];
}
export const PAY_MODES = ['Bank transfer', 'UPI', 'Cheque', 'Cash'];
export function payBadge(status?: string | null) { return status === 'PAID' ? 'ok' : status === 'PART' ? 'warn' : status === 'CREDIT' ? 'info' : status === 'UNPAID' ? 'off' : ''; }
export function payLabel(status?: string | null) { return status === 'PAID' ? 'Paid' : status === 'PART' ? 'Part paid' : status === 'CREDIT' ? 'In credit' : status === 'UNPAID' ? 'Unpaid' : ''; }
export function payEntryLabel(source: string) { return source === 'DEPOSIT' ? 'From deposit' : source === 'RENT_CREDIT' ? 'Rent credit' : source === 'REFUND' ? 'Refund' : 'Payment'; }
/** "1-31 Dec 2026" or "16 Dec 2026 - 15 Jan 2027". */
export function periodLabel(from: string, to: string) {
  const f = new Date(from + 'T00:00:00'), t = new Date(to + 'T00:00:00'), m = (d: Date) => d.toLocaleString('en-GB', { month: 'short' });
  if (f.getFullYear() === t.getFullYear() && f.getMonth() === t.getMonth()) return (f.getDate() === t.getDate() ? `${f.getDate()}` : `${f.getDate()}-${t.getDate()}`) + ` ${m(t)} ${t.getFullYear()}`;
  return `${f.getDate()} ${m(f)} ${f.getFullYear()} - ${t.getDate()} ${m(t)} ${t.getFullYear()}`;
}
export const RENTAL_STATUSES = [
  { key: 'DRAFT', label: 'Draft' }, { key: 'CONFIRMED', label: 'Confirmed' }, { key: 'ON_RENT', label: 'On rent' },
  { key: 'RETURNED', label: 'Returned' }, { key: 'CLOSED', label: 'Closed' }, { key: 'CANCELLED', label: 'Cancelled' },
];
export function rentalBadge(status?: string) { return status === 'ON_RENT' ? 'info' : status === 'CONFIRMED' ? 'warn' : status === 'CLOSED' ? 'ok' : status === 'CANCELLED' ? 'off' : ''; }

/** A product's part: the master part (read-only values) and the quantity. */
export interface ProductPart {
  id?: number; partId: number | null; qty: number;
  name?: string; category?: string; specification?: string; make?: string; uom?: string; hsn?: string | null; unitPrice?: number; imageKey?: string | null; amount?: number; partActive?: boolean;
}
export interface Product {
  id?: number; businessLine: string; name: string; code: string; capacity: number | null; description: string; active: boolean;
  gstPercent?: number | null; parts: ProductPart[]; total?: number; createdAt?: string; updatedAt?: string;
}
export interface CatalogEntry { equipment: string; specification: string; make: string; uom: string; unitPrice: number; imageKey: string | null; }

export interface DashStats {
  thisMonthCount: number; thisMonthValue: number; totalCount: number; totalValue: number; clients: number;
  months: { label: string; total: number; count: number }[];
  recent: { id: number; refNo: string; clientName: string; projectLocation: string; quoteDate: string; total: number }[];
}

// ---------- administration ----------
export interface ModuleInfo { key: string; label: string; group: string; adminOnly: boolean; ready: boolean; rights: string[]; }
export interface RoleDto { id: number; name: string; description: string; systemRole: boolean; adminRole: boolean; quotationScope: string; rights: string[]; userCount: number; }
export interface UserDto {
  id: number; name: string; email: string; mobile: string; designation: string; department: string;
  roleId: number; roleName: string; admin: boolean; active: boolean; mustChangePassword: boolean;
  createdAt: string; lastLoginAt: string; grantCount: number; revokeCount: number; permissionCount: number;
}
export interface UserDetail { user: UserDto; rolePermissions: string[]; permissions: string[]; grants: string[]; revokes: string[]; }
export interface UserSave { name: string; email: string; mobile: string; designation: string; department: string; roleId: number | null; }
export interface ImportRow { row: number; name: string; email: string; mobile: string; designation: string; department: string; role: string; errors: string[]; tempPassword: string | null; }
export interface ImportReport { committed: boolean; total: number; valid: number; invalid: number; created: number; rows: ImportRow[]; }
export interface AuditRow { id: number; userId: number; userName: string; module: string; action: string; entityType: string; entityId: string; detail: string; ip: string; at: string; }
export interface SessionRow { id: number; userId: number; userName: string; userEmail: string; portal: string; signedInAt: string; signedOutAt: string | null; signOutReason: string | null; ip: string; userAgent: string; }
export interface PageOut<T> { items: T[]; total: number; page: number; size: number; }
export interface Overview { users: number; activeUsers: number; admins: number; roles: number; signInsToday: number; actionsToday: number; recent: AuditRow[]; }
export interface ActivityFilter { userId?: number | null; module?: string; action?: string; q?: string; from?: string; to?: string; }

@Injectable({ providedIn: 'root' })
export class Api {
  private http = inject(HttpClient);

  dashboard() { return this.http.get<DashStats>('/api/dashboard'); }
  list() { return this.http.get<Summary[]>('/api/quotations'); }
  get(id: number) { return this.http.get<Quote>(`/api/quotations/${id}`); }
  /** submit: also sends it for approval (approved at once for someone who may approve). */
  save(q: Quote, submit = false) {
    const params: Record<string, string> = submit ? { submit: 'true' } : {};
    return q.id ? this.http.put<Quote>(`/api/quotations/${q.id}`, q, { params }) : this.http.post<Quote>('/api/quotations', q, { params });
  }
  /** submittedAt is the version on the screen: the server refuses when a newer one was submitted meanwhile. */
  approve(id: number, submittedAt?: string | null) { return this.http.post<Quote>(`/api/quotations/${id}/approve`, { submittedAt }); }
  sendBack(id: number, reason: string, submittedAt?: string | null) { return this.http.post<Quote>(`/api/quotations/${id}/send-back`, { reason, submittedAt }); }
  markSent(id: number) { return this.http.post<Quote>(`/api/quotations/${id}/sent`, {}); }
  remove(id: number) { return this.http.delete(`/api/quotations/${id}`); }
  convert(id: number, type: string) { return this.http.post<Quote>(`/api/quotations/${id}/convert`, {}, { params: { type } }); }
  clone(id: number) { return this.http.post<Quote>(`/api/quotations/${id}/clone`, {}); }

  upload(file: File) {
    const fd = new FormData();
    fd.append('file', file);
    return this.http.post<{ key: string }>('/api/files', fd);
  }
  image(key: string) { return this.http.get('/api/files', { params: { key }, responseType: 'blob' }); }

  sections(line: string) { return this.http.get<Section[]>('/api/sections', { params: { line } }); }
  saveSections(line: string, s: Section[]) { return this.http.put<Section[]>('/api/sections', s, { params: { line } }); }
  resetSections(line: string) { return this.http.post<Section[]>('/api/sections/reset', {}, { params: { line } }); }

  template(line: string, type = 'QUOTATION', templateId?: number | null) {
    const params: Record<string, string> = { line, type };
    if (templateId) params['templateId'] = String(templateId);
    return this.http.get<QSection[]>('/api/quotations/template', { params });
  }
  templates(type?: string, line?: string) {
    const params: Record<string, string> = {};
    if (type) params['type'] = type;
    if (line) params['line'] = line;
    return this.http.get<DocTemplate[]>('/api/templates', { params });
  }
  /** The built-in cover letter per business line. */
  letters() { return this.http.get<Record<string, string>>('/api/templates/letters'); }
  saveTemplate(t: DocTemplate) { return t.id ? this.http.put<DocTemplate>(`/api/templates/${t.id}`, t) : this.http.post<DocTemplate>('/api/templates', t); }
  cloneTemplate(id: number) { return this.http.post<DocTemplate>(`/api/templates/${id}/clone`, {}); }
  deleteTemplate(id: number) { return this.http.delete(`/api/templates/${id}`); }
  addSection(line: string, title: string, content: string) { return this.http.post<Section>('/api/sections', { title, content }, { params: { line } }); }
  deleteSection(id: number) { return this.http.delete(`/api/sections/${id}`); }

  account() { return this.http.get<{ email: string }>('/api/account'); }
  changeEmail(newEmail: string, currentPassword: string) { return this.http.put<{ email: string }>('/api/account/email', { newEmail, currentPassword }); }
  changePassword(currentPassword: string, newPassword: string) { return this.http.put('/api/account/password', { currentPassword, newPassword }); }

  company() { return this.http.get<Company>('/api/company'); }
  saveCompany(c: Company) { return this.http.put<Company>('/api/company', c); }
  catalog() { return this.http.get<CatalogEntry[]>('/api/catalog'); }

  enquiries(params: Record<string, string> = {}) { return this.http.get<EnquiryRow[]>('/api/enquiries', { params }); }
  enquiry(id: number) { return this.http.get<EnquiryDetail>(`/api/enquiries/${id}`); }
  enquiryStats() { return this.http.get<EnquiryStats>('/api/enquiries/stats'); }
  enquiryOwners() { return this.http.get<{ id: number; name: string }[]>('/api/enquiries/owners'); }
  saveEnquiry(e: Enquiry) { return e.id ? this.http.put<EnquiryDetail>(`/api/enquiries/${e.id}`, e) : this.http.post<EnquiryDetail>('/api/enquiries', e); }
  moveEnquiry(id: number, body: { stage: string; date?: string | null; note?: string; lostReason?: string; orderNo?: string; orderValue?: number | null; warrantyUntil?: string | null; amcUntil?: string | null }) {
    return this.http.post<EnquiryDetail>(`/api/enquiries/${id}/stage`, body);
  }
  addEnquiryNote(id: number, body: { kind: string; date?: string | null; text: string; nextFollowUp?: string | null }) { return this.http.post<EnquiryDetail>(`/api/enquiries/${id}/events`, body); }
  addEnquiryPhoto(id: number, file: File) {
    const fd = new FormData();
    fd.append('file', file);
    return this.http.post<EnquiryDetail>(`/api/enquiries/${id}/photos`, fd);
  }
  deleteEnquiryPhoto(id: number, photoId: number) { return this.http.delete<EnquiryDetail>(`/api/enquiries/${id}/photos/${photoId}`); }
  deleteEnquiry(id: number) { return this.http.delete(`/api/enquiries/${id}`); }
  customerHistory(id: number) { return this.http.get<CustomerHistory>(`/api/customers/${id}/history`); }
  customers() { return this.http.get<Customer[]>('/api/customers'); }
  saveCustomer(c: Customer) { return c.id ? this.http.put<Customer>(`/api/customers/${c.id}`, c) : this.http.post<Customer>('/api/customers', c); }
  parts(line?: string) { return this.http.get<Part[]>('/api/parts', { params: line ? { line } : {} }); }
  savePart(p: Part) { return p.id ? this.http.put<Part>(`/api/parts/${p.id}`, p) : this.http.post<Part>('/api/parts', p); }
  importParts(file: File, commit: boolean, update: boolean) {
    const fd = new FormData();
    fd.append('file', file);
    return this.http.post<PartImportReport>('/api/parts/import', fd, { params: { commit, update } });
  }
  deletePart(id: number) { return this.http.delete(`/api/parts/${id}`); }

  rentals(params: Record<string, string> = {}) { return this.http.get<RentalRow[]>('/api/rentals', { params }); }
  rental(id: number) { return this.http.get<RentalDetail>(`/api/rentals/${id}`); }
  rentalGensets() { return this.http.get<Genset[]>('/api/rentals/gensets'); }
  rentalChecklist() { return this.http.get<string[]>('/api/rentals/checklist'); }
  createRental(c: Partial<RentalContract>) { return this.http.post<RentalDetail>('/api/rentals', c); }
  createOpeningRental(c: Partial<RentalContract>) { return this.http.post<RentalDetail>('/api/rentals/opening', c); }
  updateRental(id: number, c: RentalContract) { return this.http.put<RentalDetail>(`/api/rentals/${id}`, c); }
  rentalAction(id: number, action: 'confirm' | 'cancel' | 'close') { return this.http.post<RentalDetail>(`/api/rentals/${id}/${action}`, {}); }
  swapRentalGenset(id: number, gensetId: number) { return this.http.post<RentalDetail>(`/api/rentals/${id}/swap`, { gensetId }); }
  deleteRental(id: number) { return this.http.delete(`/api/rentals/${id}`); }
  addRentalDeposit(id: number, e: { type: string; amount: number | null; date: string | null; mode: string; reference: string; note: string; invoiceId?: number | null }) { return this.http.post<RentalDetail>(`/api/rentals/${id}/deposits`, e); }
  deleteRentalDeposit(id: number, entryId: number) { return this.http.delete<RentalDetail>(`/api/rentals/${id}/deposits/${entryId}`); }
  addRentalPhoto(id: number, file: File) { const fd = new FormData(); fd.append('file', file); return this.http.post<RentalDetail>(`/api/rentals/${id}/photos`, fd); }
  deleteRentalPhoto(id: number, photoId: number) { return this.http.delete<RentalDetail>(`/api/rentals/${id}/photos/${photoId}`); }
  saveHandover(id: number, kind: string, h: Handover) { return this.http.put<RentalDetail>(`/api/rentals/${id}/handovers/${kind}`, h); }
  discardHandover(id: number, kind: string) { return this.http.delete<RentalDetail>(`/api/rentals/${id}/handovers/${kind}`); }
  completeHandover(id: number, kind: string, overrideReason?: string) { return this.http.post<RentalDetail>(`/api/rentals/${id}/handovers/${kind}/complete`, { overrideReason: overrideReason || null }); }
  addHandoverPhoto(id: number, kind: string, file: File, caption: string) {
    const fd = new FormData(); fd.append('file', file);
    return this.http.post<RentalDetail>(`/api/rentals/${id}/handovers/${kind}/photos`, fd, { params: caption ? { caption } : {} });
  }
  deleteHandoverPhoto(id: number, kind: string, photoId: number) { return this.http.delete<RentalDetail>(`/api/rentals/${id}/handovers/${kind}/photos/${photoId}`); }
  /** Opens the printable dispatch / return sheet in a new tab. */
  // ---- readings, diesel, rent bills, payments
  addReading(id: number, r: ReadingIn, file: File | null) {
    const fd = new FormData();
    fd.append('takenAt', r.takenAt.length === 16 ? r.takenAt + ':00' : r.takenAt);
    if (r.hourMeter != null) fd.append('hourMeter', String(r.hourMeter));
    if (r.fuelPercent != null) fd.append('fuelPercent', String(r.fuelPercent));
    if (r.note) fd.append('note', r.note);
    if (r.meterChange) {
      fd.append('meterChange', 'true');
      if (r.oldMeterFinal != null) fd.append('oldMeterFinal', String(r.oldMeterFinal));
      if (r.meterChangeReason) fd.append('meterChangeReason', r.meterChangeReason);
    }
    if (file) fd.append('file', file);
    return this.http.post<Reading[]>(`/api/rentals/${id}/readings`, fd);
  }
  deleteReading(id: number, readingId: number) { return this.http.delete<Reading[]>(`/api/rentals/${id}/readings/${readingId}`); }
  addFuel(id: number, e: { entryDate: string; litres: number | null; rate: number | null; note: string }, file: File | null) {
    const fd = new FormData();
    if (e.entryDate) fd.append('entryDate', e.entryDate);
    if (e.litres != null) fd.append('litres', String(e.litres));
    if (e.rate != null) fd.append('rate', String(e.rate));
    if (e.note) fd.append('note', e.note);
    if (file) fd.append('file', file);
    return this.http.post<FuelEntry[]>(`/api/rentals/${id}/fuel`, fd);
  }
  deleteFuel(id: number, entryId: number) { return this.http.delete<FuelEntry[]>(`/api/rentals/${id}/fuel/${entryId}`); }
  setBillingStart(id: number, billedUpTo: string, billedUpToMeter: number | null) { return this.http.put<RentalDetail>(`/api/rentals/${id}/billing-start`, { billedUpTo, billedUpToMeter }); }
  setOperatorCharge(id: number, operatorCharge: number | null) { return this.http.put<RentalDetail>(`/api/rentals/${id}/operator-charge`, { operatorCharge }); }
  bills(params: Record<string, string> = {}) { return this.http.get<BillSummary[]>('/api/billing/bills', { params }); }
  bill(id: number) { return this.http.get<BillView>(`/api/billing/bills/${id}`); }
  prepareBills() { return this.http.post<{ created: number }>('/api/billing/prepare', {}); }
  finaliseBill(id: number, lateReadingReason: string | null) { return this.http.post<BillView>(`/api/billing/bills/${id}/finalise`, { lateReadingReason }); }
  reopenBill(id: number, reason: string) { return this.http.post<BillView>(`/api/billing/bills/${id}/reopen`, { reason }); }
  addBillLine(id: number, l: BillLineIn) { return this.http.post<BillView>(`/api/billing/bills/${id}/lines`, l); }
  updateBillLine(id: number, lineId: number, l: BillLineIn) { return this.http.put<BillView>(`/api/billing/bills/${id}/lines/${lineId}`, l); }
  deleteBillLine(id: number, lineId: number) { return this.http.delete<BillView>(`/api/billing/bills/${id}/lines/${lineId}`); }
  rentInvoice(id: number) { return this.http.get<RentInvoice>(`/api/billing/invoices/${id}`); }
  rentInvoicePdf(id: number, refNo: string, inline: boolean) {
    if (inline) this.openPdf(`/api/billing/invoices/${id}/pdf`, { inline: 'true' }); else this.saveBlob(`/api/billing/invoices/${id}/pdf`, refNo.replace(/[^A-Za-z0-9_-]/g, '_') + '.pdf');
  }
  invoiceLedger(id: number) { return this.http.get<InvoiceLedger>(`/api/billing/invoices/${id}/payments`); }
  payInvoice(id: number, p: PaymentIn) { return this.http.post<InvoiceLedger>(`/api/billing/invoices/${id}/payments`, p); }
  refundInvoice(id: number, p: PaymentIn) { return this.http.post<InvoiceLedger>(`/api/billing/invoices/${id}/refunds`, p); }
  payments(params: Record<string, string> = {}) { return this.http.get<PaymentRow[]>('/api/billing/payments', { params }); }
  deletePayment(id: number) { return this.http.delete(`/api/billing/payments/${id}`); }
  dues(params: Record<string, string> = {}) { return this.http.get<Dues>('/api/billing/dues', { params }); }
  billingTodo() { return this.http.get<BillingTodo>('/api/billing/todo'); }
  billingTiles() { return this.http.get<BillingTiles>('/api/dashboard/billing'); }
  customerStatement(id: number, params: Record<string, string> = {}) { return this.http.get<CustomerStatement>(`/api/customers/${id}/statement`, { params }); }
  customerStatementPdf(id: number, code: string, params: Record<string, string>, inline: boolean) {
    if (inline) this.openPdf(`/api/customers/${id}/statement/pdf`, { ...params, inline: 'true' }); else this.saveBlob(`/api/customers/${id}/statement/pdf`, `statement-${code}.pdf`, params);
  }

  handoverSheet(id: number, kind: string) { this.openPdf(`/api/rentals/${id}/handovers/${kind}/sheet`); }
  openPdf(url: string, params: Record<string, string> = {}) {
    const tab = window.open('', '_blank');   // opened during the click, so popup blockers allow it
    this.http.get(url, { responseType: 'blob', params }).subscribe({
      next: b => { const u = URL.createObjectURL(b); if (tab) tab.location.href = u; else window.open(u, '_blank'); },
      error: () => tab?.close(),
    });
  }

  gensets(params: Record<string, string> = {}) { return this.http.get<Genset[]>('/api/gensets', { params }); }
  gensetCounts() { return this.http.get<Record<string, number>>('/api/gensets/counts'); }
  genset(id: number) { return this.http.get<GensetDetail>(`/api/gensets/${id}`); }
  saveGenset(g: Genset) { return g.id ? this.http.put<Genset>(`/api/gensets/${g.id}`, g) : this.http.post<Genset>('/api/gensets', g); }
  setGensetStatus(id: number, status: string) { return this.http.post<Genset>(`/api/gensets/${id}/status`, { status }); }
  deleteGenset(id: number) { return this.http.delete(`/api/gensets/${id}`); }
  gensetImportTemplate(format: string) { this.saveBlob('/api/gensets/import/template', `genset-fleet-template.${format}`, { format }); }
  importGensets(file: File, commit: boolean) {
    const fd = new FormData();
    fd.append('file', file);
    return this.http.post<GensetImportReport>('/api/gensets/import', fd, { params: { commit } });
  }
  products(line?: string) { return this.http.get<Product[]>('/api/products', { params: line ? { line } : {} }); }
  saveProduct(p: Product) { return p.id ? this.http.put<Product>(`/api/products/${p.id}`, p) : this.http.post<Product>('/api/products', p); }
  cloneProduct(id: number) { return this.http.post<Product>(`/api/products/${id}/clone`, {}); }
  deleteProduct(id: number) { return this.http.delete(`/api/products/${id}`); }
  deleteCustomer(id: number) { return this.http.delete(`/api/customers/${id}`); }

  // ---- administration ----
  adminOverview() { return this.http.get<Overview>('/api/admin/overview'); }
  modules() { return this.http.get<ModuleInfo[]>('/api/admin/modules'); }
  roles() { return this.http.get<RoleDto[]>('/api/admin/roles'); }
  createRole(r: Partial<RoleDto>) { return this.http.post<RoleDto>('/api/admin/roles', r); }
  updateRole(id: number, r: Partial<RoleDto>) { return this.http.put<RoleDto>(`/api/admin/roles/${id}`, r); }
  deleteRole(id: number) { return this.http.delete(`/api/admin/roles/${id}`); }

  adminUsers() { return this.http.get<UserDto[]>('/api/admin/users'); }
  adminUser(id: number) { return this.http.get<UserDetail>(`/api/admin/users/${id}`); }
  createUser(u: UserSave) { return this.http.post<{ user: UserDto; tempPassword: string }>('/api/admin/users', u); }
  updateUser(id: number, u: UserSave) { return this.http.put<UserDto>(`/api/admin/users/${id}`, u); }
  setUserActive(id: number, active: boolean) { return this.http.post<UserDto>(`/api/admin/users/${id}/active`, { active }); }
  resetUserPassword(id: number) { return this.http.post<{ tempPassword: string }>(`/api/admin/users/${id}/reset-password`, {}); }
  setUserPermissions(id: number, rights: string[]) { return this.http.put<UserDetail>(`/api/admin/users/${id}/permissions`, { rights }); }
  setUserAccess(id: number, roleId: number, rights: string[]) { return this.http.put<UserDetail>(`/api/admin/users/${id}/access`, { roleId, rights }); }
  resetUserPermissions(id: number) { return this.http.post<UserDetail>(`/api/admin/users/${id}/permissions/reset`, {}); }
  importUsers(file: File, commit: boolean) {
    const fd = new FormData();
    fd.append('file', file);
    return this.http.post<ImportReport>(`/api/admin/users/import?commit=${commit}`, fd);
  }
  saveBlob(url: string, filename: string, params?: Record<string, string>) {
    this.http.get(url, { responseType: 'blob', params }).subscribe(b => {
      const a = document.createElement('a');
      a.href = URL.createObjectURL(b);
      a.download = filename;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    });
  }

  private qs(f: ActivityFilter, page: number, size: number) {
    const p: Record<string, string> = { page: String(page), size: String(size) };
    if (f.userId) p['userId'] = String(f.userId);
    if (f.module) p['module'] = f.module;
    if (f.action) p['action'] = f.action;
    if (f.q) p['q'] = f.q;
    if (f.from) p['from'] = new Date(f.from + 'T00:00:00').toISOString();                 // start of the chosen day, local time
    if (f.to) { const d = new Date(f.to + 'T00:00:00'); d.setDate(d.getDate() + 1); p['to'] = d.toISOString(); }   // through the end of that day
    return p;
  }
  audit(f: ActivityFilter, page: number, size = 25) { return this.http.get<PageOut<AuditRow>>('/api/admin/activity/audit', { params: this.qs(f, page, size) }); }
  sessions(f: ActivityFilter, page: number, size = 25) { return this.http.get<PageOut<SessionRow>>('/api/admin/activity/sessions', { params: this.qs(f, page, size) }); }
  auditCsv(f: ActivityFilter) { const p = this.qs(f, 0, 25); delete p['page']; delete p['size']; this.saveBlob('/api/admin/activity/audit.csv', 'audit-trail.csv', p); }

  /** Opens the PDF in a new tab (needs PDF "view"). */
  preview(id: number) {
    const tab = window.open('', '_blank');   // opened during the click, so popup blockers allow it
    this.http.get(`/api/quotations/${id}/pdf`, { params: { inline: 'true' }, responseType: 'blob' }).subscribe({
      next: b => { const url = URL.createObjectURL(b); if (tab) tab.location.href = url; else window.open(url, '_blank'); },
      error: () => tab?.close(),
    });
  }

  download(id: number, name: string) {
    this.http.get(`/api/quotations/${id}/pdf`, { responseType: 'blob' }).subscribe({
      next: b => {
        const a = document.createElement('a');
        a.href = URL.createObjectURL(b);
        a.download = `${(name || 'quotation').replace(/[^\w-]/g, '_')}.pdf`;
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 1000);
      },
      error: e => alert(e.status === 409 ? 'This quotation is not approved yet. The PDF can be downloaded after approval.' : 'The PDF could not be downloaded. Try again.'),
    });
  }
}
