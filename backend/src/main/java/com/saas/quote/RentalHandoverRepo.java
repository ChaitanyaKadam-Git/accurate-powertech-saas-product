package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalHandoverRepo extends JpaRepository<RentalHandover, Long> {
    Optional<RentalHandover> findByContractIdAndKind(Long contractId, String kind);
    List<RentalHandover> findByContractId(Long contractId);
}
