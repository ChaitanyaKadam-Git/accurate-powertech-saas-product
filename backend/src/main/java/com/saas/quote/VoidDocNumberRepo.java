package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;

public interface VoidDocNumberRepo extends JpaRepository<VoidDocNumber, Long> {
    @Query("select v.refNo from VoidDocNumber v where v.tenantId = :tenantId and v.refNo like :pattern")
    List<String> findRefNos(Long tenantId, String pattern);
}
