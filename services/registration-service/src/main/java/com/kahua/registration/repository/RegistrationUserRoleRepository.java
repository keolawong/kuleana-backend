package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationUserRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface RegistrationUserRoleRepository extends JpaRepository<RegistrationUserRole, UUID> {

    @Query("SELECT ur FROM RegistrationUserRole ur JOIN FETCH ur.role " +
           "WHERE ur.orgId = :orgId AND ur.externalEventId = :externalEventId AND ur.accountUserId = :accountUserId")
    List<RegistrationUserRole> findWithRoleByOrgAndEventAndUser(
            @Param("orgId") UUID orgId,
            @Param("externalEventId") String externalEventId,
            @Param("accountUserId") String accountUserId);

    @Query("SELECT ur FROM RegistrationUserRole ur JOIN FETCH ur.role " +
           "WHERE ur.orgId = :orgId AND ur.externalEventId = :externalEventId " +
           "ORDER BY ur.accountUserId ASC, ur.role.code ASC")
    List<RegistrationUserRole> findWithRoleByOrgAndEvent(
            @Param("orgId") UUID orgId,
            @Param("externalEventId") String externalEventId);

    void deleteByOrgIdAndExternalEventIdAndAccountUserId(UUID orgId, String externalEventId, String accountUserId);
}
