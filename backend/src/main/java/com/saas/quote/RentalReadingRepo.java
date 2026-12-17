package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalReadingRepo extends JpaRepository<RentalReading, Long> {
    List<RentalReading> findByContractIdOrderByTakenAtAscIdAsc(Long contractId);
    Optional<RentalReading> findByIdAndContractId(Long id, Long contractId);
}
