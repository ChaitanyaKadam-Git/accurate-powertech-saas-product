-- Solar capacity items are ordinary Solar products. A product may carry its own GST rate; an enquiry remembers the ones chosen.
ALTER TABLE public.product ADD COLUMN gst_percent numeric(5,2);

CREATE TABLE public.enquiry_product (
    enquiry_id bigint NOT NULL REFERENCES public.enquiry (id) ON DELETE CASCADE,
    product_id bigint NOT NULL REFERENCES public.product (id) ON DELETE CASCADE,
    PRIMARY KEY (enquiry_id, product_id)
);

-- Starting list: 1 to 100 kWp for every existing company, without prices. Sizes that already exist are left alone.
INSERT INTO public.product (tenant_id, business_line, name, capacity, active, created_at, updated_at)
SELECT t.tenant_id, 'SOLAR', n || ' kWp Solar System', n, true, now(), now()
FROM (SELECT DISTINCT tenant_id FROM public.app_user WHERE tenant_id IS NOT NULL) t
CROSS JOIN generate_series(1, 100) AS n
WHERE NOT EXISTS (SELECT 1 FROM public.product p WHERE p.tenant_id = t.tenant_id AND p.business_line = 'SOLAR'
                  AND (p.capacity = n OR lower(p.name) = lower(n || ' kWp Solar System')));
