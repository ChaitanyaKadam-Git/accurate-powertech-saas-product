package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InvoicePaymentRepo extends JpaRepository<InvoicePayment, Long> {
    List<InvoicePayment> findByQuotationIdOrderByPayDateAscIdAsc(Long quotationId);
    List<InvoicePayment> findByTenantIdAndQuotationIdIn(Long tenantId, Collection<Long> quotationIds);
    List<InvoicePayment> findByTenantIdOrderByPayDateDescIdDesc(Long tenantId);
    Optional<InvoicePayment> findByIdAndTenantId(Long id, Long tenantId);
    List<InvoicePayment> findByDepositEntryId(Long depositEntryId);
    List<InvoicePayment> findByBillIdAndSource(Long billId, String source);
    boolean existsByQuotationId(Long quotationId);
    boolean existsByQuotationIdAndSource(Long quotationId, String source);
}
