-- Lists, the dashboard and the PDF read quotations by company and their items / sections by quotation.
-- PostgreSQL does not index foreign keys by itself.
CREATE INDEX IF NOT EXISTS idx_quotation_owner ON public.quotation (owner_id, id DESC);
CREATE INDEX IF NOT EXISTS idx_quote_item_quotation ON public.quote_item (quotation_id);
CREATE INDEX IF NOT EXISTS idx_quote_section_quotation ON public.quote_section (quotation_id);
CREATE INDEX IF NOT EXISTS idx_quote_section_image_section ON public.quote_section_image (section_id);
