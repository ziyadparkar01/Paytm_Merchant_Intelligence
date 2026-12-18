package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.ImpactMeasurementPayload.BaselineSnapshotResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ComparabilityReport;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ForecastVsActualReport;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactInterpretation;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMeasurementResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMetricDelta;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.InterventionResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.PostInterventionUploadResponse;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.PostInterventionBatch;
import com.example.merchantintelligence.model.RecommendationBaselineSnapshot;
import com.example.merchantintelligence.model.RecommendationImpactMeasurement;
import com.example.merchantintelligence.model.RecommendationIntervention;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.PostInterventionBatchRepository;
import com.example.merchantintelligence.repository.RecommendationBaselineSnapshotRepository;
import com.example.merchantintelligence.repository.RecommendationImpactMeasurementRepository;
import com.example.merchantintelligence.repository.RecommendationInterventionRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.persistence.EntityNotFoundException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Orchestrates Phase 3 baseline snapshot capture, intervention tracking, post-intervention CSV
 * uploads, comparability validation, before/after impact measurement, and history queries.
 */
@Service
public class ImpactWorkflowService {

  private static final long MAX_FILE_BYTES = 10L * 1024L * 1024L;

  private final CopilotRecommendationRepository recRepo;
  private final TransactionRepository txRepo;
  private final RecommendationBaselineSnapshotRepository baselineRepo;
  private final RecommendationInterventionRepository interventionRepo;
  private final PostInterventionBatchRepository batchRepo;
  private final RecommendationImpactMeasurementRepository measurementRepo;
  private final ConsentService consentService;
  private final CsvImportService csvImportService;
  private final GatewayService gatewayService;
  private final MerchantImpactMeasurementService calcService;
  private final ObjectMapper objectMapper;

  public ImpactWorkflowService(
      CopilotRecommendationRepository recRepo,
      TransactionRepository txRepo,
      RecommendationBaselineSnapshotRepository baselineRepo,
      RecommendationInterventionRepository interventionRepo,
      PostInterventionBatchRepository batchRepo,
      RecommendationImpactMeasurementRepository measurementRepo,
      ConsentService consentService,
      CsvImportService csvImportService,
      GatewayService gatewayService,
      MerchantImpactMeasurementService calcService,
      ObjectMapper objectMapper) {
    this.recRepo = recRepo;
    this.txRepo = txRepo;
    this.baselineRepo = baselineRepo;
    this.interventionRepo = interventionRepo;
    this.batchRepo = batchRepo;
    this.measurementRepo = measurementRepo;
    this.consentService = consentService;
    this.csvImportService = csvImportService;
    this.gatewayService = gatewayService;
    this.calcService = calcService;
    this.objectMapper = (objectMapper != null ? objectMapper : new ObjectMapper())
        .copy()
        .findAndRegisterModules()
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
  }

  public void captureBaselineOnApproval(
      CopilotRecommendation rec,
      String ownerSub,
      LocalDateTime now) {
    if (rec == null || CopilotRecommendation.STATUS_REJECTED.equals(rec.getStatus())) {
      return;
    }
    RecommendationBaselineSnapshot baseline = baselineRepo
        .findByRecommendationIdAndOwnerSub(rec.getId(), ownerSub)
        .orElseGet(() -> {
          if (baselineRepo.existsByRecommendationId(rec.getId())) {
            throw new IllegalStateException("Baseline snapshot already exists for recommendation " + rec.getId() + ".");
          }
          List<Transaction> collections = txRepo.findByMerchantIdOrderByTransactionTimeDesc(rec.getMerchantId())
              .stream()
              .filter(t -> !isConsumerOutgoing(t))
              .filter(t -> t.getImportBatchId() == null || !t.getImportBatchId().startsWith("POST-"))
              .toList();
          String sourceBatchId = collections.stream()
              .map(Transaction::getImportBatchId)
              .filter(b -> b != null && !b.isBlank())
              .findFirst()
              .orElse("WORKSPACE-LEDGER-" + rec.getId());
          RecommendationBaselineSnapshot snap = calcService.buildBaselineSnapshot(
              rec, collections, sourceBatchId, now);
          return baselineRepo.save(snap);
        });

    if (interventionRepo.findByRecommendationIdAndOwnerSub(rec.getId(), ownerSub).isEmpty()) {
      String desc = rec.getActionTitle() != null ? rec.getActionTitle() : rec.getRecommendedAction();
      RecommendationIntervention intervention = new RecommendationIntervention(
          rec.getId(),
          rec.getMerchantId(),
          ownerSub,
          truncate(desc, 300),
          rec.getRecommendationCategory(),
          CopilotRecommendation.STATUS_APPROVED,
          now,
          baseline.getId(),
          "Approved by merchant; awaiting activation and post-intervention ledger upload."
      );
      interventionRepo.save(intervention);
    }
  }

