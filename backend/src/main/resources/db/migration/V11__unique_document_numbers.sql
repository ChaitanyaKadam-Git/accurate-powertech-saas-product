-- A document number (QTN/2026/7, PI/..., INV/..., ENQ/...) may be used once per company.
-- Numbers that are already used twice cannot be left as they are, or the index cannot be created: the OLDEST document
-- keeps its number and every later one gets "-DUP<id>" appended, so it is easy to find and renumber by hand.
UPDATE public.quotation SET ref_no = btrim(ref_no) WHERE ref_no IS NOT NULL AND ref_no <> btrim(ref_no);

UPDATE public.quotation q SET ref_no = q.ref_no || '-DUP' || q.id
FROM (SELECT id, row_number() OVER (PARTITION BY owner_id, ref_no ORDER BY id) AS rn
      FROM public.quotation WHERE ref_no IS NOT NULL AND ref_no <> '') d
WHERE d.id = q.id AND d.rn > 1;

CREATE UNIQUE INDEX ux_quotation_owner_ref ON public.quotation (owner_id, ref_no) WHERE ref_no IS NOT NULL AND ref_no <> '';

UPDATE public.enquiry e SET ref_no = e.ref_no || '-DUP' || e.id
FROM (SELECT id, row_number() OVER (PARTITION BY tenant_id, ref_no ORDER BY id) AS rn FROM public.enquiry) d
WHERE d.id = e.id AND d.rn > 1;

CREATE UNIQUE INDEX ux_enquiry_tenant_ref ON public.enquiry (tenant_id, ref_no);
