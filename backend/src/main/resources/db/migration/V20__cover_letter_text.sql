-- Cover letter wording of a template and of one quotation. Empty = the built-in letter (DefaultLetter), so everything
-- made before this change prints exactly as it did.
ALTER TABLE public.doc_template ADD COLUMN letter_text text;
ALTER TABLE public.quotation ADD COLUMN letter_text text;
