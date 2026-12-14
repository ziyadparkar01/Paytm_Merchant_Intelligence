package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.ConnectGatewayRequest;
import com.example.merchantintelligence.dto.GatewayConnectionResponse;
import com.example.merchantintelligence.dto.LivePaymentIngestRequest;
import com.example.merchantintelligence.dto.SyncResultResponse;
import com.example.merchantintelligence.dto.TransactionResponse;
import com.example.merchantintelligence.model.GatewayConnection;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.GatewayConnectionRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.security.SecretCryptoService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Manages merchant payment gateway connections, transaction synchronization,
 * live payment ingestion, and multi-app live payment simulation.
 */
@Service
public class GatewayService {

  private record LiveAppTemplate(String method, String channel, BigDecimal feeRate, int failPct) {
  }

  private static final List<LiveAppTemplate> LIVE_APPS = List.of(
      new LiveAppTemplate("UPI", "PAYTM_UPI_QR", BigDecimal.ZERO, 6),
      new LiveAppTemplate("UPI", "PAYTM_SOUNDBOX_UPI", BigDecimal.ZERO, 5),
      new LiveAppTemplate("UPI", "GPAY_UPI", BigDecimal.ZERO, 8),
      new LiveAppTemplate("UPI", "PHONEPE_UPI", BigDecimal.ZERO, 9),
      new LiveAppTemplate("CARD", "CREDIT_CARD", new BigDecimal("0.0185"), 16),
      new LiveAppTemplate("WALLET", "PAYTM_WALLET", new BigDecimal("0.0085"), 8),
      new LiveAppTemplate("NETBANKING", "NETBANKING", new BigDecimal("0.0140"), 18)
  );

  private static final String[] LIVE_CUSTOMERS = {
      "Aarav Sharma", "Neha Patel", "Rohan Verma", "Priya Nair",
      "Kabir Mehta", "Ananya Iyer", "Vikram Joshi", "Meera Kapoor"
  };

  private final GatewayConnectionRepository connectionRepo;
  private final MerchantUserRepository userRepo;
  private final TransactionRepository txRepo;
  private final SecretCryptoService cryptoService;
  private final LivePaymentStreamService streamService;
  private final Map<String, PaymentGatewayClient> clientsByProvider;
  private final SecureRandom random = new SecureRandom();
  private final String envRazorpayKeyId;
  private final String envRazorpayKeySecret;
  private final String adminEmail;

  public GatewayService(
      GatewayConnectionRepository connectionRepo,
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      SecretCryptoService cryptoService,
      LivePaymentStreamService streamService,
      List<PaymentGatewayClient> clients,
      @Value("${app.razorpay.key-id:}") String envRazorpayKeyId,
      @Value("${app.razorpay.key-secret:}") String envRazorpayKeySecret,
      @Value("${app.admin.email:}") String adminEmail) {
    this.connectionRepo = connectionRepo;
    this.userRepo = userRepo;
    this.txRepo = txRepo;
    this.cryptoService = cryptoService;
    this.streamService = streamService;
    this.envRazorpayKeyId = envRazorpayKeyId == null ? "" : envRazorpayKeyId.trim();
    this.envRazorpayKeySecret = envRazorpayKeySecret == null ? "" : envRazorpayKeySecret.trim();
    this.adminEmail = adminEmail == null ? "" : adminEmail.trim();
    this.clientsByProvider = clients.stream()
        .collect(Collectors.toMap(
            c -> c.providerCode().toUpperCase(Locale.ROOT),
            Function.identity()
        ));
  }

  public Map<String, Object> getEnvRazorpayStatus(String ownerSub) {
    boolean allowed = isEnvOwner(ownerSub);
    boolean configured = allowed && !envRazorpayKeyId.isBlank() && !envRazorpayKeySecret.isBlank();
    return Map.of(
        "admin", allowed,
        "configured", configured,
        "keyId", configured ? maskKey(envRazorpayKeyId) : ""
    );
  }

  public SyncResultResponse connectEnvRazorpay(String ownerSub) {
    if (!isEnvOwner(ownerSub)) {
      throw new AccessDeniedException(
          "Server-configured Razorpay credentials are restricted to the workspace owner. Enter your own Razorpay keys.");
    }
    if (envRazorpayKeyId.isBlank() || envRazorpayKeySecret.isBlank()) {
      throw new IllegalStateException(
          "RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET are not configured on the backend server.");
    }
    return connectAndSync(ownerSub, new ConnectGatewayRequest(
        "RAZORPAY",
        envRazorpayKeyId,
        "Primary Razorpay Account",
        envRazorpayKeySecret
    ));
  }

