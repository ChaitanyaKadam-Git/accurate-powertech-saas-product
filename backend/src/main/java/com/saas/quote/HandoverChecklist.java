package com.saas.quote;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The condition checklist filled in at dispatch and at return. A fixed list for phase 1. */
public final class HandoverChecklist {
    private HandoverChecklist() {}

    public static final List<String> ITEMS = List.of("Canopy and body", "Doors and locks", "Battery", "Control panel and meters",
            "Radiator and coolant", "Engine oil level", "Exhaust and silencer", "Fuel tank and cap", "Cables and lugs", "Earthing kit",
            "Tool kit and manual", "Emergency stop");

    /** One line of a filled checklist. ok = null means "not checked yet". */
    public record Line(String item, Boolean ok, String remark) {}

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The lines sent by the screen, put in the list's own order. An item that is not on the list is refused; an item left
     * out is "not checked yet".
     */
    static List<Line> clean(List<Line> in) {
        Map<String, Line> by = new LinkedHashMap<>();
        if (in != null) for (Line l : in) {
            if (l == null || l.item() == null) continue;
            String item = ITEMS.stream().filter(i -> i.equalsIgnoreCase(l.item().trim())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("\"" + l.item() + "\" is not on the checklist"));
            String remark = l.remark() == null ? "" : l.remark().trim();
            by.put(item, new Line(item, l.ok(), remark.length() > 255 ? remark.substring(0, 255) : remark));
        }
        List<Line> out = new ArrayList<>();
        for (String i : ITEMS) out.add(by.getOrDefault(i, new Line(i, null, "")));
        return out;
    }

    static String write(List<Line> lines) {
        try { return JSON.writeValueAsString(lines); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static List<Line> read(String json) {
        if (json == null || json.isBlank()) return clean(null);
        try { return clean(JSON.readValue(json, new TypeReference<List<Line>>() {})); } catch (Exception e) { return clean(null); }
    }
}
