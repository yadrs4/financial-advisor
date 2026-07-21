package com.financialadvisor.gateway.service;


import com.financialadvisor.gateway.model.LoginRequest;
import com.financialadvisor.gateway.model.LoginResponse;
import com.financialadvisor.gateway.repository.UserRepository;
import com.financialadvisor.gateway.util.JwtUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final JwtUtil jwtUtil;
    private final PasswordEncoder passwordEncoder;

    public Mono<LoginResponse> login(LoginRequest request) {
        return userRepository.findByEmail(request.getEmail())
                .switchIfEmpty(Mono.error(
                        new ResponseStatusException(
                                HttpStatus.UNAUTHORIZED, "Invalid email or password")
                ))
                .flatMap(user -> {
                    // Verify bcrypt password hash
                    if (!passwordEncoder.matches(
                            request.getPassword(), user.getPasswordHash())) {
                        return Mono.error(new ResponseStatusException(
                                HttpStatus.UNAUTHORIZED, "Invalid email or password"));
                    }

                    String token = jwtUtil.generate(user.getId(), user.getEmail(), user.getFullName(), user.getUserType());

                    log.info("Login successful: userId={}", user.getId());

                    return Mono.just(LoginResponse.builder()
                            .token(token)
                            .userId(user.getId().toString())
                            .email(user.getEmail())
                            .fullName(user.getFullName())
                            .userType(user.getUserType())
                            .expiresIn(jwtUtil.getExpiryMs())
                            .build());
                });
    }
}