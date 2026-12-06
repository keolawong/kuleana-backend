package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationFee;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RegistrationFeeRepository extends JpaRepository<RegistrationFee, UUID> {

    List<RegistrationFee> findByFormVersionIdOrderBySortOrderAsc(UUID formVersionId);

    List<RegistrationFee> findByFormVersionIdAndIsActiveTrueOrderBySortOrderAsc(UUID formVersionId);

    void deleteByFormVersionId(UUID formVersionId);
}
