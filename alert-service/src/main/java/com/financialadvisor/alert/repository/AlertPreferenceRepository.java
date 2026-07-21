package com.financialadvisor.alert.repository;

import com.financialadvisor.alert.model.entity.AlertPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AlertPreferenceRepository extends JpaRepository<AlertPreference, String> {
    // findById(userId) inherited — that's all we need
}