  private boolean isEnvOwner(String ownerSub) {
    if (adminEmail.isBlank() || ownerSub == null || ownerSub.isBlank()) {
      return false;
    }
    return userRepo.findByGoogleSub(ownerSub)
        .map(u -> adminEmail.equalsIgnoreCase(u.getEmail()))
        .orElse(false);
  }

  public List<GatewayConnectionResponse> listConnections(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    String activeId = user.getActiveMerchantId();
    boolean admin = isEnvOwner(ownerSub);
    return connectionRepo.findByOwnerSubOrderByCreatedAtDesc(ownerSub).stream()
        .filter(conn -> admin || !"RAZORPAY".equalsIgnoreCase(conn.getProvider()))
        .map(conn -> GatewayConnectionResponse.from(
            conn,
            txRepo.countByMerchantId(conn.getMerchantId()),
            activeId))
        .toList();
  }

  public SyncResultResponse connectAndSync(String ownerSub, ConnectGatewayRequest request) {
    String provider = request.provider().trim().toUpperCase(Locale.ROOT);
    if ("RAZORPAY".equals(provider) && !isEnvOwner(ownerSub)) {
      throw new AccessDeniedException(
          "Razorpay portal is restricted to the workspace admin. Please upload your CSV statement instead.");
    }
    PaymentGatewayClient client = clientsByProvider.get(provider);
    if (client == null) {
      throw new IllegalArgumentException(
          "Unsupported gateway provider '" + provider + "'. Choose RAZORPAY or PAYTM_SANDBOX.");
    }

    String merchantId = request.merchantId().trim();
    String secret = request.apiSecret() == null ? "" : request.apiSecret().trim();
    if ("RAZORPAY".equals(provider) && secret.isBlank()) {
      throw new IllegalArgumentException("Razorpay Key Secret is required to fetch transactions.");
    }
    if (!"RAZORPAY".equals(provider)
        && connectionRepo.existsByMerchantIdAndOwnerSubNot(merchantId, ownerSub)) {
      throw new AccessDeniedException("This merchant ID is already linked to another user account.");
    }

    String displayName = (request.displayName() == null || request.displayName().isBlank())
        ? ("RAZORPAY".equals(provider) ? "Razorpay (" + merchantId + ")" : "Paytm Sandbox (" + merchantId + ")")
        : request.displayName().trim();

    GatewayConnection connection = connectionRepo.findByOwnerSubAndMerchantId(ownerSub, merchantId)
        .orElseGet(() -> new GatewayConnection(
            ownerSub,
            provider,
            merchantId,
            displayName,
            maskKey(merchantId),
            cryptoService.encrypt(secret),
            "CONNECTING",
            LocalDateTime.now()
        ));

    connection.updateCredentials(
        provider,
        displayName,
        maskKey(merchantId),
        secret.isBlank() ? connection.getEncryptedSecret() : cryptoService.encrypt(secret)
    );

    String plainSecret = secret.isBlank()
        ? cryptoService.decrypt(connection.getEncryptedSecret())
        : secret;

    // Validate & pull transactions before committing the active switch.
    List<Transaction> fetched = client.fetchTransactions(connection, plainSecret);
    int inserted = saveDeduplicated(fetched);

    LocalDateTime syncTime = LocalDateTime.now();
    connection.markSynced(syncTime);
    connectionRepo.save(connection);

    long totalForMerchant = txRepo.countByMerchantId(merchantId);
    MerchantUser user = loadUser(ownerSub);
    user.switchActiveMerchant(merchantId, displayName);
    userRepo.save(user);

    String msg = totalForMerchant == 0
        ? String.format(
            "Connected %s (%s) and activated workspace %s. 0 transactions exist in this Razorpay account yet — pay a Test Mode Payment Link in Razorpay Dashboard, then click Sync Razorpay.",
            displayName, provider, merchantId)
        : String.format(
            "Connected %s (%s). Fetched %d transactions (%d new, %d already synced).",
            displayName, provider, fetched.size(), inserted, fetched.size() - inserted);

    return new SyncResultResponse(
        merchantId, provider, fetched.size(), inserted, fetched.size() - inserted, syncTime, msg);
  }

