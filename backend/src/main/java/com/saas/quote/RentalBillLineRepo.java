package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RentalBillLineRepo extends JpaRepository<RentalBillLine, Long> {
    List<RentalBillLine> findByBillIdOrderByPositionAscIdAsc(Long billId);
    Optional<RentalBillLine> findByIdAndBillId(Long id, Long billId);
}
