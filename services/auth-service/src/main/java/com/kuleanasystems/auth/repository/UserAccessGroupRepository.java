package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.UserAccessGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface UserAccessGroupRepository extends JpaRepository<UserAccessGroup, UUID> {
    List<UserAccessGroup> findByUserId(UUID userId);
    List<UserAccessGroup> findByGroupId(UUID groupId);
    List<UserAccessGroup> findByGroupIdIn(Collection<UUID> groupIds);
    void deleteByUserIdAndGroupIdIn(UUID userId, Collection<UUID> groupIds);
    boolean existsByUserIdAndGroupId(UUID userId, UUID groupId);
    long countByGroupId(UUID groupId);
}
