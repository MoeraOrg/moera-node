package org.moera.node.data;

import java.sql.Timestamp;
import java.util.Collection;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PendingJobRepository extends JpaRepository<PendingJob, UUID> {

    @Query("select pj from PendingJob pj where pj.waitUntil is null or pj.waitUntil < ?1")
    Collection<PendingJob> findAllBefore(Timestamp timestamp);

    @Query(value = "select pg_advisory_xact_lock(hashtextextended('pending-job:' || ?1, 0))", nativeQuery = true)
    void lockSubmission(String identity);

    @Query("select pj.parameters from PendingJob pj where (pj.nodeId = ?1 or ?1 is null) and pj.jobType = ?2")
    Collection<String> findParametersByNodeIdAndType(UUID nodeId, String jobType);

    @Query("select count(*) from PendingJob pj where pj.jobType = ?1")
    int countByType(String jobType);

}
