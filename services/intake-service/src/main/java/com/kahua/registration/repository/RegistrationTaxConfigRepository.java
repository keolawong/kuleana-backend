package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationTaxConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface RegistrationTaxConfigRepository extends JpaRepository<RegistrationTaxConfig, UUID> {

    Optional<RegistrationTaxConfig> findByFormVersionId(UUID formVersionId);

    void deleteByFormVersionId(UUID formVersionId);
}
