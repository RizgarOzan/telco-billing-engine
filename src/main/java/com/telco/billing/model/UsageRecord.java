package com.telco.billing.model;

import com.telco.billing.domain.RatingEngine.UsageType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "usage_records")
public class UsageRecord {

    @Id
    @Column(name = "event_id", length = 128, nullable = false)
    private String eventId;

    @Column(name = "subscriber_id", length = 64, nullable = false)
    private String subscriberId;

    @Enumerated(EnumType.STRING)
    @Column(name = "usage_type", length = 16, nullable = false)
    private UsageType usageType;

    @Column(name = "quantity", nullable = false)
    private long quantity;

    @Column(name = "roaming", nullable = false)
    private boolean roaming;

    @Column(name = "covered_by_bundle", nullable = false)
    private long coveredByBundle;

    @Column(name = "billable_units", nullable = false)
    private long billableUnits;

    @Column(name = "charge_minor_units", nullable = false)
    private long chargeMinorUnits;

    @Column(name = "balance_after_minor_units", nullable = false)
    private long balanceAfterMinorUnits;

    @Column(name = "rated_at", nullable = false)
    private Instant ratedAt;

    protected UsageRecord() {}

    public UsageRecord(
            String eventId,
            String subscriberId,
            UsageType usageType,
            long quantity,
            boolean roaming,
            long coveredByBundle,
            long billableUnits,
            long chargeMinorUnits,
            long balanceAfterMinorUnits,
            Instant ratedAt
    ) {
        this.eventId = eventId;
        this.subscriberId = subscriberId;
        this.usageType = usageType;
        this.quantity = quantity;
        this.roaming = roaming;
        this.coveredByBundle = coveredByBundle;
        this.billableUnits = billableUnits;
        this.chargeMinorUnits = chargeMinorUnits;
        this.balanceAfterMinorUnits = balanceAfterMinorUnits;
        this.ratedAt = ratedAt;
    }

    public String getEventId() { return eventId; }
    public String getSubscriberId() { return subscriberId; }
    public UsageType getUsageType() { return usageType; }
    public long getQuantity() { return quantity; }
    public boolean isRoaming() { return roaming; }
    public long getCoveredByBundle() { return coveredByBundle; }
    public long getBillableUnits() { return billableUnits; }
    public long getChargeMinorUnits() { return chargeMinorUnits; }
    public long getBalanceAfterMinorUnits() { return balanceAfterMinorUnits; }
    public Instant getRatedAt() { return ratedAt; }
}
