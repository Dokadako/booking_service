package com.dokadako.booking.user;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    @Query("select u.email from User u where u.role = :role")
    List<String> findEmailsByRole(Role role);

    boolean existsByEmail(String email);
}
