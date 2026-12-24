-- Quotation approval: DRAFT, PENDING (waiting for approval), SENT_BACK or APPROVED. Proforma and tax invoices need no
-- approval, so theirs stays empty.
ALTER TABLE public.quotation
    ADD COLUMN approval_status character varying(20),
    ADD COLUMN submitted_at timestamp(6) with time zone,
    ADD COLUMN submitted_by_name character varying(255),
    ADD COLUMN decided_at timestamp(6) with time zone,
    ADD COLUMN decided_by_name character varying(255),
    ADD COLUMN decision_note character varying(1000),
    ADD COLUMN sent_at timestamp(6) with time zone;

-- quotations made before this step existed stay usable as they are
UPDATE public.quotation SET approval_status = 'APPROVED' WHERE doc_type = 'QUOTATION';
