package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.SubAppEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SubAppRepository extends JpaRepository<SubAppEntity, UUID> {
    Optional<SubAppEntity> findByCodeIgnoreCase(String code);
    List<SubAppEntity> findAllByOrderByDisplayOrderAsc();
    List<SubAppEntity> findByIsReleasedTrueOrderByDisplayOrderAsc();
}