  public SyncResultResponse syncActiveGateway(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    String activeMerchantId = user.getActiveMerchantId();
    if (Transaction.DEFAULT_DEMO_MERCHANT_ID.equalsIgnoreCase(activeMerchantId)
        || activeMerchantId.startsWith("USER_")) {
      long count = txRepo.countByMerchantId(activeMerchantId);
      return new SyncResultResponse(
          activeMerchantId,
          "PERSONAL_WORKSPACE",
          (int) count,
          0,
          (int) count,
          LocalDateTime.now(),
          "Personal workspace active (" + count + " imported transactions). Upload a PDF/CSV statement or connect Razorpay (admin).");
    }

    GatewayConnection connection = connectionRepo
        .findByOwnerSubAndMerchantId(ownerSub, activeMerchantId)
        .orElseThrow(() -> new IllegalArgumentException(
            "No gateway connection found for merchant ID " + activeMerchantId));

    if ("RAZORPAY".equalsIgnoreCase(connection.getProvider()) && !isEnvOwner(ownerSub)) {
      throw new AccessDeniedException(
          "Razorpay portal is restricted to the workspace admin. Please upload your CSV statement instead.");
    }

    PaymentGatewayClient client = clientsByProvider.get(connection.getProvider().toUpperCase(Locale.ROOT));
    if (client == null) {
      throw new IllegalStateException("Unsupported provider: " + connection.getProvider());
    }

    String plainSecret = cryptoService.decrypt(connection.getEncryptedSecret());
    List<Transaction> fetched = client.fetchTransactions(connection, plainSecret);
    int inserted = saveDeduplicated(fetched);
    LocalDateTime syncTime = LocalDateTime.now();
    connection.markSynced(syncTime);
    connectionRepo.save(connection);

    return new SyncResultResponse(
        activeMerchantId,
        connection.getProvider(),
        fetched.size(),
        inserted,
        fetched.size() - inserted,
        syncTime,
        "Synced " + fetched.size() + " transactions (" + inserted + " new)."
    );
  }

