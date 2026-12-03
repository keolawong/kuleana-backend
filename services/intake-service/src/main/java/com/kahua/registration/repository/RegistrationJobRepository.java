package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface RegistrationJobRepository extends JpaRepository<RegistrationJob, UUID> {

    List<RegistrationJob> findByFormVersionIdOrderBySortOrderAsc(UUID formVersionId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM RegistrationJob j WHERE j.formVersion.id = :formVersionId")
    void deleteByFormVersionId(@Param("formVersionId") UUID formVersionId);
}
