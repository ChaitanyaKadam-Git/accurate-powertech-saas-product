package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;
import java.util.Optional;

public interface RentalContractRepo extends JpaRepository<RentalContract, Long> {
    List<RentalContract> findByTenantIdOrderByIdDesc(Long tenantId);
    Optional<RentalContract> findByIdAndTenantId(Long id, Long tenantId);
    List<RentalContract> findByTenantIdAndGensetIdOrderByIdDesc(Long tenantId, Long gensetId);
    List<RentalContract> findByTenantIdAndEnquiryIdOrderByIdDesc(Long tenantId, Long enquiryId);
    List<RentalContract> findByTenantIdAndQuotationId(Long tenantId, Long quotationId);
    boolean existsByTenantIdAndCustomerId(Long tenantId, Long customerId);
    boolean existsByTenantIdAndGensetId(Long tenantId, Long gensetId);

    @Query("select c.refNo from RentalContract c where c.tenantId = :tenantId and c.refNo like :pattern")
    List<String> findRefNos(Long tenantId, String pattern);
}
