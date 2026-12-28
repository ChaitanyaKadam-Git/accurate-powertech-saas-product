package com.saas.quote;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Built-in cover letter of a quotation, printed when neither the template nor the quotation has its own text.
 * An empty line starts a new paragraph. {capacity}, {location} and {client} are filled in when the PDF is made.
 */
final class DefaultLetter {
    private DefaultLetter() {}

    static final int MAX_LENGTH = 5000;

    static String of(BusinessLine line) {
        return switch (line) {
            case SOLAR -> """
                    Dear Sir,

                    We thank you for showing your interest and giving us the opportunity to submit our proposal for developing a {capacity} kWp (DC) grid-tied rooftop solar system at {location}.

                    As desired, we are sending across our offer for design, engineering, procurement, supply, commissioning and testing of the complete system on a total turnkey basis.

                    We look forward to your positive response and to the opportunity of developing a solar photovoltaic power project for your esteemed organisation.

                    Thanking you,
                    Yours faithfully,""";
            case GENSET -> """
                    Dear Sir,

                    We thank you for your enquiry and the opportunity to submit our offer for a {capacity} kVA diesel generator set for your requirement at {location}.

                    Please find enclosed our techno-commercial offer, covering the genset specification, bill of material, commercial terms and our scope of service.

                    We look forward to your valued order and assure you of our best services at all times.

                    Thanking you,
                    Yours faithfully,""";
        };
    }

    static Map<String, String> all() {
        return Arrays.stream(BusinessLine.values()).collect(Collectors.toMap(Enum::name, DefaultLetter::of));
    }

    /** What to store: empty when the text is blank or still the built-in letter. */
    static String own(String text, BusinessLine line) {
        if (text == null || text.isBlank()) return null;
        String t = text.replace("\r\n", "\n").strip();
        return t.equals(of(line)) ? null : t;
    }
}
