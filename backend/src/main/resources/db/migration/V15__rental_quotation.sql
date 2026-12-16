-- Rental phase 1: a genset quotation can state rental terms instead of a sale price. Sale documents keep rental = false
-- and every term empty.
ALTER TABLE public.quotation
    ADD COLUMN rental boolean NOT NULL DEFAULT false,
    ADD COLUMN rent_basis character varying(10),
    ADD COLUMN rent_amount numeric(38,2),
    ADD COLUMN rental_period integer,
    ADD COLUMN hours_included numeric(38,2),
    ADD COLUMN extra_hour_rate numeric(38,2),
    ADD COLUMN fuel_by character varying(10),
    ADD COLUMN deposit_amount numeric(38,2),
    ADD COLUMN rental_quantity integer;