  public void markInterventionActivated(
      CopilotRecommendation rec,
      String ownerSub,
      LocalDateTime now,
      String note) {
    RecommendationIntervention intervention = interventionRepo
        .findByRecommendationIdAndOwnerSub(rec.getId(), ownerSub)
        .orElseGet(() -> {
          Long baseId = baselineRepo.findByRecommendationIdAndOwnerSub(rec.getId(), ownerSub)
              .map(RecommendationBaselineSnapshot::getId)
              .orElse(null);
          return new RecommendationIntervention(
              rec.getId(),
              rec.getMerchantId(),
              ownerSub,
              truncate(rec.getActionTitle() != null ? rec.getActionTitle() : rec.getRecommendedAction(), 300),
              rec.getRecommendationCategory(),
              CopilotRecommendation.STATUS_APPROVED,
              rec.getApprovedAt() != null ? rec.getApprovedAt() : now,
              baseId,
              null
          );
        });
    intervention.markActivated(now, note);
    interventionRepo.save(intervention);
  }

  public void markInterventionCompleted(
      CopilotRecommendation rec,
      String ownerSub,
      LocalDateTime now,
      String note) {
    interventionRepo.findByRecommendationIdAndOwnerSub(rec.getId(), ownerSub)
        .ifPresent(intervention -> {
          intervention.markCompleted(now, note);
          interventionRepo.save(intervention);
        });
  }

