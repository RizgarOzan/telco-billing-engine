package com.telco.billing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.telco.billing.domain.RatingEngine.RatingOutcome;
import com.telco.billing.domain.RatingEngine.UsageType;
import org.junit.jupiter.api.Test;

class RatingEngineTest {

    private final RatingEngine engine = new RatingEngine();

    @Test
    void domesticUsageFullyCoveredByBundleHasZeroCharge() {
        RatingOutcome out = engine.rate("POSTPAID_5G", UsageType.VOICE, 120, 1_500, false);
        assertThat(out.coveredByBundle()).isEqualTo(120);
        assertThat(out.billableUnits()).isZero();
        assertThat(out.chargeMinorUnits()).isZero();
        assertThat(out.remainingBundleAfter()).isEqualTo(1_380);
    }

    @Test
    void partialBundleExhaustionChargesOnlyOverageUnits() {
        // PREPAID_STD data overage = 4 minor units per MB
        RatingOutcome out = engine.rate("PREPAID_STD", UsageType.DATA, 500, 200, false);
        assertThat(out.coveredByBundle()).isEqualTo(200);
        assertThat(out.billableUnits()).isEqualTo(300);
        assertThat(out.chargeMinorUnits()).isEqualTo(1_200);
        assertThat(out.remainingBundleAfter()).isZero();
    }

    @Test
    void roamingBypassesDomesticBundleAndAppliesExactBigDecimalMultiplier() {
        // POSTPAID_5G voice overage = 65, roaming multiplier = 1.75 -> 10 * 65 * 1.75 = 1137.5 -> 1138 HALF_UP
        RatingOutcome out = engine.rate("POSTPAID_5G", UsageType.VOICE, 10, 1_500, true);
        assertThat(out.coveredByBundle()).isZero();
        assertThat(out.billableUnits()).isEqualTo(10);
        assertThat(out.chargeMinorUnits()).isEqualTo(1_138);
        assertThat(out.remainingBundleAfter()).isEqualTo(1_500);
    }

    @Test
    void rejectsZeroNegativeOrUnknownPlan() {
        assertThatThrownBy(() -> engine.rate("PREPAID_STD", UsageType.SMS, 0, 10, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.rate("PREPAID_STD", UsageType.SMS, -5, 10, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.rate("NON_EXISTENT", UsageType.VOICE, 5, 10, false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
