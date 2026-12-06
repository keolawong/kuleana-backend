package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationSubOperation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RegistrationSubOperationRepository extends JpaRepository<RegistrationSubOperation, UUID> {

    List<RegistrationSubOperation> findByFormVersionIdOrderBySortOrderAsc(UUID formVersionId);

    Optional<RegistrationSubOperation> findByFormVersionIdAndIsDefaultTrue(UUID formVersionId);

    void deleteByFormVersionId(UUID formVersionId);
}
