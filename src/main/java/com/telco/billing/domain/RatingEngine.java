package com.telco.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * Pure, deterministic tiered tariff rating engine.
 * Uses integer minor units (kurus/cents) and BigDecimal for roaming/tiered multipliers
 * so monetary calculations never suffer from IEEE-754 floating-point drift.
 */
public final class RatingEngine {

    public enum UsageType {
        VOICE,
        DATA,
        SMS
    }

    public record TariffPlan(
            String planCode,
            long includedVoiceMinutes,
            long includedDataMb,
            long includedSms,
            long voiceOverageMinorPerMin,
            long dataOverageMinorPerMb,
            long smsOverageMinorPerUnit,
            BigDecimal roamingMultiplier
    ) {}

    public record RatingOutcome(
            long coveredByBundle,
            long billableUnits,
            long chargeMinorUnits,
            long remainingBundleAfter
    ) {}

    private static final Map<String, TariffPlan> PLANS = Map.of(
            "PREPAID_STD", new TariffPlan("PREPAID_STD", 500, 10_240, 250, 95, 4, 45, new BigDecimal("2.50")),
            "POSTPAID_5G", new TariffPlan("POSTPAID_5G", 1_500, 51_200, 1_000, 65, 2, 30, new BigDecimal("1.75")),
            "ENTERPRISE_UNLIMITED", new TariffPlan("ENTERPRISE_UNLIMITED", 10_000, 204_800, 5_000, 40, 1, 20, new BigDecimal("1.25"))
    );

    public TariffPlan resolvePlan(String planCode) {
        TariffPlan plan = PLANS.get(planCode);
        if (plan == null) {
            throw new IllegalArgumentException("Unknown tariff plan: " + planCode);
        }
        return plan;
    }

    public RatingOutcome rate(String planCode, UsageType usageType, long quantity, long currentBundleRemaining, boolean roaming) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Usage quantity must be positive, got: " + quantity);
        }
        if (currentBundleRemaining < 0) {
            throw new IllegalArgumentException("Remaining bundle cannot be negative: " + currentBundleRemaining);
        }

        TariffPlan plan = resolvePlan(planCode);
        long covered = roaming ? 0L : Math.min(quantity, currentBundleRemaining);
        long billable = quantity - covered;
        long remainingAfter = currentBundleRemaining - covered;

        if (billable == 0) {
            return new RatingOutcome(covered, 0L, 0L, remainingAfter);
        }

        long baseRateMinor = switch (usageType) {
            case VOICE -> plan.voiceOverageMinorPerMin();
            case DATA -> plan.dataOverageMinorPerMb();
            case SMS -> plan.smsOverageMinorPerUnit();
        };

        BigDecimal rawCharge = BigDecimal.valueOf(billable).multiply(BigDecimal.valueOf(baseRateMinor));
        if (roaming) {
            rawCharge = rawCharge.multiply(plan.roamingMultiplier());
        }
        long finalMinorUnits = rawCharge.setScale(0, RoundingMode.HALF_UP).longValueExact();
        return new RatingOutcome(covered, billable, finalMinorUnits, remainingAfter);
    }
}
