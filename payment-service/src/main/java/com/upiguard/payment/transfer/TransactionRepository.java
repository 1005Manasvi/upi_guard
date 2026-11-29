package com.upiguard.payment.transfer;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.upiguard.payment.review.RingEdge;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransactionRepository extends JpaRepository<PaymentTransaction, UUID> {

    Optional<PaymentTransaction> findBySenderWalletIdAndIdempotencyKey(Long senderWalletId, String idempotencyKey);

    /** The sender sees their blocked attempts; the receiver only sees money that actually arrived. */
    @Query(value = """
            select t from PaymentTransaction t
            where t.senderWalletId = :walletId
               or (t.receiverWalletId = :walletId and t.status = com.upiguard.payment.transfer.TransactionStatus.SUCCESS)
            order by t.createdAt desc
            """,
            countQuery = """
            select count(t) from PaymentTransaction t
            where t.senderWalletId = :walletId
               or (t.receiverWalletId = :walletId and t.status = com.upiguard.payment.transfer.TransactionStatus.SUCCESS)
            """)
    Page<PaymentTransaction> findHistory(@Param("walletId") Long walletId, Pageable pageable);

    // ---- Inputs for the fraud check ----

    @Query("""
            select count(t) from PaymentTransaction t
            where t.senderWalletId = :walletId and t.createdAt > :since
              and t.status = com.upiguard.payment.transfer.TransactionStatus.SUCCESS
            """)
    long countSentSince(@Param("walletId") Long walletId, @Param("since") Instant since);

    @Query("""
            select avg(t.amountPaise) from PaymentTransaction t
            where t.senderWalletId = :walletId and t.createdAt > :since
              and t.status = com.upiguard.payment.transfer.TransactionStatus.SUCCESS
            """)
    Double averageSentSince(@Param("walletId") Long walletId, @Param("since") Instant since);

    /** Velocity counts every attempt, blocked ones too: retrying after a block is itself suspicious. */
    long countBySenderWalletIdAndCreatedAtAfter(Long senderWalletId, Instant since);

    @Query("""
            select count(t) > 0 from PaymentTransaction t
            where t.senderWalletId = :senderId and t.receiverWalletId = :receiverId
              and t.status = com.upiguard.payment.transfer.TransactionStatus.SUCCESS
            """)
    boolean hasPaidBefore(@Param("senderId") Long senderId, @Param("receiverId") Long receiverId);

    @Query("""
            select count(distinct t.senderWalletId) from PaymentTransaction t
            where t.receiverWalletId = :walletId and t.createdAt > :since
              and t.status = com.upiguard.payment.transfer.TransactionStatus.SUCCESS
            """)
    long countDistinctSendersSince(@Param("walletId") Long walletId, @Param("since") Instant since);

    // ---- Input for the mule-ring scan ----

    @Query("""
            select new com.upiguard.payment.review.RingEdge(t.id, t.senderWalletId, t.receiverWalletId,
                   t.amountPaise, t.createdAt)
            from PaymentTransaction t
            where t.status = com.upiguard.payment.transfer.TransactionStatus.SUCCESS and t.createdAt > :since
            """)
    List<RingEdge> findGraphEdgesSince(@Param("since") Instant since);
}
