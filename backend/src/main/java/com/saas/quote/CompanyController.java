package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/company") @RequiredArgsConstructor @Transactional
public class CompanyController {
    private final UserRepo users;
    private final StorageService storage;
    private final AuditService audit;

    record Company(String companyName, String address, String logoKey, String coverImageKey, String diagramImageKey,
                   String signatoryName, String signatoryTitle, String signatoryPhone, String signatoryEmail, String gstin,
                   java.math.BigDecimal rentGstPercent, String rentSacCode, Integer invoiceCreditDays, java.time.LocalDate duesFromDate) {}

    /** Company name and logo are shown to every signed-in person; the details live on the company owner's record. */
    @GetMapping
    public Company get(@AuthenticationPrincipal AuthUser me) { return read(me.tenantId()); }

    private Company read(Long tid) {
        AppUser u = users.findById(tid).orElseThrow();
        return new Company(u.getCompanyName(), u.getAddress(), u.getLogoKey(), u.getCoverImageKey(), u.getDiagramImageKey(),
                u.getSignatoryName(), u.getSignatoryTitle(), u.getSignatoryPhone(), u.getSignatoryEmail(), u.getGstin(),
                u.getRentGstPercent(), u.getRentSacCode(), u.getInvoiceCreditDays(), u.getDuesFromDate());
    }

    @PutMapping @Requires(module = AppModule.TEMPLATES, right = Right.EDIT)
    public Company put(@AuthenticationPrincipal AuthUser me, @RequestBody Company c) {
        Long uid = me.tenantId();
        AppUser u = users.findById(uid).orElseThrow();
        if (c.companyName() != null && !c.companyName().isBlank()) u.setCompanyName(c.companyName().trim());
        u.setAddress(c.address());
        u.setLogoKey(storage.own(uid, c.logoKey()));
        u.setCoverImageKey(storage.own(uid, c.coverImageKey()));
        u.setDiagramImageKey(storage.own(uid, c.diagramImageKey()));
        u.setSignatoryName(c.signatoryName());
        u.setSignatoryTitle(c.signatoryTitle());
        u.setSignatoryPhone(c.signatoryPhone());
        u.setSignatoryEmail(c.signatoryEmail());
        String g = c.gstin() == null || c.gstin().isBlank() ? null : c.gstin().trim().toUpperCase();
        if (g != null && !CustomerController.GSTIN.matcher(g).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "GSTIN must be 15 characters, for example 27ABCDE1234F1Z5");
        u.setGstin(g);
        // rent billing settings: a save that does not carry them leaves them as they are
        boolean billing = false;
        if (c.rentGstPercent() != null) {
            if (c.rentGstPercent().signum() < 0 || c.rentGstPercent().compareTo(new java.math.BigDecimal("28")) > 0 || c.rentGstPercent().scale() > 2)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "GST on rent must be between 0 and 28 percent");
            billing |= c.rentGstPercent().compareTo(u.getRentGstPercent()) != 0;
            u.setRentGstPercent(c.rentGstPercent());
        }
        if (c.rentSacCode() != null) {
            String sac = c.rentSacCode().trim();
            if (!sac.matches("\\d{4,8}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SAC code for rent must be 4 to 8 digits");
            billing |= !sac.equals(u.getRentSacCode());
            u.setRentSacCode(sac);
        }
        if (c.invoiceCreditDays() != null) {
            if (c.invoiceCreditDays() < 0 || c.invoiceCreditDays() > 180) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Credit days must be between 0 and 180");
            billing |= c.invoiceCreditDays() != u.getInvoiceCreditDays();
            u.setInvoiceCreditDays(c.invoiceCreditDays());
        }
        if (c.duesFromDate() != null) {
            billing |= !c.duesFromDate().equals(u.getDuesFromDate());
            u.setDuesFromDate(c.duesFromDate());
        }
        if (billing) audit.log(me, AppModule.BILLING, "SETTINGS", "Company", uid, "Rent GST " + u.getRentGstPercent() + "%, SAC " + u.getRentSacCode()
                + ", credit " + u.getInvoiceCreditDays() + " days, dues from " + u.getDuesFromDate());
        users.save(u);
        audit.log(me, AppModule.TEMPLATES, "EDIT", "Company", uid, "Company header, logo and signatory");
        return read(uid);
    }
}
