package com.tatalance.agent;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface AgentTaskRepository extends MongoRepository<AgentTask, String> {
    Optional<AgentTask> findByIdAndUserId(String id, String userId);
    List<AgentTask> findByUserIdOrderByCreatedAtDesc(String userId);
    List<AgentTask> findByUserIdAndTypeOrderByCreatedAtAsc(String userId, String type);
    List<AgentTask> findByUserIdAndTypeAndProfileIdOrderByCreatedAtAsc(String userId, String type, String profileId);
    List<AgentTask> findByUserIdAndStatusInOrderByCreatedAtDesc(String userId, Collection<AgentTaskStatus> statuses);
    long countByUserIdAndStatus(String userId, AgentTaskStatus status);
    long deleteByUserIdAndType(String userId, String type);
    long deleteByUserIdAndTypeAndProfileId(String userId, String type, String profileId);
}
