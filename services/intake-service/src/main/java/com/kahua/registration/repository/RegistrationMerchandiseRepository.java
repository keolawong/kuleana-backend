package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationMerchandise;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RegistrationMerchandiseRepository extends JpaRepository<RegistrationMerchandise, UUID> {

    List<RegistrationMerchandise> findByFormVersionIdOrderBySortOrderAsc(UUID formVersionId);

    List<RegistrationMerchandise> findByFormVersionIdAndIsActiveTrueOrderBySortOrderAsc(UUID formVersionId);

    void deleteByFormVersionId(UUID formVersionId);
}
