package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalContractPhotoRepo extends JpaRepository<RentalContractPhoto, Long> {
    List<RentalContractPhoto> findByContractIdOrderByIdAsc(Long contractId);
    Optional<RentalContractPhoto> findByIdAndContractId(Long id, Long contractId);
    long countByContractId(Long contractId);
}
