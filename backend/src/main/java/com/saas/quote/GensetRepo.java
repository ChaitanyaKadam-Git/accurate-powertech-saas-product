package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;
import java.util.Optional;

public interface GensetRepo extends JpaRepository<GensetUnit, Long> {
    List<GensetUnit> findByTenantIdOrderByCodeAsc(Long tenantId);
    Optional<GensetUnit> findByIdAndTenantId(Long id, Long tenantId);
    Optional<GensetUnit> findByTenantIdAndCodeIgnoreCase(Long tenantId, String code);
    Optional<GensetUnit> findByTenantIdAndSerialNoIgnoreCase(Long tenantId, String serialNo);

    /** Same row, locked until the transaction ends: two people reserving one genset wait for each other. */
    @Query(value = "select * from genset_unit where id = :id and tenant_id = :tenantId for update", nativeQuery = true)
    Optional<GensetUnit> lock(Long id, Long tenantId);
}
