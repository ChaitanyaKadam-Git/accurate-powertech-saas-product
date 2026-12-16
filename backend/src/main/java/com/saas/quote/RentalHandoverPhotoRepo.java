package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalHandoverPhotoRepo extends JpaRepository<RentalHandoverPhoto, Long> {
    List<RentalHandoverPhoto> findByHandoverIdOrderByIdAsc(Long handoverId);
    Optional<RentalHandoverPhoto> findByIdAndHandoverId(Long id, Long handoverId);
    long countByHandoverId(Long handoverId);
}
