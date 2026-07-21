package com.financialadvisor.budget.repository;

import com.financialadvisor.budget.model.entity.SpendEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface SpendEventRepository extends JpaRepository<SpendEvent, UUID> {

    @Modifying
    @Query(value = "DELETE FROM spend_events WHERE user_id = :userId AND month < :cutoffMonth",
            nativeQuery = true)
    int deleteByUserIdAndMonthBefore(@Param("userId") String userId, @Param("cutoffMonth") String cutoffMonth);

    void deleteByUserIdAndMonth(String userId, String month);

}