package com.kahua.registration.service;

import com.kahua.registration.dto.CancellationRepriceResultDto;
import com.kahua.registration.dto.MerchandiseLineItemRequestDto;
import com.kahua.registration.dto.PricingBreakdownDto;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PayStructurePricingServiceTest {

    @Mock
    private RegistrationSubOperationRepository subOperationRepository;
    @Mock
    private RegistrationFeeRepository feeRepository;
    @Mock
    private RegistrationMerchandiseRepository merchandiseRepository;
    @Mock
    private RegistrationTaxConfigRepository taxConfigRepository;
    @Mock
    private RegistrationOptionRepository optionRepository;
    @Mock
    private RegistrationSubmissionRepository submissionRepository;
    @Mock
    private RegistrationSubmissionSelectionRepository selectionRepository;
    @Mock
    private RegistrationSubmissionMerchandiseRepository submissionMerchandiseRepository;

    @InjectMocks
    private PayStructurePricingService pricingService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private UUID formId;
    private UUID versionId;
    private RegistrationForm form;
    private RegistrationFormVersion version;

    @BeforeEach
    void setUp() {
        formId = UUID.randomUUID();
        versionId = UUID.randomUUID();
        form = RegistrationForm.builder().id(formId).orgId(UUID.randomUUID()).slug("test-form").title("Test").build();
        version = RegistrationFormVersion.builder().id(versionId).form(form).version(1).build();

        lenient().when(feeRepository.findByFormVersionIdAndIsActiveTrueOrderBySortOrderAsc(versionId)).thenReturn(List.of());
        lenient().when(taxConfigRepository.findByFormVersionId(versionId)).thenReturn(Optional.empty());
        lenient().when(submissionRepository.findByFormIdAndAccountUserIdAndStatusIn(eq(formId), any(), any())).thenReturn(List.of());
        lenient().when(submissionRepository.findByFormIdAndStatusIn(eq(formId), any())).thenReturn(List.of());
    }

    @Test
    void flatPayStructureChargesSingleFlatFeeRegardlessOfEventCount() {
        UUID subOpId = UUID.randomUUID();
        RegistrationSubOperation subOp = RegistrationSubOperation.builder()
                .id(subOpId).formVersion(version).name("Tournament").isDefault(true)
                .payStructureType(PayStructureType.FLAT).flatFeeCents(7500).build();
        when(subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)).thenReturn(List.of(subOp));

        RegistrationOption opt1 = option(UUID.randomUUID(), subOp, 0);
        RegistrationOption opt2 = option(UUID.randomUUID(), subOp, 0);
        when(optionRepository.findById(opt1.getId())).thenReturn(Optional.of(opt1));
        when(optionRepository.findById(opt2.getId())).thenReturn(Optional.of(opt2));

        PricingBreakdownDto result = pricingService.calculateQuote(
                version, List.of(opt1.getId(), opt2.getId()), List.of(), "user-1", null);

        assertThat(result.getEventsSubtotalCents()).isEqualTo(7500);
        assertThat(result.getGrandTotalCents()).isEqualTo(7500);
        assertThat(result.getSubOperations()).hasSize(1);
        assertThat(result.getSubOperations().get(0).getNewEventCount()).isEqualTo(2);
    }

    @Test
    void perEventPayStructureAndLegacyFallback() {
        UUID subOpId = UUID.randomUUID();
        RegistrationSubOperation subOp = RegistrationSubOperation.builder()
                .id(subOpId).formVersion(version).name("Divisions").isDefault(true)
                .payStructureType(PayStructureType.PER_EVENT).perEventFeeCents(3500).build();
        when(subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)).thenReturn(List.of(subOp));

        RegistrationOption opt1 = option(UUID.randomUUID(), subOp, 0);
        RegistrationOption opt2 = option(UUID.randomUUID(), subOp, 0);
        when(optionRepository.findById(opt1.getId())).thenReturn(Optional.of(opt1));
        when(optionRepository.findById(opt2.getId())).thenReturn(Optional.of(opt2));

        PricingBreakdownDto result = pricingService.calculateQuote(
                version, List.of(opt1.getId(), opt2.getId()), List.of(), "user-1", null);
        assertThat(result.getEventsSubtotalCents()).isEqualTo(7000);

        // Fallback when perEventFeeCents == 0
        subOp.setPerEventFeeCents(0);
        opt1.setMetadataJson(objectMapper.createObjectNode().put("feeCents", 4000));
        opt2.setMetadataJson(objectMapper.createObjectNode().put("feeCents", 2500));

        PricingBreakdownDto fallbackResult = pricingService.calculateQuote(
                version, List.of(opt1.getId(), opt2.getId()), List.of(), "user-1", null);
        assertThat(fallbackResult.getEventsSubtotalCents()).isEqualTo(6500);
    }

    @Test
    void tieredPayStructureWithRepeatRegistrationMemoryAcrossSessions() {
        UUID subOpId = UUID.randomUUID();
        RegistrationSubOperation subOp = RegistrationSubOperation.builder()
                .id(subOpId).formVersion(version).name("Kumite").isDefault(true)
                .payStructureType(PayStructureType.TIERED)
                .firstEventFeeCents(10000)
                .additionalEventFeeCents(2000)
                .build();
        when(subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)).thenReturn(List.of(subOp));

        RegistrationOption opt1 = option(UUID.randomUUID(), subOp, 0);
        RegistrationOption opt2 = option(UUID.randomUUID(), subOp, 0);
        when(optionRepository.findById(opt2.getId())).thenReturn(Optional.of(opt2));

        // Prior active submission with 1 event where $100 was paid
        UUID priorSubId = UUID.randomUUID();
        PricingBreakdownDto priorBreakdown = PricingBreakdownDto.builder()
                .subOperations(List.of(PricingBreakdownDto.SubOperationPricingDto.builder()
                        .subOperationId(subOpId)
                        .eventsSubtotalCents(10000)
                        .build()))
                .build();
        RegistrationSubmission priorSub = RegistrationSubmission.builder()
                .id(priorSubId).form(form).formVersion(version).accountUserId("user-1")
                .status(SubmissionStatus.SUBMITTED)
                .pricingBreakdownJson(objectMapper.valueToTree(priorBreakdown))
                .build();
        when(submissionRepository.findByFormIdAndAccountUserIdAndStatusIn(eq(formId), eq("user-1"), any()))
                .thenReturn(List.of(priorSub));
        when(selectionRepository.findBySubmissionId(priorSubId)).thenReturn(List.of(
                RegistrationSubmissionSelection.builder().submission(priorSub).option(opt1).status(SelectionStatus.ACTIVE).build()
        ));

        PricingBreakdownDto session2Quote = pricingService.calculateQuote(
                version, List.of(opt2.getId()), List.of(), "user-1", null);

        assertThat(session2Quote.getSubOperations()).hasSize(1);
        PricingBreakdownDto.SubOperationPricingDto sub = session2Quote.getSubOperations().get(0);
        assertThat(sub.getPriorEventCount()).isEqualTo(1);
        assertThat(sub.getPriorPaidEventCents()).isEqualTo(10000);
        assertThat(sub.getNewEventCount()).isEqualTo(1);
        assertThat(sub.getTotalEventCount()).isEqualTo(2);
        assertThat(sub.getTotalOwedEventCents()).isEqualTo(12000);
        assertThat(sub.getEventsSubtotalCents()).isEqualTo(2000);
        assertThat(session2Quote.getGrandTotalCents()).isEqualTo(2000);
    }

    @Test
    void partialCancellationRepricingDropsFirstTierAndRefundsAdditionalDelta() {
        UUID subOpId = UUID.randomUUID();
        RegistrationSubOperation subOp = RegistrationSubOperation.builder()
                .id(subOpId).formVersion(version).name("Events").isDefault(true)
                .payStructureType(PayStructureType.TIERED)
                .firstEventFeeCents(10000)
                .additionalEventFeeCents(2000)
                .build();
        when(subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)).thenReturn(List.of(subOp));

        RegistrationOption optA = option(UUID.randomUUID(), subOp, 0);
        RegistrationOption optB = option(UUID.randomUUID(), subOp, 0);

        UUID subId = UUID.randomUUID();
        RegistrationSubmission submission = RegistrationSubmission.builder()
                .id(subId).form(form).formVersion(version).accountUserId("user-1")
                .status(SubmissionStatus.SUBMITTED).build();

        when(selectionRepository.findBySubmissionIdAndStatus(subId, SelectionStatus.ACTIVE)).thenReturn(List.of(
                RegistrationSubmissionSelection.builder().submission(submission).option(optA).status(SelectionStatus.ACTIVE).build(),
                RegistrationSubmissionSelection.builder().submission(submission).option(optB).status(SelectionStatus.ACTIVE).build()
        ));
        when(submissionMerchandiseRepository.findBySubmissionId(subId)).thenReturn(List.of());

        CancellationRepriceResultDto reprice = pricingService.computeCancellationReprice(submission, List.of(optA.getId()));

        assertThat(reprice.getPreviousEventsOwedCents()).isEqualTo(12000);
        assertThat(reprice.getNewEventsOwedCents()).isEqualTo(10000);
        assertThat(reprice.getRefundDeltaCents()).isEqualTo(2000);
    }

    @Test
    void subOpFeesStackedOperationFeesStandaloneMerchAndSeparateTaxes() {
        UUID subOpId = UUID.randomUUID();
        RegistrationSubOperation subOp = RegistrationSubOperation.builder()
                .id(subOpId).formVersion(version).name("Main").isDefault(true)
                .payStructureType(PayStructureType.PER_EVENT).perEventFeeCents(10000).build();
        when(subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)).thenReturn(List.of(subOp));

        RegistrationOption opt1 = option(UUID.randomUUID(), subOp, 0);
        when(optionRepository.findById(opt1.getId())).thenReturn(Optional.of(opt1));

        // Sub-op fee: $5.00 flat
        RegistrationFee subOpFee = RegistrationFee.builder()
                .id(UUID.randomUUID()).formVersion(version).subOperation(subOp).name("Division Admin Fee")
                .feeType(FeeType.FLAT).amountCents(500).applyScope(FeeApplyScope.PER_SUB_OP).isActive(true).build();
        // Op-level fee: 3% (300 bps) stacked on (events + subOpFees + merch)
        RegistrationFee opFee = RegistrationFee.builder()
                .id(UUID.randomUUID()).formVersion(version).subOperation(null).name("Processing Fee")
                .feeType(FeeType.PERCENTAGE).percentageBps(300).applyScope(FeeApplyScope.PER_ORDER).isActive(true).build();
        when(feeRepository.findByFormVersionIdAndIsActiveTrueOrderBySortOrderAsc(versionId))
                .thenReturn(List.of(subOpFee, opFee));

        // Merch: taxable shirt ($20) + non-taxable sticker ($5)
        UUID shirtId = UUID.randomUUID();
        UUID stickerId = UUID.randomUUID();
        RegistrationMerchandise shirt = RegistrationMerchandise.builder()
                .id(shirtId).formVersion(version).name("T-Shirt").priceCents(2000)
                .variantsJson(JsonNodeFactory.instance.arrayNode())
                .isTaxable(true).isActive(true).build();
        RegistrationMerchandise sticker = RegistrationMerchandise.builder()
                .id(stickerId).formVersion(version).name("Sticker").priceCents(500)
                .variantsJson(JsonNodeFactory.instance.arrayNode())
                .isTaxable(false).isActive(true).build();
        when(merchandiseRepository.findById(shirtId)).thenReturn(Optional.of(shirt));
        when(merchandiseRepository.findById(stickerId)).thenReturn(Optional.of(sticker));

        // Separate taxes: 5% (500 bps) on events+subOpFees, 8% (800 bps) on taxable merch
        RegistrationTaxConfig taxConfig = RegistrationTaxConfig.builder()
                .id(UUID.randomUUID()).formVersion(version)
                .eventsTaxEnabled(true).eventsTaxBps(500).eventsTaxLabel("Event Tax")
                .merchTaxEnabled(true).merchTaxBps(800).merchTaxLabel("Sales Tax")
                .build();
        when(taxConfigRepository.findByFormVersionId(versionId)).thenReturn(Optional.of(taxConfig));

        PricingBreakdownDto full = pricingService.calculateQuote(
                version,
                List.of(opt1.getId()),
                List.of(
                        MerchandiseLineItemRequestDto.builder().merchandiseId(shirtId).quantity(1).build(),
                        MerchandiseLineItemRequestDto.builder().merchandiseId(stickerId).quantity(1).build()
                ),
                "user-1", null);

        // events = 10000, subOpFee = 500, merch = 2500 (taxable = 2000)
        // stackBase = 10000 + 500 + 2500 = 13000 -> 3% opFee = 390
        // eventsTax = 5% of (10000 + 500) = 525
        // merchTax = 8% of 2000 = 160
        // grandTotal = 10000 + 500 + 2500 + 390 + 525 + 160 = 14075
        assertThat(full.getEventsSubtotalCents()).isEqualTo(10000);
        assertThat(full.getSubOpFeesSubtotalCents()).isEqualTo(500);
        assertThat(full.getMerchSubtotalCents()).isEqualTo(2500);
        assertThat(full.getTaxableMerchSubtotalCents()).isEqualTo(2000);
        assertThat(full.getOperationFeesSubtotalCents()).isEqualTo(390);
        assertThat(full.getEventsTaxCents()).isEqualTo(525);
        assertThat(full.getMerchTaxCents()).isEqualTo(160);
        assertThat(full.getGrandTotalCents()).isEqualTo(14075);

        // Standalone merchandise order (0 events selected)
        PricingBreakdownDto standaloneMerch = pricingService.calculateQuote(
                version,
                List.of(),
                List.of(MerchandiseLineItemRequestDto.builder().merchandiseId(shirtId).quantity(2).build()),
                "user-1", null);

        // merch = 4000, opFee = 3% of 4000 = 120, merchTax = 8% of 4000 = 320, grandTotal = 4440
        assertThat(standaloneMerch.getEventsSubtotalCents()).isZero();
        assertThat(standaloneMerch.getMerchSubtotalCents()).isEqualTo(4000);
        assertThat(standaloneMerch.getOperationFeesSubtotalCents()).isEqualTo(120);
        assertThat(standaloneMerch.getEventsTaxCents()).isZero();
        assertThat(standaloneMerch.getMerchTaxCents()).isEqualTo(320);
        assertThat(standaloneMerch.getGrandTotalCents()).isEqualTo(4440);
    }

    private RegistrationOption option(UUID id, RegistrationSubOperation subOp, int feeCents) {
        ObjectNode meta = objectMapper.createObjectNode();
        if (feeCents > 0) {
            meta.put("feeCents", feeCents);
        }
        return RegistrationOption.builder()
                .id(id)
                .formVersion(version)
                .subOperation(subOp)
                .optionType("DIVISION")
                .label("Option " + id.toString().substring(0, 4))
                .metadataJson(meta)
                .visibleToRolesJson(JsonNodeFactory.instance.arrayNode())
                .build();
    }
}
