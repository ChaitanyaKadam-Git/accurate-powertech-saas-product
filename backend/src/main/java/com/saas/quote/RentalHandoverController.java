package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;

/** Dispatch and return records of a rental contract: /api/rentals/{id}/handovers/dispatch and .../return. */
@RestController @RequestMapping("/api/rentals") @RequiredArgsConstructor
public class RentalHandoverController {
    private final RentalHandoverService service;
    private final RentalService rentals;
    private final RentalController contracts;
    private final HandoverSheetRenderer sheet;
    private final CustomerRepo customers;
    private final GensetRepo gensets;
    private final UserRepo users;

    record Complete(String overrideReason) {}

    @GetMapping("/checklist") @Requires(module = AppModule.RENTALS, right = Right.VIEW)
    public List<String> checklist() { return HandoverChecklist.ITEMS; }

    @PutMapping("/{id}/handovers/{kind}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public RentalController.Detail save(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable String kind, @RequestBody RentalHandoverService.Save in) {
        service.save(me, id, RentalHandoverService.kind(kind), in);
        return contracts.get(me, id);
    }

    @DeleteMapping("/{id}/handovers/{kind}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public RentalController.Detail discard(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable String kind) {
        service.discard(me, id, RentalHandoverService.kind(kind));
        return contracts.get(me, id);
    }

    @PostMapping(value = "/{id}/handovers/{kind}/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE) @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public RentalController.Detail addPhoto(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable String kind,
                                            @RequestParam("file") MultipartFile file, @RequestParam(required = false) String caption) throws IOException {
        service.addPhoto(me, id, RentalHandoverService.kind(kind), file, caption);
        return contracts.get(me, id);
    }

    @DeleteMapping("/{id}/handovers/{kind}/photos/{photoId}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public RentalController.Detail deletePhoto(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable String kind, @PathVariable Long photoId) {
        service.deletePhoto(me, id, RentalHandoverService.kind(kind), photoId);
        return contracts.get(me, id);
    }

    @PostMapping("/{id}/handovers/{kind}/complete") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public RentalController.Detail complete(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable String kind,
                                            @RequestBody(required = false) Complete in) {
        service.complete(me, id, RentalHandoverService.kind(kind), in == null ? null : in.overrideReason());
        return contracts.get(me, id);
    }

    @GetMapping("/{id}/handovers/{kind}/sheet") @Requires(module = AppModule.RENTALS, right = Right.VIEW)
    public ResponseEntity<byte[]> sheet(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable String kind) {
        String k = RentalHandoverService.kind(kind);
        RentalContract c = rentals.find(id, me);
        RentalHandover h = service.find(c, k);
        byte[] pdf = sheet.render(users.findById(me.tenantId()).map(AppUser::getCompanyName).orElse(""), c,
                customers.findByIdAndTenantId(c.getCustomerId(), me.tenantId()).orElse(null),
                c.getGensetId() == null ? null : gensets.findByIdAndTenantId(c.getGensetId(), me.tenantId()).orElse(null),
                h, HandoverChecklist.read(h.getChecklistJson()));
        String name = (c.getRefNo() + "-" + k.toLowerCase()).replaceAll("[^A-Za-z0-9_-]", "_");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + name + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF).body(pdf);
    }
}
