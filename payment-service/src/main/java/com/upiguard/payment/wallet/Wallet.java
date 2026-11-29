package com.upiguard.payment.wallet;

import com.upiguard.payment.common.ApiException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "wallets")
public class Wallet {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, unique = true)
    private Long userId;

    @Column(name = "upi_id", nullable = false, unique = true, length = 100)
    private String upiId;

    @Column(name = "balance_paise", nullable = false)
    private long balancePaise;

    protected Wallet() {
    }

    public Wallet(Long userId, String upiId) {
        this.userId = userId;
        this.upiId = upiId;
        this.balancePaise = 0;
    }

    public void credit(long amountPaise) {
        requirePositive(amountPaise);
        balancePaise = Math.addExact(balancePaise, amountPaise);
    }

    public void debit(long amountPaise) {
        requirePositive(amountPaise);
        if (balancePaise < amountPaise) {
            throw ApiException.unprocessable("Insufficient balance");
        }
        balancePaise -= amountPaise;
    }

    private static void requirePositive(long amountPaise) {
        if (amountPaise <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public String getUpiId() {
        return upiId;
    }

    public long getBalancePaise() {
        return balancePaise;
    }
}
