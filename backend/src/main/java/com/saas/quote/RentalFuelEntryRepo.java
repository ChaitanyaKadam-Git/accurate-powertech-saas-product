package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalFuelEntryRepo extends JpaRepository<RentalFuelEntry, Long> {
    List<RentalFuelEntry> findByContractIdOrderByEntryDateAscIdAsc(Long contractId);
    Optional<RentalFuelEntry> findByIdAndContractId(Long id, Long contractId);
    List<RentalFuelEntry> findByBillId(Long billId);
}
