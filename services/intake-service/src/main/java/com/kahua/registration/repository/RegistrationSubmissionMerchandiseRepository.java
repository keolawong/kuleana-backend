package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationSubmissionMerchandise;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RegistrationSubmissionMerchandiseRepository extends JpaRepository<RegistrationSubmissionMerchandise, UUID> {

    List<RegistrationSubmissionMerchandise> findBySubmissionId(UUID submissionId);

    void deleteBySubmissionId(UUID submissionId);
}
