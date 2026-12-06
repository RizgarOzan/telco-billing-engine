package com.telco.billing.api;

import com.telco.billing.domain.RatingEngine.UsageType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

public final class BillingDtos {

    private BillingDtos() {}

    public record CreateSubscriberRequest(
            @NotBlank String subscriberId,
            @NotBlank String msisdn,
            @NotBlank String planCode,
            @Min(0) long initialBalanceMinorUnits
    ) {}

    public record UsageEventRequest(
            @NotBlank String eventId,
            @NotBlank String subscriberId,
            @NotNull UsageType usageType,
            @Min(1) long quantity,
            boolean roaming
    ) {}

    public record RatingResponse(
            String eventId,
            String subscriberId,
            UsageType usageType,
            long quantity,
            boolean roaming,
            boolean duplicate,
            long coveredByBundle,
            long billableUnits,
            long chargeMinorUnits,
            long balanceAfterMinorUnits,
            Instant ratedAt
    ) {}

    public record SubscriberLedgerResponse(
            String subscriberId,
            String msisdn,
            String planCode,
            long balanceMinorUnits,
            long includedVoiceRemaining,
            long includedDataMbRemaining,
            long includedSmsRemaining,
            long version,
            List<RatingResponse> recentUsage
    ) {}

    public record RatedOutboxPayload(
            String eventId,
            String subscriberId,
            UsageType usageType,
            long quantity,
            boolean roaming,
            long chargeMinorUnits,
            long balanceAfterMinorUnits,
            Instant ratedAt
    ) {}
}
