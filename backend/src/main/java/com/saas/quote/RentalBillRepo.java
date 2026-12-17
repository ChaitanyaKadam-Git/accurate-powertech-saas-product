package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalBillRepo extends JpaRepository<RentalBill, Long> {
    /** In billing order: by period, the final bill of a period after its ordinary bill. */
    List<RentalBill> findByContractIdOrderByPeriodFromAscFinalBillAscIdAsc(Long contractId);
    Optional<RentalBill> findByIdAndTenantId(Long id, Long tenantId);
    List<RentalBill> findByTenantIdOrderByPeriodFromDescIdDesc(Long tenantId);
    List<RentalBill> findByTenantIdAndStatusOrderByPeriodFromAscIdAsc(Long tenantId, String status);
}
