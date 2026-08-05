package com.financialadvisor.budget.repository;

import com.financialadvisor.budget.model.entity.BudgetGoal;
import com.financialadvisor.budget.model.enums.Category;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BudgetGoalRepository extends JpaRepository<BudgetGoal, UUID> {

    List<BudgetGoal> findByUserId(String userId);

    Optional<BudgetGoal> findByUserIdAndCategory(String userId, Category category);

    boolean existsByUserIdAndCategory(String userId, Category category);

    Optional<BudgetGoal> findByIdAndUserId(UUID id, String userId);
}