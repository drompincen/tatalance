package com.tatalance.agent;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface ApiKeyRepository extends MongoRepository<ApiKey, String> {
    Optional<ApiKey> findByKeyPrefix(String keyPrefix);
    List<ApiKey> findByUserIdOrderByCreatedAtDesc(String userId);
    Optional<ApiKey> findByIdAndUserId(String id, String userId);
}
