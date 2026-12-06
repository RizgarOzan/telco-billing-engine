package com.telco.billing.model;

import com.telco.billing.domain.RatingEngine.UsageType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

@Entity
@Table(name = "subscribers")
public class SubscriberAccount {

    @Id
    @Column(name = "subscriber_id", length = 64, nullable = false)
    private String subscriberId;

    @Column(name = "msisdn", length = 32, nullable = false, unique = true)
    private String msisdn;

    @Column(name = "plan_code", length = 32, nullable = false)
    private String planCode;

    @Column(name = "balance_minor_units", nullable = false)
    private long balanceMinorUnits;

    @Column(name = "included_voice_remaining", nullable = false)
    private long includedVoiceRemaining;

    @Column(name = "included_data_mb_remaining", nullable = false)
    private long includedDataMbRemaining;

    @Column(name = "included_sms_remaining", nullable = false)
    private long includedSmsRemaining;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SubscriberAccount() {}

    public SubscriberAccount(
            String subscriberId,
            String msisdn,
            String planCode,
            long balanceMinorUnits,
            long includedVoiceRemaining,
            long includedDataMbRemaining,
            long includedSmsRemaining,
            Instant now
    ) {
        this.subscriberId = subscriberId;
        this.msisdn = msisdn;
        this.planCode = planCode;
        this.balanceMinorUnits = balanceMinorUnits;
        this.includedVoiceRemaining = includedVoiceRemaining;
        this.includedDataMbRemaining = includedDataMbRemaining;
        this.includedSmsRemaining = includedSmsRemaining;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public long getRemainingBundle(UsageType type) {
        return switch (type) {
            case VOICE -> includedVoiceRemaining;
            case DATA -> includedDataMbRemaining;
            case SMS -> includedSmsRemaining;
        };
    }

    public void applyCharge(UsageType type, long newBundleRemaining, long chargeMinorUnits, Instant now) {
        switch (type) {
            case VOICE -> this.includedVoiceRemaining = newBundleRemaining;
            case DATA -> this.includedDataMbRemaining = newBundleRemaining;
            case SMS -> this.includedSmsRemaining = newBundleRemaining;
        }
        this.balanceMinorUnits -= chargeMinorUnits;
        this.updatedAt = now;
    }

    public String getSubscriberId() { return subscriberId; }
    public String getMsisdn() { return msisdn; }
    public String getPlanCode() { return planCode; }
    public long getBalanceMinorUnits() { return balanceMinorUnits; }
    public long getIncludedVoiceRemaining() { return includedVoiceRemaining; }
    public long getIncludedDataMbRemaining() { return includedDataMbRemaining; }
    public long getIncludedSmsRemaining() { return includedSmsRemaining; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