  public BaselineSnapshotResponse getBaseline(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    ownedRecommendation(ownerSub, recommendationId);
    RecommendationBaselineSnapshot snap = baselineRepo
        .findByRecommendationIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new EntityNotFoundException(
            "No baseline snapshot captured for recommendation " + recommendationId + ". Approve the recommendation first."));
    return calcService.toBaselineResponse(snap);
  }

  public PostInterventionUploadResponse uploadPostInterventionCsv(
      String ownerSub,
      Long recommendationId,
      MultipartFile file) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = ownedRecommendation(ownerSub, recommendationId);

    if (CopilotRecommendation.STATUS_REJECTED.equals(rec.getStatus())) {
      throw new IllegalStateException("Cannot upload post-intervention data for a REJECTED recommendation.");
    }
    if (CopilotRecommendation.STATUS_PENDING.equals(rec.getStatus())) {
      throw new IllegalStateException("Recommendation must be APPROVED and ACTIVATED before uploading post-intervention transactions.");
    }
    if (!CopilotRecommendation.STATUS_ACTIVATED.equals(rec.getStatus())
        && !CopilotRecommendation.STATUS_COMPLETED.equals(rec.getStatus())) {
      throw new IllegalStateException("Recommendation must be ACTIVATED before uploading post-intervention transactions (current: " + rec.getStatus() + ").");
    }

    if (file == null || file.isEmpty()) {
      throw new IllegalArgumentException("Please select a non-empty post-intervention CSV file.");
    }
    if (file.getSize() > MAX_FILE_BYTES) {
      throw new IllegalArgumentException("Uploaded CSV file exceeds the 10 MB size limit.");
    }
    String filename = file.getOriginalFilename() == null ? "post_intervention.csv" : file.getOriginalFilename();
    String lowerName = filename.toLowerCase(Locale.ROOT);
    if (!lowerName.isBlank() && !lowerName.endsWith(".csv") && !lowerName.endsWith(".txt")) {
      throw new IllegalArgumentException("Post-intervention upload accepts .csv files only.");
    }

    byte[] bytes;
    try {
      bytes = file.getBytes();
    } catch (IOException ex) {
      throw new IllegalArgumentException("Could not read uploaded post-intervention CSV.", ex);
    }

    String sha256 = sha256Hex(bytes);
    if (batchRepo.existsByRecommendationIdAndContentSha256(recommendationId, sha256)) {
      throw new IllegalStateException("Duplicate batch rejected: this exact CSV file was already uploaded for recommendation " + recommendationId + ".");
    }

    String detectedCurrency = detectAndValidateCurrency(bytes);
    String schemaSig = extractHeaderSignature(bytes);

    CsvImportService.CsvParseOutcome parsed;
    try {
      parsed = csvImportService.parseCsvDetailed(rec.getMerchantId(), new ByteArrayInputStream(bytes));
    } catch (IOException ex) {
      throw new IllegalArgumentException("Failed to parse post-intervention CSV.", ex);
    }

    if (parsed.transactions().isEmpty()) {
      String detail = parsed.rowErrors().isEmpty()
          ? "Post-intervention CSV contains no valid transaction rows."
          : "All rows failed validation: " + String.join(" | ", parsed.rowErrors().stream().limit(3).toList());
      throw new IllegalArgumentException(detail);
    }

    String batchId = "POST-" + recommendationId + "-" + sha256.substring(0, 8).toUpperCase(Locale.ROOT);
    List<Transaction> isolated = csvImportService.isolateCrossUserReferenceIds(rec.getMerchantId(), parsed.transactions());
    isolated.forEach(tx -> tx.setImportBatchId(batchId));
    int inserted = gatewayService.saveDeduplicated(isolated);
    int dupSkipped = isolated.size() - inserted;

    if (inserted == 0) {
      throw new IllegalStateException(
          "Duplicate transactions rejected: all " + isolated.size()
              + " rows already exist in this merchant workspace.");
    }

    var metrics = calcService.computePeriodMetrics(isolated);
    LocalDateTime uploadedAt = LocalDateTime.now();

    PostInterventionBatch batch = new PostInterventionBatch(
        batchId,
        recommendationId,
        rec.getMerchantId(),
        ownerSub,
        sha256,
        truncate(filename, 255),
        uploadedAt,
        metrics.start(),
        metrics.end(),
        isolated.size(),
        inserted,
        dupSkipped,
        parsed.rejectedCount(),
        detectedCurrency,
        truncate(schemaSig, 120)
    );
    batchRepo.save(batch);

    interventionRepo.findByRecommendationIdAndOwnerSub(recommendationId, ownerSub)
        .ifPresent(intervention -> {
          intervention.attachPostBatch(batchId, metrics.start(), metrics.end());
          interventionRepo.save(intervention);
        });

    String msg = String.format(Locale.ROOT,
        "Uploaded post-intervention batch %s (%d valid, %d new inserted, %d duplicates skipped, %d invalid rows skipped).",
        batchId, isolated.size(), inserted, dupSkipped, parsed.rejectedCount());

    return new PostInterventionUploadResponse(
        recommendationId,
        rec.getMerchantId(),
        batchId,
        filename,
        uploadedAt,
        metrics.start(),
        metrics.end(),
        isolated.size(),
        inserted,
        dupSkipped,
        parsed.rejectedCount(),
        parsed.rowErrors(),
        detectedCurrency,
        msg
    );
  }

  public ImpactMeasurementResponse measureImpact(
      String ownerSub,
      Long recommendationId,
      String requestedBatchId) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = ownedRecommendation(ownerSub, recommendationId);

    RecommendationBaselineSnapshot baseline = baselineRepo
        .findByRecommendationIdAndOwnerSub(recommendationId, ownerSub)
        .orElse(null);
    RecommendationIntervention intervention = interventionRepo
        .findByRecommendationIdAndOwnerSub(recommendationId, ownerSub)
        .orElse(null);

    PostInterventionBatch postBatch = (requestedBatchId != null && !requestedBatchId.isBlank())
        ? batchRepo.findByBatchIdAndOwnerSub(requestedBatchId.trim(), ownerSub)
            .filter(b -> recommendationId.equals(b.getRecommendationId()))
            .orElseThrow(() -> new EntityNotFoundException("Post-intervention batch not found: " + requestedBatchId))
        : batchRepo.findFirstByRecommendationIdAndOwnerSubOrderByUploadedAtDesc(recommendationId, ownerSub)
            .orElse(null);

    List<Transaction> postCollections = postBatch != null
        ? txRepo.findByMerchantIdAndImportBatchIdOrderByTransactionTimeDesc(rec.getMerchantId(), postBatch.getBatchId())
            .stream()
            .filter(t -> !isConsumerOutgoing(t))
            .toList()
        : List.of();

    ComparabilityReport comparability = calcService.validateComparability(
        baseline, intervention, postBatch, postCollections, "INR");
    List<ImpactMetricDelta> metrics = calcService.calculateMetrics(baseline, postCollections, comparability);
    ForecastVsActualReport forecast = calcService.evaluateForecastVsActual(
        rec, baseline, postCollections, comparability);
    boolean simulated = postCollections.stream().anyMatch(Transaction::isPanelSample);
    ImpactInterpretation interpretation = calcService.interpret(comparability, metrics, simulated);

    LocalDateTime measuredAt = LocalDateTime.now();
    BaselineSnapshotResponse baseResp = baseline != null ? calcService.toBaselineResponse(baseline) : null;
    InterventionResponse intResp = intervention != null ? toInterventionResponse(intervention, postBatch) : null;

    ImpactMeasurementResponse draft = new ImpactMeasurementResponse(
        null,
        recommendationId,
        rec.getMerchantId(),
        MerchantImpactMeasurementService.CALCULATION_VERSION,
        measuredAt,
        baseResp,
        intResp,
        comparability,
        metrics,
        forecast,
        interpretation
    );

    RecommendationImpactMeasurement saved = measurementRepo.save(new RecommendationImpactMeasurement(
        recommendationId,
        rec.getMerchantId(),
        ownerSub,
        baseline != null ? baseline.getId() : null,
        postBatch != null ? postBatch.getBatchId() : null,
        MerchantImpactMeasurementService.CALCULATION_VERSION,
        comparability.status(),
        measuredAt,
        toJson(draft)
    ));

    return new ImpactMeasurementResponse(
        saved.getId(),
        draft.recommendationId(),
        draft.merchantId(),
        draft.calculationVersion(),
        draft.measuredAt(),
        draft.baseline(),
        draft.intervention(),
        draft.comparability(),
        draft.metrics(),
        draft.forecastVsActual(),
        draft.interpretation()
    );
  }

  public ImpactMeasurementResponse getImpact(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    CurrentImpact current = currentImpact(ownerSub, recommendationId);
    if (current.measurement() == null) {
      throw new EntityNotFoundException("No measurement recorded for the current follow-up batch.");
    }
    return current.measurement();
  }

  record CurrentImpact(String batchId, ImpactMeasurementResponse measurement) {}

  // A previous measurement stays in history when a new batch is awaiting measurement.
  CurrentImpact currentImpact(String ownerSub, Long recommendationId) {
    CopilotRecommendation rec = ownedRecommendation(ownerSub, recommendationId);
    String batchId = batchRepo.findFirstByRecommendationIdAndOwnerSubOrderByUploadedAtDesc(recommendationId, ownerSub)
        .map(PostInterventionBatch::getBatchId).orElse(null);
    var measurement = measurementRepo
        .findFirstByRecommendationIdAndOwnerSubAndPostBatchIdOrderByMeasuredAtDescIdDesc(recommendationId, ownerSub, batchId)
        .map(m -> deserializeMeasurement(m, rec)).orElse(null);
    return new CurrentImpact(batchId, measurement);
  }

  public List<ImpactMeasurementResponse> getImpactHistory(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    return measurementRepo.findByMerchantIdAndOwnerSubOrderByMeasuredAtDesc(
            ownedUserMerchantId(ownerSub), ownerSub).stream()
        .map(m -> deserializeMeasurement(m, null))
        .toList();
  }

  private ImpactMeasurementResponse deserializeMeasurement(
      RecommendationImpactMeasurement m,
      CopilotRecommendation recFallback) {
    try {
      ImpactMeasurementResponse parsed = objectMapper.readValue(
          m.getPayloadJson(), ImpactMeasurementResponse.class);
      return new ImpactMeasurementResponse(
          m.getId(),
          parsed.recommendationId(),
          parsed.merchantId(),
          parsed.calculationVersion(),
          parsed.measuredAt(),
          parsed.baseline(),
          parsed.intervention(),
          parsed.comparability(),
          parsed.metrics(),
          parsed.forecastVsActual(),
          parsed.interpretation()
      );
    } catch (Exception ex) {
      return new ImpactMeasurementResponse(
          m.getId(), m.getRecommendationId(), m.getMerchantId(),
          m.getCalculationVersion(), m.getMeasuredAt(),
          null, null,
          new ComparabilityReport(m.getComparabilityStatus(), 0L, 0L, false, List.of(), List.of(),
              List.of("Stored impact payload could not be parsed.")),
          List.of(), null, null
      );
    }
  }

  private InterventionResponse toInterventionResponse(RecommendationIntervention i, PostInterventionBatch batch) {
    return new InterventionResponse(
        i.getId(),
        i.getRecommendationId(),
        i.getMerchantId(),
        i.getDescription(),
        i.getRecommendationCategory(),
        i.getInterventionStatus(),
        i.getApprovedAt(),
        i.getActivatedAt(),
        i.getCompletedAt(),
        batch == null ? null : batch.getMeasurementStart(),
        batch == null ? null : batch.getMeasurementEnd(),
        i.getBaselineSnapshotId(),
        batch == null ? null : batch.getBatchId(),
        i.getNotes()
    );
  }

  private CopilotRecommendation ownedRecommendation(String ownerSub, Long id) {
    CopilotRecommendation rec = recRepo.findById(id)
        .orElseThrow(() -> new EntityNotFoundException("Recommendation " + id + " not found."));
    if (!ownerSub.equals(rec.getOwnerSub())) {
      throw new AccessDeniedException("Recommendation not owned by signed-in merchant.");
    }
    return rec;
  }

  private String ownedUserMerchantId(String ownerSub) {
    return recRepo.findAll().stream()
        .filter(r -> ownerSub.equals(r.getOwnerSub()))
        .map(CopilotRecommendation::getMerchantId)
        .findFirst()
        .orElse("");
  }

  private String detectAndValidateCurrency(byte[] bytes) {
    String text = new String(bytes, StandardCharsets.UTF_8);
    String[] lines = text.split("\\R");
    if (lines.length < 2) {
      return "INR";
    }
    String[] headers = lines[0].replace("\uFEFF", "").split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
    int currCol = -1;
    for (int i = 0; i < headers.length; i++) {
      String h = headers[i].replace("\"", "").trim().toLowerCase(Locale.ROOT);
      if ("currency".equals(h) || "curr".equals(h) || "ccy".equals(h)) {
        currCol = i;
        break;
      }
    }
    if (currCol < 0) {
      return "INR";
    }
    for (int r = 1; r < lines.length; r++) {
      if (lines[r].isBlank()) continue;
      String[] cells = lines[r].split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
      if (currCol < cells.length) {
        String val = cells[currCol].replace("\"", "").trim().toUpperCase(Locale.ROOT);
        if (!val.isBlank() && !"INR".equals(val) && !"RS".equals(val) && !"₹".equals(val)) {
          throw new IllegalArgumentException(
              "Currency mismatch on row " + (r + 1) + ": expected INR, found '" + val + "'.");
        }
      }
    }
    return "INR";
  }

  private String extractHeaderSignature(byte[] bytes) {
    String text = new String(bytes, StandardCharsets.UTF_8);
    int nl = text.indexOf('\n');
    String first = (nl >= 0 ? text.substring(0, nl) : text).replace("\r", "").replace("\uFEFF", "").trim();
    return first.toLowerCase(Locale.ROOT);
  }

  private String sha256Hex(byte[] bytes) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
      StringBuilder sb = new StringBuilder(64);
      for (byte b : digest) {
        sb.append(String.format("%02x", b));
      }
      return sb.toString();
    } catch (Exception ex) {
      return Long.toHexString(bytes.length);
    }
  }

  private boolean isConsumerOutgoing(Transaction t) {
    if (t.getPaymentChannel() == null) return false;
    String ch = t.getPaymentChannel().toUpperCase(Locale.ROOT);
    return ch.endsWith("_PAID") || ch.endsWith("_DEBIT");
  }

  private String truncate(String val, int max) {
    return (val == null || val.length() <= max) ? val : val.substring(0, max);
  }

  private String toJson(Object value) {
    try {
      return objectMapper.writeValueAsString(value);
    } catch (Exception ex) {
      return "{}";
    }
  }
}
