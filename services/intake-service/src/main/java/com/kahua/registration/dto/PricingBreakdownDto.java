package com.kahua.registration.dto;

import com.kahua.registration.entity.FeeApplyScope;
import com.kahua.registration.entity.FeeType;
import com.kahua.registration.entity.PayStructureType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PricingBreakdownDto {

    private List<SubOperationPricingDto> subOperations;
    private int eventsSubtotalCents;
    private int priorPaidCreditCents;
    private int subOpFeesSubtotalCents;
    private List<MerchandiseLinePricingDto> merchandiseLines;
    private int merchSubtotalCents;
    private int taxableMerchSubtotalCents;
    private List<FeeLineDto> operationFees;
    private int operationFeesSubtotalCents;
    private int eventsTaxCents;
    private String eventsTaxLabel;
    private int merchTaxCents;
    private String merchTaxLabel;
    private int grandTotalCents;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubOperationPricingDto {
        private UUID subOperationId;
        private String subOperationName;
        private PayStructureType payStructureType;
        private int priorEventCount;
        private int priorPaidEventCents;
        private int newEventCount;
        private int totalEventCount;
        private int totalOwedEventCents;
        private int eventsSubtotalCents;
        private List<FeeLineDto> subOpFees;
        private int subOpFeesSubtotalCents;
        private int subOpTotalCents;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FeeLineDto {
        private UUID feeId;
        private String name;
        private FeeType feeType;
        private FeeApplyScope applyScope;
        private int amountCents;
        private int percentageBps;
        private int calculatedCents;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MerchandiseLinePricingDto {
        private UUID merchandiseId;
        private String name;
        private UUID subOperationId;
        private String variantLabel;
        private int quantity;
        private int unitPriceCents;
        private int lineTotalCents;
        private boolean isTaxable;
    }
}
