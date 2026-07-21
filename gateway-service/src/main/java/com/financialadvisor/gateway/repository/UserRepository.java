package com.financialadvisor.gateway.repository;

import com.financialadvisor.gateway.model.enums.UserType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Repository
public interface UserRepository
        extends ReactiveCrudRepository<UserRepository.User, UUID> {

    @Query("SELECT * FROM users WHERE email = :email")
    Mono<User> findByEmail(String email);

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Table("users")
    class User {
        @Id
        private UUID id;
        private String email;
        @Column("full_name")
        private String fullName;
        @Column("password_hash")
        private String passwordHash;
        @Column("user_type")
        private UserType userType;
    }
}