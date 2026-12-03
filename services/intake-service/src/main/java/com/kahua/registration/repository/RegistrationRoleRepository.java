package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RegistrationRoleRepository extends JpaRepository<RegistrationRole, UUID> {
    List<RegistrationRole> findByOrgIdAndExternalEventIdOrderByCodeAsc(UUID orgId, String externalEventId);
    List<RegistrationRole> findByOrgIdAndExternalEventIdAndIsDefaultTrue(UUID orgId, String externalEventId);
    Optional<RegistrationRole> findByOrgIdAndExternalEventIdAndCodeIgnoreCase(UUID orgId, String externalEventId, String code);
    List<RegistrationRole> findByIdIn(Collection<UUID> ids);
}
