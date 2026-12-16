package com.saas.quote;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface EnquiryPhotoRepo extends JpaRepository<EnquiryPhoto, Long> {
    List<EnquiryPhoto> findByEnquiryIdOrderByIdAsc(Long enquiryId);
    Optional<EnquiryPhoto> findByIdAndEnquiryId(Long id, Long enquiryId);
    long countByEnquiryId(Long enquiryId);
}
