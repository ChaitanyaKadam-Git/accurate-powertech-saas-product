package com.saas.quote;

/** Life of a rental contract. CONFIRMED and ON_RENT hold the genset; nothing else does. */
public enum RentalStatus {
    DRAFT("Draft"),
    CONFIRMED("Confirmed"),
    ON_RENT("On rent"),
    RETURNED("Returned"),
    CLOSED("Closed"),
    CANCELLED("Cancelled");

    public final String label;
    RentalStatus(String label) { this.label = label; }

    public boolean holdsGenset() { return this == CONFIRMED || this == ON_RENT; }
    public boolean beforeDispatch() { return this == DRAFT || this == CONFIRMED; }

    public static RentalStatus of(String s) {
        try { return s == null ? null : valueOf(s.trim().toUpperCase()); } catch (IllegalArgumentException e) { return null; }
    }
}
