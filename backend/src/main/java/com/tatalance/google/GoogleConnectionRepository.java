package com.tatalance.google;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface GoogleConnectionRepository extends MongoRepository<GoogleConnection, String> {
    Optional<GoogleConnection> findByUserId(String userId);
    void deleteByUserId(String userId);
}
