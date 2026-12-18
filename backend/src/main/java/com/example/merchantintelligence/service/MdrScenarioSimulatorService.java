package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.PaymentMixPayload.MdrSimulationRequest;
import com.example.merchantintelligence.dto.PaymentMixPayload.MdrSimulationResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Deterministic commercial MDR scenario simulator using strictly BigDecimal arithmetic
 * (RoundingMode.HALF_UP). Missing pricing, cost, or GST inputs yield null (N/A) rather
 * than silently fabricated defaults.
 */
@Service
public class MdrScenarioSimulatorService {

  public static final String CALCULATION_VERSION = "5.0.0";
  private static final BigDecimal BPS_DIVISOR = new BigDecimal("10000");
  private static final BigDecimal HUNDRED = new BigDecimal("100");
  private static final int MONEY_SCALE = 2;

  public MdrSimulationResponse simulate(MdrSimulationRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("MDR simulation request is required.");
    }

    validateNonNegative("existingMdrBps", request.existingMdrBps());
    validateNonNegative("proposedMdrBps", request.proposedMdrBps());
    validateNonNegative("eligibleVolumeInr", request.eligibleVolumeInr());
    validateNonNegative("expectedAdditionalPaytmVolumeInr", request.expectedAdditionalPaytmVolumeInr());
    validateNonNegative("merchantIncentiveInr", request.merchantIncentiveInr());
    validateNonNegative("processingCostBps", request.processingCostBps());
    validateNonNegative("otherCostInr", request.otherCostInr());
    validateNonNegative("gstRatePct", request.gstRatePct());

    String method = (request.paymentMethod() == null || request.paymentMethod().isBlank())
        ? null
        : request.paymentMethod().trim().toUpperCase(Locale.ROOT);

    BigDecimal volume = scaleIfPresent(request.eligibleVolumeInr());
    BigDecimal existingBps = request.existingMdrBps();
    BigDecimal proposedBps = request.proposedMdrBps();
    BigDecimal additionalVolume = scaleIfPresent(request.expectedAdditionalPaytmVolumeInr());
    BigDecimal incentive = scaleIfPresent(request.merchantIncentiveInr());
    BigDecimal processingCostBps = request.processingCostBps();
    BigDecimal otherCost = scaleIfPresent(request.otherCostInr());
    BigDecimal gstRatePct = request.gstRatePct();

    List<String> missingInputs = new ArrayList<>();
    List<String> disclaimers = new ArrayList<>();

    if (method == null) {
      missingInputs.add("paymentMethod");
    }
    if (volume == null) {
      missingInputs.add("eligibleVolumeInr");
    }
    if (existingBps == null) {
      missingInputs.add("existingMdrBps");
    }
    if (proposedBps == null) {
      missingInputs.add("proposedMdrBps");
    }
    if (processingCostBps == null) {
      missingInputs.add("processingCostBps");
    }
    if (gstRatePct == null) {
      missingInputs.add("gstRatePct");
    }

    BigDecimal merchantCurrentFee = (volume != null && existingBps != null)
        ? bpsAmount(volume, existingBps)
        : null;

    BigDecimal merchantProposedFee = (volume != null && proposedBps != null)
        ? bpsAmount(volume, proposedBps)
        : null;

    BigDecimal merchantSavings = (merchantCurrentFee != null && merchantProposedFee != null)
        ? merchantCurrentFee.subtract(merchantProposedFee).setScale(MONEY_SCALE, RoundingMode.HALF_UP)
        : null;

    BigDecimal merchantCurrentFeeWithGst = null;
    BigDecimal merchantProposedFeeWithGst = null;
    if (gstRatePct != null) {
      BigDecimal gstFactor = BigDecimal.ONE.add(gstRatePct.divide(HUNDRED, 10, RoundingMode.HALF_UP));
      if (merchantCurrentFee != null) {
        merchantCurrentFeeWithGst = merchantCurrentFee.multiply(gstFactor)
            .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
      }
      if (merchantProposedFee != null) {
        merchantProposedFeeWithGst = merchantProposedFee.multiply(gstFactor)
            .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
      }
      disclaimers.add("GST of " + gstRatePct.toPlainString() + "% was applied because gstRatePct was explicitly supplied.");
    } else {
      disclaimers.add("GST is omitted (N/A) because gstRatePct was not explicitly supplied.");
    }

    BigDecimal paytmGrossCurrent = merchantCurrentFee;

    BigDecimal totalProposedVolume = null;
    if (volume != null) {
      totalProposedVolume = additionalVolume != null ? volume.add(additionalVolume) : volume;
    }
    BigDecimal paytmGrossProposed = (totalProposedVolume != null && proposedBps != null)
        ? bpsAmount(totalProposedVolume, proposedBps)
        : null;

