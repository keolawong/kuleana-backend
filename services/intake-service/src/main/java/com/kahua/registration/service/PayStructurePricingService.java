package com.kahua.registration.service;

import com.kahua.registration.dto.CancellationRepriceResultDto;
import com.kahua.registration.dto.MerchandiseLineItemRequestDto;
import com.kahua.registration.dto.PricingBreakdownDto;
import com.kahua.registration.dto.PricingBreakdownDto.FeeLineDto;
import com.kahua.registration.dto.PricingBreakdownDto.MerchandiseLinePricingDto;
import com.kahua.registration.dto.PricingBreakdownDto.SubOperationPricingDto;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PayStructurePricingService {

    private static final List<SubmissionStatus> ACTIVE_PRIOR_STATUSES =
            List.of(SubmissionStatus.SUBMITTED, SubmissionStatus.WAITLISTED);

    private final RegistrationSubOperationRepository subOperationRepository;
    private final RegistrationFeeRepository feeRepository;
    private final RegistrationMerchandiseRepository merchandiseRepository;
    private final RegistrationTaxConfigRepository taxConfigRepository;
    private final RegistrationOptionRepository optionRepository;
    private final RegistrationSubmissionRepository submissionRepository;
    private final RegistrationSubmissionSelectionRepository selectionRepository;
    private final RegistrationSubmissionMerchandiseRepository submissionMerchandiseRepository;

    @Transactional(readOnly = true)
    public PricingBreakdownDto calculateQuote(
            RegistrationFormVersion version,
            List<UUID> selectedOptionIds,
            List<MerchandiseLineItemRequestDto> merchandiseItems,
            String userId,
            String participantEmail) {
        return calculateQuote(version, selectedOptionIds, merchandiseItems, userId, participantEmail, null);
    }

    @Transactional(readOnly = true)
    public PricingBreakdownDto calculateQuote(
            RegistrationFormVersion version,
            List<UUID> selectedOptionIds,
            List<MerchandiseLineItemRequestDto> merchandiseItems,
            String userId,
            String participantEmail,
            UUID excludeSubmissionId) {

        List<RegistrationOption> selectedOptions = resolveSelectedOptions(version.getId(), selectedOptionIds);
        return calculateQuoteForOptions(version, selectedOptions, merchandiseItems, userId, participantEmail, excludeSubmissionId);
    }

    @Transactional(readOnly = true)
    public PricingBreakdownDto calculateQuoteForOptions(
            RegistrationFormVersion version,
            List<RegistrationOption> selectedOptions,
            List<MerchandiseLineItemRequestDto> merchandiseItems,
            String userId,
            String participantEmail,
            UUID excludeSubmissionId) {

        UUID formVersionId = version.getId();
        UUID formId = version.getForm().getId();

        List<RegistrationSubOperation> subOps = subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(formVersionId);
        RegistrationSubOperation defaultSubOp = resolveDefaultSubOp(subOps);
        Map<UUID, RegistrationSubOperation> subOpById = subOps.stream()
                .collect(Collectors.toMap(RegistrationSubOperation::getId, s -> s, (a, b) -> a, LinkedHashMap::new));

        List<RegistrationFee> activeFees = feeRepository.findByFormVersionIdAndIsActiveTrueOrderBySortOrderAsc(formVersionId);
        RegistrationTaxConfig taxConfig = taxConfigRepository.findByFormVersionId(formVersionId).orElse(null);

        // 1. Group selected options by subOperationId (null key only if form version has no sub-operations at all)
        Map<UUID, List<RegistrationOption>> optionsBySubOp = new LinkedHashMap<>();
        if (selectedOptions != null) {
            for (RegistrationOption opt : selectedOptions) {
                UUID subOpId = resolveEffectiveSubOpId(opt, defaultSubOp);
                optionsBySubOp.computeIfAbsent(subOpId, k -> new ArrayList<>()).add(opt);
            }
        }

        // 2. Compute repeat registration memory per sub-operation
        Map<UUID, PriorSubOpStats> priorStatsBySubOp = computePriorSubOpStats(
                formId, userId, participantEmail, excludeSubmissionId, defaultSubOp);

        // 3. Price each sub-operation that has new selections (and preserve deterministic order)
        List<UUID> orderedSubOpKeys = new ArrayList<>();
        for (RegistrationSubOperation subOp : subOps) {
            if (optionsBySubOp.containsKey(subOp.getId())) {
                orderedSubOpKeys.add(subOp.getId());
            }
        }
        for (UUID key : optionsBySubOp.keySet()) {
            if (!orderedSubOpKeys.contains(key)) {
                orderedSubOpKeys.add(key);
            }
        }

        List<SubOperationPricingDto> subOpBreakdowns = new ArrayList<>();
        int totalEventsSubtotalCents = 0;
        int totalPriorPaidCreditCents = 0;
        int totalSubOpFeesSubtotalCents = 0;
        int totalNewEventCount = 0;

        for (UUID subOpId : orderedSubOpKeys) {
            List<RegistrationOption> newOpts = optionsBySubOp.getOrDefault(subOpId, List.of());
            if (newOpts.isEmpty()) {
                continue;
            }
            RegistrationSubOperation subOp = subOpId != null ? subOpById.get(subOpId) : null;
            PriorSubOpStats prior = priorStatsBySubOp.getOrDefault(subOpId, new PriorSubOpStats(0, 0));

            SubOperationPricingDto subOpPricing = priceSubOperation(subOp, newOpts, prior, activeFees);
            subOpBreakdowns.add(subOpPricing);

            totalEventsSubtotalCents += subOpPricing.getEventsSubtotalCents();
            totalPriorPaidCreditCents += subOpPricing.getPriorPaidEventCents();
            totalSubOpFeesSubtotalCents += subOpPricing.getSubOpFeesSubtotalCents();
            totalNewEventCount += subOpPricing.getNewEventCount();
        }

        // 4. Price merchandise (supports both sub-op and operation-level, including standalone merch orders)
        List<MerchandiseLinePricingDto> merchLines = priceMerchandise(formVersionId, merchandiseItems);
        int merchSubtotalCents = merchLines.stream().mapToInt(MerchandiseLinePricingDto::getLineTotalCents).sum();
        int taxableMerchSubtotalCents = merchLines.stream()
                .filter(MerchandiseLinePricingDto::isTaxable)
                .mapToInt(MerchandiseLinePricingDto::getLineTotalCents)
                .sum();

        // 5. Stack operation-level fees (subOperation == null) on top of (eventsSubtotal + subOpFeesSubtotal + merchSubtotal)
        int stackBaseCents = totalEventsSubtotalCents + totalSubOpFeesSubtotalCents + merchSubtotalCents;
        boolean hasAnyOrderItems = totalNewEventCount > 0 || !merchLines.isEmpty();
        List<FeeLineDto> opFeeLines = new ArrayList<>();
        int opFeesSubtotalCents = 0;
        if (hasAnyOrderItems) {
            int activeSubOpCount = subOpBreakdowns.size();
            for (RegistrationFee fee : activeFees) {
                if (fee.getSubOperation() != null) {
                    continue;
                }
                int feeCents = calculateFeeCents(fee, stackBaseCents, totalNewEventCount, Math.max(1, activeSubOpCount));
                opFeeLines.add(FeeLineDto.builder()
                        .feeId(fee.getId())
                        .name(fee.getName())
                        .feeType(fee.getFeeType())
                        .applyScope(fee.getApplyScope())
                        .amountCents(fee.getAmountCents())
                        .percentageBps(fee.getPercentageBps())
                        .calculatedCents(feeCents)
                        .build());
                opFeesSubtotalCents += feeCents;
            }
        }

        // 6. Separate taxes: eventsTax on (eventsSubtotal + subOpFeesSubtotal), merchTax on taxableMerchSubtotal
        int eventsTaxCents = 0;
        String eventsTaxLabel = null;
        int merchTaxCents = 0;
        String merchTaxLabel = null;
        if (taxConfig != null) {
            if (Boolean.TRUE.equals(taxConfig.getEventsTaxEnabled()) && taxConfig.getEventsTaxBps() > 0) {
                eventsTaxCents = applyBps(totalEventsSubtotalCents + totalSubOpFeesSubtotalCents, taxConfig.getEventsTaxBps());
                eventsTaxLabel = taxConfig.getEventsTaxLabel();
            }
            if (Boolean.TRUE.equals(taxConfig.getMerchTaxEnabled()) && taxConfig.getMerchTaxBps() > 0) {
                merchTaxCents = applyBps(taxableMerchSubtotalCents, taxConfig.getMerchTaxBps());
                merchTaxLabel = taxConfig.getMerchTaxLabel();
            }
        }

        int grandTotalCents = totalEventsSubtotalCents
                + totalSubOpFeesSubtotalCents
                + merchSubtotalCents
                + opFeesSubtotalCents
                + eventsTaxCents
                + merchTaxCents;

        return PricingBreakdownDto.builder()
                .subOperations(subOpBreakdowns)
                .eventsSubtotalCents(totalEventsSubtotalCents)
                .priorPaidCreditCents(totalPriorPaidCreditCents)
                .subOpFeesSubtotalCents(totalSubOpFeesSubtotalCents)
                .merchandiseLines(merchLines)
                .merchSubtotalCents(merchSubtotalCents)
                .taxableMerchSubtotalCents(taxableMerchSubtotalCents)
                .operationFees(opFeeLines)
                .operationFeesSubtotalCents(opFeesSubtotalCents)
                .eventsTaxCents(eventsTaxCents)
                .eventsTaxLabel(eventsTaxLabel)
                .merchTaxCents(merchTaxCents)
                .merchTaxLabel(merchTaxLabel)
                .grandTotalCents(grandTotalCents)
                .build();
    }

    /**
     * Re-prices remaining active events on a submission when one or more selections are cancelled/removed.
     * Example: TIERED ($100 first, $20 additional). Paid $120 for Event A + Event B. Cancel Event A ->
     * Event B re-prices to $100, so refund delta = $120 - $100 = $20.
     */
    @Transactional(readOnly = true)
    public CancellationRepriceResultDto computeCancellationReprice(
            RegistrationSubmission submission,
            Collection<UUID> cancelledOptionIds) {

        RegistrationFormVersion version = submission.getFormVersion();
        UUID formVersionId = version.getId();
        UUID formId = submission.getForm().getId();

        List<RegistrationSubOperation> subOps = subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(formVersionId);
        RegistrationSubOperation defaultSubOp = resolveDefaultSubOp(subOps);
        Map<UUID, RegistrationSubOperation> subOpById = subOps.stream()
                .collect(Collectors.toMap(RegistrationSubOperation::getId, s -> s, (a, b) -> a, LinkedHashMap::new));

        List<RegistrationSubmissionSelection> activeSelections = selectionRepository
                .findBySubmissionIdAndStatus(submission.getId(), SelectionStatus.ACTIVE);

        Set<UUID> cancelledSet = cancelledOptionIds != null ? Set.copyOf(cancelledOptionIds) : Set.of();

        List<RegistrationOption> beforeOptions = activeSelections.stream()
                .map(RegistrationSubmissionSelection::getOption)
                .toList();
        List<RegistrationOption> remainingOptions = activeSelections.stream()
                .map(RegistrationSubmissionSelection::getOption)
                .filter(opt -> !cancelledSet.contains(opt.getId()))
                .toList();

        String email = extractEmail(submission.getParticipantProfileJson());
        Map<UUID, PriorSubOpStats> otherPriorStats = computePriorSubOpStats(
                formId, submission.getAccountUserId(), email, submission.getId(), defaultSubOp);

        int previousTotalOwed = computeTotalEventsOwed(beforeOptions, otherPriorStats, subOpById, defaultSubOp);
        int newTotalOwed = computeTotalEventsOwed(remainingOptions, otherPriorStats, subOpById, defaultSubOp);
        int refundDelta = Math.max(0, previousTotalOwed - newTotalOwed);

        List<MerchandiseLineItemRequestDto> existingMerch = submissionMerchandiseRepository.findBySubmissionId(submission.getId())
                .stream()
                .map(m -> MerchandiseLineItemRequestDto.builder()
                        .merchandiseId(m.getMerchandise().getId())
                        .variantLabel(m.getVariantLabel())
                        .quantity(m.getQuantity())
                        .build())
                .toList();

        PricingBreakdownDto updatedBreakdown = calculateQuoteForOptions(
                version, remainingOptions, existingMerch, submission.getAccountUserId(), email, submission.getId());

        return CancellationRepriceResultDto.builder()
                .previousEventsOwedCents(previousTotalOwed)
                .newEventsOwedCents(newTotalOwed)
                .refundDeltaCents(refundDelta)
                .updatedBreakdown(updatedBreakdown)
                .build();
    }

    private int computeTotalEventsOwed(
            List<RegistrationOption> options,
            Map<UUID, PriorSubOpStats> otherPriorStats,
            Map<UUID, RegistrationSubOperation> subOpById,
            RegistrationSubOperation defaultSubOp) {

        Map<UUID, List<RegistrationOption>> grouped = new LinkedHashMap<>();
        for (RegistrationOption opt : options) {
            UUID subOpId = resolveEffectiveSubOpId(opt, defaultSubOp);
            grouped.computeIfAbsent(subOpId, k -> new ArrayList<>()).add(opt);
        }

        int total = 0;
        for (Map.Entry<UUID, List<RegistrationOption>> entry : grouped.entrySet()) {
            UUID subOpId = entry.getKey();
            List<RegistrationOption> subOptions = entry.getValue();
            RegistrationSubOperation subOp = subOpId != null ? subOpById.get(subOpId) : null;
            PriorSubOpStats prior = otherPriorStats.getOrDefault(subOpId, new PriorSubOpStats(0, 0));
            total += computeSubOpTotalOwed(subOp, prior.eventCount(), subOptions);
        }
        return total;
    }

    private SubOperationPricingDto priceSubOperation(
            RegistrationSubOperation subOp,
            List<RegistrationOption> newOpts,
            PriorSubOpStats prior,
            List<RegistrationFee> activeFees) {

        PayStructureType payType = subOp != null ? subOp.getPayStructureType() : PayStructureType.PER_EVENT;
        int newEventCount = newOpts.size();
        int totalEventCount = prior.eventCount() + newEventCount;

        int totalOwed;
        int incremental;

        if (payType == PayStructureType.FREE) {
            totalOwed = 0;
            incremental = 0;
        } else if (payType == PayStructureType.FLAT) {
            int flatFee = subOp.getFlatFeeCents();
            totalOwed = totalEventCount > 0 ? flatFee : 0;
            incremental = Math.max(0, totalOwed - prior.paidCents());
        } else if (payType == PayStructureType.TIERED) {
            totalOwed = totalEventCount == 0
                    ? 0
                    : subOp.getFirstEventFeeCents() + Math.max(0, totalEventCount - 1) * subOp.getAdditionalEventFeeCents();
            incremental = Math.max(0, totalOwed - prior.paidCents());
        } else {
            // PER_EVENT
            int perEventFee = subOp != null ? subOp.getPerEventFeeCents() : 0;
            if (perEventFee > 0) {
                totalOwed = totalEventCount * perEventFee;
                incremental = newEventCount * perEventFee;
            } else {
                // Backwards-compatible fallback to individual option metadata feeCents
                int newOptionsSum = newOpts.stream().mapToInt(this::extractOptionFeeCents).sum();
                incremental = newOptionsSum;
                totalOwed = prior.paidCents() + newOptionsSum;
            }
        }

        List<FeeLineDto> subOpFeeLines = new ArrayList<>();
        int subOpFeesSubtotal = 0;
        if (subOp != null && newEventCount > 0) {
            for (RegistrationFee fee : activeFees) {
                if (fee.getSubOperation() == null || !fee.getSubOperation().getId().equals(subOp.getId())) {
                    continue;
                }
                int feeCents = calculateFeeCents(fee, incremental, newEventCount, 1);
                subOpFeeLines.add(FeeLineDto.builder()
                        .feeId(fee.getId())
                        .name(fee.getName())
                        .feeType(fee.getFeeType())
                        .applyScope(fee.getApplyScope())
                        .amountCents(fee.getAmountCents())
                        .percentageBps(fee.getPercentageBps())
                        .calculatedCents(feeCents)
                        .build());
                subOpFeesSubtotal += feeCents;
            }
        }

        return SubOperationPricingDto.builder()
                .subOperationId(subOp != null ? subOp.getId() : null)
                .subOperationName(subOp != null ? subOp.getName() : "Default")
                .payStructureType(payType)
                .priorEventCount(prior.eventCount())
                .priorPaidEventCents(prior.paidCents())
                .newEventCount(newEventCount)
                .totalEventCount(totalEventCount)
                .totalOwedEventCents(totalOwed)
                .eventsSubtotalCents(incremental)
                .subOpFees(subOpFeeLines)
                .subOpFeesSubtotalCents(subOpFeesSubtotal)
                .subOpTotalCents(incremental + subOpFeesSubtotal)
                .build();
    }

    private int computeSubOpTotalOwed(
            RegistrationSubOperation subOp,
            int otherPriorEventCount,
            List<RegistrationOption> currentSubOptions) {

        int totalCount = otherPriorEventCount + currentSubOptions.size();
        if (totalCount == 0) {
            return 0;
        }
        PayStructureType payType = subOp != null ? subOp.getPayStructureType() : PayStructureType.PER_EVENT;
        return switch (payType) {
            case FREE -> 0;
            case FLAT -> subOp.getFlatFeeCents();
            case TIERED -> subOp.getFirstEventFeeCents() + Math.max(0, totalCount - 1) * subOp.getAdditionalEventFeeCents();
            case PER_EVENT -> {
                int perEvent = subOp != null ? subOp.getPerEventFeeCents() : 0;
                if (perEvent > 0) {
                    yield totalCount * perEvent;
                }
                yield currentSubOptions.stream().mapToInt(this::extractOptionFeeCents).sum();
            }
        };
    }

    private List<MerchandiseLinePricingDto> priceMerchandise(
            UUID formVersionId,
            List<MerchandiseLineItemRequestDto> merchandiseItems) {

        if (merchandiseItems == null || merchandiseItems.isEmpty()) {
            return List.of();
        }
        List<MerchandiseLinePricingDto> lines = new ArrayList<>();
        for (MerchandiseLineItemRequestDto item : merchandiseItems) {
            if (item == null || item.getMerchandiseId() == null) {
                continue;
            }
            int qty = item.getQuantity() != null ? item.getQuantity() : 0;
            if (qty <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Merchandise quantity must be at least 1");
            }
            RegistrationMerchandise merch = merchandiseRepository.findById(item.getMerchandiseId())
                    .orElseThrow(() -> new EntityNotFoundException("Merchandise item not found: " + item.getMerchandiseId()));
            if (!merch.getFormVersion().getId().equals(formVersionId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Merchandise item does not belong to active form version: " + merch.getName());
            }
            if (!Boolean.TRUE.equals(merch.getIsActive())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Merchandise item is not active: " + merch.getName());
            }
            if (merch.getMaxQuantityPerOrder() != null && qty > merch.getMaxQuantityPerOrder()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Quantity for '" + merch.getName() + "' exceeds max per order (" + merch.getMaxQuantityPerOrder() + ")");
            }

            int unitPrice = resolveMerchUnitPrice(merch, item.getVariantLabel());
            int lineTotal = unitPrice * qty;

            lines.add(MerchandiseLinePricingDto.builder()
                    .merchandiseId(merch.getId())
                    .name(merch.getName())
                    .subOperationId(merch.getSubOperation() != null ? merch.getSubOperation().getId() : null)
                    .variantLabel(item.getVariantLabel())
                    .quantity(qty)
                    .unitPriceCents(unitPrice)
                    .lineTotalCents(lineTotal)
                    .isTaxable(Boolean.TRUE.equals(merch.getIsTaxable()))
                    .build());
        }
        return lines;
    }

    private int resolveMerchUnitPrice(RegistrationMerchandise merch, String variantLabel) {
        if (variantLabel != null && !variantLabel.isBlank()
                && merch.getVariantsJson() != null && merch.getVariantsJson().isArray()) {
            String target = variantLabel.trim();
            for (JsonNode variant : merch.getVariantsJson()) {
                if (variant.isObject()) {
                    String label = variant.path("label").asText("").trim();
                    if (label.equalsIgnoreCase(target) && variant.hasNonNull("priceCents")) {
                        int override = variant.get("priceCents").asInt(-1);
                        if (override >= 0) {
                            return override;
                        }
                    }
                }
            }
        }
        return merch.getPriceCents() != null ? merch.getPriceCents() : 0;
    }

    private int calculateFeeCents(RegistrationFee fee, int baseCents, int eventCount, int subOpCount) {
        if (fee.getFeeType() == FeeType.PERCENTAGE) {
            return applyBps(baseCents, fee.getPercentageBps());
        }
        int amount = fee.getAmountCents() != null ? fee.getAmountCents() : 0;
        FeeApplyScope scope = fee.getApplyScope() != null ? fee.getApplyScope() : FeeApplyScope.PER_ORDER;
        return switch (scope) {
            case PER_EVENT -> amount * eventCount;
            case PER_SUB_OP -> amount * subOpCount;
            case PER_ORDER -> amount;
        };
    }

    private int applyBps(int baseCents, int bps) {
        if (baseCents <= 0 || bps <= 0) {
            return 0;
        }
        return (int) Math.round(((long) baseCents * (double) bps) / 10000.0);
    }

    private Map<UUID, PriorSubOpStats> computePriorSubOpStats(
            UUID formId,
            String userId,
            String participantEmail,
            UUID excludeSubmissionId,
            RegistrationSubOperation defaultSubOp) {

        boolean hasUser = userId != null && !userId.isBlank();
        boolean hasEmail = participantEmail != null && !participantEmail.isBlank();
        if (!hasUser && !hasEmail) {
            return Map.of();
        }

        List<RegistrationSubmission> candidates = hasEmail
                ? submissionRepository.findByFormIdAndStatusIn(formId, ACTIVE_PRIOR_STATUSES)
                : submissionRepository.findByFormIdAndAccountUserIdAndStatusIn(formId, userId, ACTIVE_PRIOR_STATUSES);

        Map<UUID, Integer> counts = new HashMap<>();
        Map<UUID, Integer> paid = new HashMap<>();

        for (RegistrationSubmission sub : candidates) {
            if (excludeSubmissionId != null && excludeSubmissionId.equals(sub.getId())) {
                continue;
            }
            boolean matchesUser = hasUser && userId.equals(sub.getAccountUserId());
            boolean matchesEmail = hasEmail && participantEmail.trim().equalsIgnoreCase(extractEmail(sub.getParticipantProfileJson()));
            if (!matchesUser && !matchesEmail) {
                continue;
            }

            List<RegistrationSubmissionSelection> selections = selectionRepository.findBySubmissionId(sub.getId());
            Map<UUID, Integer> subSubmissionCounts = new HashMap<>();
            Map<UUID, Integer> subSubmissionFallbackPaid = new HashMap<>();

            for (RegistrationSubmissionSelection sel : selections) {
                if (sel.getStatus() == SelectionStatus.CANCELLED) {
                    continue;
                }
                RegistrationOption opt = sel.getOption();
                UUID subOpId = resolveEffectiveSubOpId(opt, defaultSubOp);
                subSubmissionCounts.merge(subOpId, 1, Integer::sum);
                subSubmissionFallbackPaid.merge(subOpId, extractOptionFeeCents(opt), Integer::sum);
            }

            for (Map.Entry<UUID, Integer> e : subSubmissionCounts.entrySet()) {
                counts.merge(e.getKey(), e.getValue(), Integer::sum);
            }

            // Read actual prior paid event cents per sub-op from pricingBreakdownJson when available
            Map<UUID, Integer> breakdownPaid = extractPaidEventsBySubOp(sub.getPricingBreakdownJson(), defaultSubOp);
            if (!breakdownPaid.isEmpty()) {
                for (Map.Entry<UUID, Integer> e : breakdownPaid.entrySet()) {
                    paid.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            } else {
                for (Map.Entry<UUID, Integer> e : subSubmissionFallbackPaid.entrySet()) {
                    paid.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }

        Map<UUID, PriorSubOpStats> result = new HashMap<>();
        Set<UUID> allKeys = new HashSet<>(counts.keySet());
        allKeys.addAll(paid.keySet());
        for (UUID key : allKeys) {
            result.put(key, new PriorSubOpStats(counts.getOrDefault(key, 0), paid.getOrDefault(key, 0)));
        }
        return result;
    }

    private Map<UUID, Integer> extractPaidEventsBySubOp(JsonNode breakdownJson, RegistrationSubOperation defaultSubOp) {
        if (breakdownJson == null || !breakdownJson.isObject() || !breakdownJson.has("subOperations")) {
            return Map.of();
        }
        JsonNode subOpsNode = breakdownJson.get("subOperations");
        if (!subOpsNode.isArray()) {
            return Map.of();
        }
        Map<UUID, Integer> result = new HashMap<>();
        for (JsonNode node : subOpsNode) {
            UUID subOpId = null;
            if (node.hasNonNull("subOperationId")) {
                try {
                    subOpId = UUID.fromString(node.get("subOperationId").asText());
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (subOpId == null && defaultSubOp != null) {
                subOpId = defaultSubOp.getId();
            }
            int eventsSubtotal = node.path("eventsSubtotalCents").asInt(0);
            result.merge(subOpId, eventsSubtotal, Integer::sum);
        }
        return result;
    }

    private List<RegistrationOption> resolveSelectedOptions(UUID formVersionId, List<UUID> selectedOptionIds) {
        if (selectedOptionIds == null || selectedOptionIds.isEmpty()) {
            return List.of();
        }
        List<RegistrationOption> options = new ArrayList<>();
        for (UUID optionId : selectedOptionIds) {
            if (optionId == null) continue;
            RegistrationOption option = optionRepository.findById(optionId)
                    .orElseThrow(() -> new EntityNotFoundException("Registration option not found: " + optionId));
            if (!option.getFormVersion().getId().equals(formVersionId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Option does not belong to active form version");
            }
            options.add(option);
        }
        return options;
    }

    private RegistrationSubOperation resolveDefaultSubOp(List<RegistrationSubOperation> subOps) {
        if (subOps == null || subOps.isEmpty()) {
            return null;
        }
        return subOps.stream()
                .filter(s -> Boolean.TRUE.equals(s.getIsDefault()))
                .findFirst()
                .orElse(subOps.get(0));
    }

    private UUID resolveEffectiveSubOpId(RegistrationOption opt, RegistrationSubOperation defaultSubOp) {
        if (opt.getSubOperation() != null) {
            return opt.getSubOperation().getId();
        }
        if (opt.getJob() != null && opt.getJob().getSubOperation() != null) {
            return opt.getJob().getSubOperation().getId();
        }
        return defaultSubOp != null ? defaultSubOp.getId() : null;
    }

    private int extractOptionFeeCents(RegistrationOption opt) {
        JsonNode meta = opt.getMetadataJson();
        if (meta == null || !meta.isObject()) {
            return 0;
        }
        if (meta.hasNonNull("feeCents")) {
            return Math.max(0, meta.get("feeCents").asInt(0));
        }
        if (meta.hasNonNull("fee_cents")) {
            return Math.max(0, meta.get("fee_cents").asInt(0));
        }
        return 0;
    }

    private String extractEmail(JsonNode profileJson) {
        if (profileJson == null || !profileJson.isObject()) {
            return null;
        }
        String email = profileJson.path("email").asText("").trim();
        return email.isEmpty() ? null : email;
    }

    private record PriorSubOpStats(int eventCount, int paidCents) {}
}
