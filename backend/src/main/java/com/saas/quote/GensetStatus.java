package com.saas.quote;

/** Where a genset of the rental fleet is. RESERVED and ON_RENT are set only by a rental contract, never by hand. */
public enum GensetStatus {
    AVAILABLE("Available"),
    RESERVED("Reserved"),
    ON_RENT("On rent"),
    IN_SERVICE("In service"),
    BREAKDOWN("Breakdown");

    public final String label;
    GensetStatus(String label) { this.label = label; }

    /** A person may set this status, and may change away from it, while no open contract holds the genset. */
    public boolean manual() { return this == AVAILABLE || this == IN_SERVICE || this == BREAKDOWN; }

    public static GensetStatus of(String s) {
        try { return s == null ? null : valueOf(s.trim().toUpperCase()); } catch (IllegalArgumentException e) { return null; }
    }
}