    BigDecimal paytmContributionCurrent = null;
    BigDecimal paytmContributionProposed = null;
    if (processingCostBps != null) {
      if (paytmGrossCurrent != null && volume != null) {
        BigDecimal currentProcessingCost = bpsAmount(volume, processingCostBps);
        paytmContributionCurrent = paytmGrossCurrent.subtract(currentProcessingCost)
            .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
      }
      if (paytmGrossProposed != null && totalProposedVolume != null) {
        BigDecimal proposedProcessingCost = bpsAmount(totalProposedVolume, processingCostBps);
        BigDecimal incentiveCost = incentive != null ? incentive : BigDecimal.ZERO;
        BigDecimal fixedOtherCost = otherCost != null ? otherCost : BigDecimal.ZERO;
        paytmContributionProposed = paytmGrossProposed
            .subtract(proposedProcessingCost)
            .subtract(incentiveCost)
            .subtract(fixedOtherCost)
            .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
      }
    } else {
      disclaimers.add("Paytm net contribution and break-even incremental volume are N/A because processingCostBps was not supplied.");
    }

    BreakEvenResult breakEven = computeBreakEven(
        volume, existingBps, proposedBps, processingCostBps, incentive, otherCost);

    if (additionalVolume == null) {
      disclaimers.add("expectedAdditionalPaytmVolumeInr was not supplied; proposed gross revenue reflects base eligibleVolumeInr only.");
    }
    disclaimers.add("All monetary outputs use BigDecimal with HALF_UP rounding; no MDR, processing cost, or merchant volume shift is fabricated.");

    return new MdrSimulationResponse(
        method,
        volume,
        existingBps,
        proposedBps,
        additionalVolume,
        incentive,
        processingCostBps,
        otherCost,
        gstRatePct,
        merchantCurrentFee,
        merchantProposedFee,
        merchantSavings,
        merchantCurrentFeeWithGst,
        merchantProposedFeeWithGst,
        paytmGrossCurrent,
        paytmGrossProposed,
        paytmContributionCurrent,
        paytmContributionProposed,
        breakEven.volumeInr,
        breakEven.status,
        missingInputs,
        disclaimers,
        CALCULATION_VERSION);
  }

  private BreakEvenResult computeBreakEven(
      BigDecimal volume,
      BigDecimal existingBps,
      BigDecimal proposedBps,
      BigDecimal processingCostBps,
      BigDecimal incentive,
      BigDecimal otherCost) {
    if (volume == null || existingBps == null || proposedBps == null || processingCostBps == null) {
      return new BreakEvenResult(
          null,
          "N/A: eligibleVolumeInr, existingMdrBps, proposedMdrBps, and processingCostBps are all required to compute break-even volume.");
    }
    BigDecimal unitMarginBps = proposedBps.subtract(processingCostBps);
    if (unitMarginBps.compareTo(BigDecimal.ZERO) <= 0) {
      return new BreakEvenResult(
          null,
          "N/A: Break-even incremental volume is undefined because proposedMdrBps ("
              + proposedBps.toPlainString()
              + " bps) must exceed processingCostBps ("
              + processingCostBps.toPlainString()
              + " bps).");
    }

    BigDecimal mdrReductionBps = existingBps.subtract(proposedBps);
    BigDecimal incentiveCost = incentive != null ? incentive : BigDecimal.ZERO;
    BigDecimal fixedOtherCost = otherCost != null ? otherCost : BigDecimal.ZERO;
    BigDecimal totalFixedCosts = incentiveCost.add(fixedOtherCost);

    if (mdrReductionBps.compareTo(BigDecimal.ZERO) <= 0 && totalFixedCosts.compareTo(BigDecimal.ZERO) <= 0) {
      return new BreakEvenResult(
          null,
          "N/A: No MDR reduction (existingMdrBps <= proposedMdrBps) and no incentive/other cost gap to recover.");
    }

    // Gap in INR = volume * (existingBps - proposedBps) / 10000 + incentive + otherCost
    // Break-even incremental volume = Gap / ((proposedBps - processingCostBps) / 10000)
    // = (volume * mdrReductionBps + totalFixedCosts * 10000) / (proposedBps - processingCostBps)
    BigDecimal numerator = volume.multiply(mdrReductionBps)
        .add(totalFixedCosts.multiply(BPS_DIVISOR));
    if (numerator.compareTo(BigDecimal.ZERO) <= 0) {
      return new BreakEvenResult(
          null,
          "N/A: Net contribution gap is non-positive under the proposed MDR and cost inputs.");
    }

    BigDecimal breakEvenVol = numerator.divide(unitMarginBps, MONEY_SCALE, RoundingMode.HALF_UP);
    return new BreakEvenResult(
        breakEvenVol,
        "Break-even incremental volume computed at "
            + unitMarginBps.toPlainString()
            + " bps unit contribution margin.");
  }

  private static BigDecimal bpsAmount(BigDecimal volume, BigDecimal bps) {
    return volume.multiply(bps)
        .divide(BPS_DIVISOR, MONEY_SCALE, RoundingMode.HALF_UP);
  }

  private static BigDecimal scaleIfPresent(BigDecimal value) {
    return value == null ? null : value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
  }

  private static void validateNonNegative(String fieldName, BigDecimal value) {
    if (value != null && value.compareTo(BigDecimal.ZERO) < 0) {
      throw new IllegalArgumentException(fieldName + " cannot be negative.");
    }
  }

  private record BreakEvenResult(BigDecimal volumeInr, String status) {
  }
}
