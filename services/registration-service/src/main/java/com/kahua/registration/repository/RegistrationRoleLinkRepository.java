package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationRoleLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RegistrationRoleLinkRepository extends JpaRepository<RegistrationRoleLink, UUID> {
    List<RegistrationRoleLink> findByFormIdOrderByCreatedAtUtcDesc(UUID formId);
    Optional<RegistrationRoleLink> findByFormIdAndLinkCodeIgnoreCaseAndIsActiveTrue(UUID formId, String linkCode);
    Optional<RegistrationRoleLink> findByFormIdAndLinkCodeIgnoreCase(UUID formId, String linkCode);
}