  public void switchActiveMerchant(String ownerSub, String targetMerchantId) {
    MerchantUser user = loadUser(ownerSub);
    String target = (targetMerchantId == null || targetMerchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : targetMerchantId.trim();

    if (Transaction.DEFAULT_DEMO_MERCHANT_ID.equalsIgnoreCase(target)) {
      user.switchActiveMerchant(Transaction.DEFAULT_DEMO_MERCHANT_ID, user.getFullName());
      userRepo.save(user);
      return;
    }

    if (target.startsWith("USER_")) {
      String ownPrivateId = AuthService.privateWorkspaceId(ownerSub);
      if (!ownPrivateId.equals(target) && !target.equals(user.getActiveMerchantId())) {
        throw new AccessDeniedException("Cannot switch into another user's private workspace.");
      }
      user.switchActiveMerchant(target, user.getFullName());
      userRepo.save(user);
      return;
    }

    if (target.toLowerCase(Locale.ROOT).startsWith("rzp_") && !isEnvOwner(ownerSub)) {
      throw new AccessDeniedException("Razorpay workspace is restricted to the admin account.");
    }

    GatewayConnection connection = connectionRepo.findByOwnerSubAndMerchantId(ownerSub, target)
        .orElseThrow(() -> new IllegalArgumentException(
            "Gateway connection not found for merchant ID: " + target));
    user.switchActiveMerchant(connection.getMerchantId(), connection.getDisplayName());
    userRepo.save(user);
  }

  public TransactionResponse ingestLivePayment(String merchantId, LivePaymentIngestRequest req) {
    String effectiveMerchant = (merchantId == null || merchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : merchantId.trim();

    String method = req.paymentMethod().trim().toUpperCase(Locale.ROOT);
    if (!List.of("UPI", "CARD", "WALLET", "NETBANKING").contains(method)) {
      throw new IllegalArgumentException("Payment method must be UPI, CARD, WALLET, or NETBANKING.");
    }

    String status = req.status().trim().toUpperCase(Locale.ROOT);
    if (!List.of("SUCCESS", "FAILED", "PENDING").contains(status)) {
      throw new IllegalArgumentException("Status must be SUCCESS, FAILED, or PENDING.");
    }

    String channel = (req.paymentChannel() == null || req.paymentChannel().isBlank())
        ? method
        : req.paymentChannel().trim().toUpperCase(Locale.ROOT);

    String refId = (req.referenceId() == null || req.referenceId().isBlank())
        ? generateLiveReferenceId(channel)
        : req.referenceId().trim();

    if (txRepo.existsByReferenceId(refId)) {
      throw new IllegalArgumentException("Transaction reference ID already exists: " + refId);
    }

    BigDecimal amount = req.amount().setScale(2, RoundingMode.HALF_UP);
    BigDecimal feeRate = feeRateFor(method, channel);
    BigDecimal fee = "SUCCESS".equals(status)
        ? amount.multiply(feeRate).setScale(2, RoundingMode.HALF_UP)
        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    String settlementStatus = "SUCCESS".equals(status) ? "PENDING_SETTLEMENT" : "NOT_APPLICABLE";
    String failureReason = "FAILED".equals(status)
        ? (req.failureReason() == null || req.failureReason().isBlank() ? "BANK_TIMEOUT" : req.failureReason().trim())
        : null;

    Transaction saved = txRepo.save(new Transaction(
        effectiveMerchant,
        refId,
        req.customerLabel().trim(),
        method,
        channel,
        amount,
        fee,
        BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
        status,
        failureReason,
        settlementStatus,
        null,
        LocalDateTime.now(),
        null
    ));

    TransactionResponse response = TransactionResponse.from(saved);
    streamService.publishPayment(effectiveMerchant, response);
    return response;
  }

  public TransactionResponse simulateLivePayment(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    String merchantId = user.getActiveMerchantId();
    LiveAppTemplate app = LIVE_APPS.get(random.nextInt(LIVE_APPS.size()));
    String customer = LIVE_CUSTOMERS[random.nextInt(LIVE_CUSTOMERS.length)];
    BigDecimal amount = BigDecimal.valueOf(85 + random.nextInt(3200)).setScale(2, RoundingMode.HALF_UP);
    String status = random.nextInt(100) < app.failPct() ? "FAILED" : "SUCCESS";
    String reason = "FAILED".equals(status) ? "BANK_TIMEOUT" : null;

    return ingestLivePayment(merchantId, new LivePaymentIngestRequest(
        null,
        customer,
        app.method(),
        app.channel(),
        amount,
        status,
        reason
    ));
  }

  public int saveDeduplicated(List<Transaction> candidates) {
    if (candidates.isEmpty()) {
      return 0;
    }
    List<String> refIds = candidates.stream().map(Transaction::getReferenceId).toList();
    Set<String> existing = new HashSet<>(txRepo.findExistingReferenceIds(refIds));

    List<Transaction> toInsert = new ArrayList<>();
    for (Transaction tx : candidates) {
      if (existing.add(tx.getReferenceId())) {
        toInsert.add(tx);
      }
    }
    if (!toInsert.isEmpty()) {
      txRepo.saveAll(toInsert);
    }
    return toInsert.size();
  }

  private MerchantUser loadUser(String ownerSub) {
    return userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
  }

  private BigDecimal feeRateFor(String method, String channel) {
    if ("UPI".equals(method)) {
      return BigDecimal.ZERO;
    }
    if ("WALLET".equals(method)) {
      return new BigDecimal("0.0085");
    }
    if ("NETBANKING".equals(method)) {
      return new BigDecimal("0.0140");
    }
    return channel.contains("DEBIT") ? new BigDecimal("0.0090") : new BigDecimal("0.0185");
  }

  private String generateLiveReferenceId(String channel) {
    String prefix = channel.contains("GPAY") ? "GPY"
        : (channel.contains("PHONEPE") ? "PPE" : "LIVE");
    return prefix + "-" + Long.toString(System.currentTimeMillis(), 36).toUpperCase(Locale.ROOT)
        + "-" + (100 + random.nextInt(900));
  }

  public static String sanitizeDisplayName(String displayName) {
    if (displayName == null || displayName.isBlank()) {
      return "Razorpay Account";
    }
    return displayName.replaceAll("rzp_(?:test|live)_[A-Za-z0-9]+", "••••••••");
  }

  private String maskKey(String id) {
    if (id.length() <= 8) {
      return "••••••••";
    }
    return id.substring(0, 6) + "••••" + id.substring(id.length() - 4);
  }
}
