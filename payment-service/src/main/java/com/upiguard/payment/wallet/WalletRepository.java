package com.upiguard.payment.wallet;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface WalletRepository extends JpaRepository<Wallet, Long> {

    Optional<Wallet> findByUserId(Long userId);

    boolean existsByUpiId(String upiId);

    /*
     * The ID lookups return plain values, not managed entities. If a Wallet entity were loaded before
     * findByIdForUpdate, Hibernate would hand back that cached instance with its old balance instead
     * of the row it just locked.
     */
    @Query("select w.id from Wallet w where w.userId = :userId")
    Optional<Long> findIdByUserId(@Param("userId") Long userId);

    @Query("select w.id from Wallet w where w.upiId = :upiId")
    Optional<Long> findIdByUpiId(@Param("upiId") String upiId);

    /** Balance read without a lock, used only as a fraud signal (the transfer re-reads it under lock). */
    @Query("select w.balancePaise from Wallet w where w.id = :id")
    long findBalancePaise(@Param("id") Long id);

    @Query("select u.createdAt from Wallet w join User u on u.id = w.userId where w.id = :id")
    Instant findOwnerCreatedAt(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.id = :id")
    Optional<Wallet> findByIdForUpdate(@Param("id") Long id);
}
