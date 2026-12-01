package com.upiguard.payment.review;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/*
 * Updates are single targeted UPDATE statements, not "load entity, change it, save it". Report generation
 * takes many seconds outside any DB transaction; saving a whole stale entity afterwards could silently
 * undo a resolution another admin made in the meantime.
 * clearAutomatically: a bulk UPDATE bypasses Hibernate's cache, so the cache is cleared afterwards;
 * otherwise re-reading the case in the same transaction would return the old, pre-update entity.
 */
public interface ReviewCaseRepository extends JpaRepository<ReviewCase, Long> {

    Page<ReviewCase> findByStatusOrderByPriorityDescCreatedAtAsc(ReviewCase.Status status, Pageable pageable);

    boolean existsByRingFingerprint(String fingerprint);

    List<ReviewCase> findByStatusIn(List<ReviewCase.Status> statuses);

    /** Returns 0 if the case is already resolved, so two admins can't both resolve it. */
    @Modifying(clearAutomatically = true)
    @Query("""
            update ReviewCase c set c.status = :outcome, c.resolvedAt = :now, c.resolvedBy = :adminId,
                   c.resolutionNote = :note
            where c.id = :id and c.status = com.upiguard.payment.review.ReviewCase.Status.OPEN
            """)
    int resolveIfOpen(@Param("id") Long id, @Param("outcome") ReviewCase.Status outcome,
                      @Param("now") Instant now, @Param("adminId") Long adminId, @Param("note") String note);

    /** Own short transaction: the caller deliberately has none while it waits for the LLM. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update ReviewCase c set c.report = :report, c.reportSource = :source where c.id = :id")
    int saveReport(@Param("id") Long id, @Param("report") String report, @Param("source") String source);

    /** A ring that is still open gets its latest picture (new victims, new amounts); resolved ones are left alone. */
    @Modifying(clearAutomatically = true)
    @Query("""
            update ReviewCase c set c.ringDetails = :details, c.priority = :priority
            where c.ringFingerprint = :fingerprint and c.status = com.upiguard.payment.review.ReviewCase.Status.OPEN
            """)
    int refreshOpenRing(@Param("fingerprint") String fingerprint, @Param("priority") double priority,
                        @Param("details") String details);
}
