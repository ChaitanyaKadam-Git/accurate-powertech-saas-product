package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalDepositEntryRepo extends JpaRepository<RentalDepositEntry, Long> {
    List<RentalDepositEntry> findByContractIdOrderByIdAsc(Long contractId);
    Optional<RentalDepositEntry> findByIdAndContractId(Long id, Long contractId);
}
