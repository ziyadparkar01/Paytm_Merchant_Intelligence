package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.AssistantRequest.ChatTurn;
import com.example.merchantintelligence.dto.AssistantResponse;
import com.example.merchantintelligence.dto.AssistantResponse.AssistantTable;
import com.example.merchantintelligence.dto.DashboardResponse;
import com.example.merchantintelligence.dto.InsightsResponse;
import com.example.merchantintelligence.dto.ReconciliationResponse;
import com.example.merchantintelligence.dto.ReconciliationResponse.SettlementSummary;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.ChannelReliability;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.FailureReasonStat;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.PeakActivity;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.PeriodComparison;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Financial analyst engine grounded in live database queries for the active user/merchant
 * workspace, with category classification, multi-filter querying, conversation memory,
 * and optional external LLM synthesis (Gemini / Groq / OpenAI).
 */
@Service
public class AssistantService {

  private static final String STATUS_SUCCESS = "SUCCESS";
  private static final String STATUS_FAILED = "FAILED";
  private static final String MODE_DETERMINISTIC = "DETERMINISTIC_VERIFIED";
  private static final String MODE_LLM_GROUNDED = "LLM_GROUNDED";
  private static final String WORKSPACE_NOTE =
      "Calculations use only transactions recorded in your active workspace.";
  private static final DateTimeFormatter MONTH_LABEL_FMT = DateTimeFormatter.ofPattern("MMM yyyy");
  private static final DateTimeFormatter TX_TIME_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a");

  private static final Pattern MIN_AMOUNT_PATTERN = Pattern.compile(
      "(?:above|over|greater than|more than|at least|minimum|min|>=|>)\\s*(?:₹|rs\\.?|inr)?\\s*([0-9]+(?:\\.[0-9]+)?)",
      Pattern.CASE_INSENSITIVE
  );
  private static final Pattern MAX_AMOUNT_PATTERN = Pattern.compile(
      "(?:under|below|less than|at most|maximum|max|<=|<)\\s*(?:₹|rs\\.?|inr)?\\s*([0-9]+(?:\\.[0-9]+)?)",
      Pattern.CASE_INSENSITIVE
  );
  private static final Pattern BETWEEN_AMOUNT_PATTERN = Pattern.compile(
      "between\\s*(?:₹|rs\\.?|inr)?\\s*([0-9]+(?:\\.[0-9]+)?)\\s*(?:and|to|-)\\s*(?:₹|rs\\.?|inr)?\\s*([0-9]+(?:\\.[0-9]+)?)",
      Pattern.CASE_INSENSITIVE
  );
  private static final Pattern LIMIT_PATTERN = Pattern.compile(
      "(?:top|last|recent|latest|first|show)\\s+([1-9][0-9]?)",
      Pattern.CASE_INSENSITIVE
  );
  private static final Pattern EMAIL_OR_VPA_PATTERN = Pattern.compile(
      "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+"
  );
  private static final Pattern PHONE_PATTERN = Pattern.compile(
      "(?:\\+?\\d{1,3}[\\s-])?(?:\\b\\d{8,15}\\b|\\b\\d{4,5}[\\s-]\\d{4,6}\\b|\\b\\d{3}[\\s-]\\d{3}[\\s-]\\d{4}\\b)|\\+\\d{8,15}\\b"
  );

  private static final Set<String> STOP_WORDS = Set.of(
      "how", "much", "many", "did", "do", "does", "was", "were", "is", "are", "the", "a", "an",
      "i", "my", "me", "we", "our", "you", "your", "to", "from", "with", "for", "on",
      "in", "at", "of", "by", "and", "or", "pay", "paid", "spend", "spent", "send", "sent",
      "receive", "received", "transaction", "transactions", "txns", "txn", "payment",
      "payments", "money", "amount", "total", "show", "give", "tell", "list", "all", "any",
      "what", "which", "who", "when", "where", "about", "find", "check", "history", "between",
      "table", "categor", "category", "categories", "expense", "expenses", "advice", "save",
      "saving", "savings", "budget", "reduce", "tips", "above", "over", "under", "below",
      "more", "less", "than", "only", "those", "them", "that", "these", "details", "recent",
      "latest", "top", "last", "week", "days", "month", "today", "yesterday", "smallest",
      "minimum", "lowest", "frequent", "often", "recurring", "subscriptions", "food", "dining",
      "groceries", "shopping", "travel", "commute", "entertainment", "health", "pharmacy",
      "bills", "transfers", "p2p"
  );

  private static final String SYSTEM_PROMPT = """
      You are a precise personal and merchant financial analyst.
      Respond directly, concisely, and naturally using ONLY exact facts from Verified Backend Context JSON.
      Never invent amounts, dates, or merchant names, and never mention being an AI model or add generic disclaimers.
      Always format Indian Rupees with ₹. Keep responses sharp (2-4 sentences) since a data table renders right below.
      """;

  private final TransactionRepository repo;
  private final MerchantService merchantService;
  private final AnalyticsService analyticsService;
  private final ReconciliationService reconciliationService;
  private final LlmClient llmClient;
  private final ObjectMapper objectMapper;
  private final ConsentService consentService;

  public AssistantService(
      TransactionRepository repo,
      MerchantService merchantService,
      AnalyticsService analyticsService,
      ReconciliationService reconciliationService,
      LlmClient llmClient,
      ObjectMapper objectMapper) {
    this(repo, merchantService, analyticsService, reconciliationService, llmClient, objectMapper, null);
  }

  @Autowired
  public AssistantService(
      TransactionRepository repo,
      MerchantService merchantService,
      AnalyticsService analyticsService,
      ReconciliationService reconciliationService,
      LlmClient llmClient,
      ObjectMapper objectMapper,
      ConsentService consentService) {
    this.repo = repo;
    this.merchantService = merchantService;
    this.analyticsService = analyticsService;
    this.reconciliationService = reconciliationService;
    this.llmClient = llmClient;
    this.objectMapper = objectMapper;
    this.consentService = consentService;
  }

  public AssistantResponse ask(String rawQuestion) {
    return ask(Transaction.DEFAULT_DEMO_MERCHANT_ID, null, rawQuestion, List.of(), "en");
  }

  public AssistantResponse ask(String merchantId, String rawQuestion) {
    return ask(merchantId, null, rawQuestion, List.of(), "en");
  }

  public AssistantResponse summarizeWorkspace(String merchantId) {
    String mid = normalizeMerchant(merchantId);
    VerifiedSnapshot snapshot = buildVerifiedSnapshot(mid);
    if (snapshot.dashboard().totalTransactions() == 0) {
      return new AssistantResponse(
          "No transactions in this workspace yet. Upload a Google Pay, Paytm, or Bank statement PDF/CSV (or connect Razorpay if admin) to see your breakdown.",
          MODE_DETERMINISTIC,
          WORKSPACE_NOTE,
          List.of("0 transactions"),
          null,
          List.of("0 transactions"),
          List.of("How much did I spend vs receive?", "Categorize my expenses")
      );
    }

    String summaryText = buildExecutiveDigest(snapshot);
    if (snapshot.allTransactions().stream().anyMatch(t -> "UNKNOWN".equalsIgnoreCase(t.getStatus()))) {
      summaryText += " Some outcomes are unknown. Statement cash flows do not confirm payment success or settlement.";
    }
    AssistantTable summaryTable = snapshot.cashFlow().hasSplitDirections()
        ? buildMonthlyTable(snapshot)
        : buildTopCounterpartiesTable("Top Counterparties", snapshot.topPaid());
    List<String> facts = buildSummaryFacts(snapshot);
    List<String> highlights = collectExecutiveHighlights(snapshot);
    List<String> followUps = List.of(
        "Categorize my expenses",
        "Give me advice to save money",
        "How much did I spend vs receive?"
    );

    return new AssistantResponse(
        summaryText, MODE_DETERMINISTIC, WORKSPACE_NOTE, facts, summaryTable, highlights, followUps);
  }

  public AssistantResponse ask(String merchantId, String rawQuestion, List<ChatTurn> history) {
    return ask(merchantId, null, rawQuestion, history, "en");
  }

  public AssistantResponse ask(
      String merchantId, String rawQuestion, List<ChatTurn> history, String lang) {
    return ask(merchantId, null, rawQuestion, history, lang);
  }

  public AssistantResponse ask(
      String merchantId,
      String ownerSub,
      String rawQuestion,
      List<ChatTurn> history,
      String lang) {
    String mid = normalizeMerchant(merchantId);
    String normalizedLang = normalizeLang(lang);
    String question = rawQuestion == null ? "" : rawQuestion.trim();
    if (question.isBlank() || question.length() > 500) {
      throw new IllegalArgumentException("Question must contain 1–500 characters.");
    }

    List<ChatTurn> safeHistory = history == null ? List.of() : history;
    VerifiedSnapshot snapshot = buildVerifiedSnapshot(mid);
    String effectiveQuestion = enrichWithConversationMemory(question, safeHistory);

    QueryFilters filters = parseFilters(effectiveQuestion);
    CounterpartyQueryResult counterpartyMatch = findMatchingCounterparties(
        effectiveQuestion, snapshot.allTransactions(), filters);

    List<String> factsUsed = selectRelevantFacts(effectiveQuestion, snapshot, counterpartyMatch, filters);
    AssistantTable table = buildTableForQuestion(effectiveQuestion, snapshot, counterpartyMatch, filters);
    List<String> highlights = extractHighlights(effectiveQuestion, snapshot, counterpartyMatch, filters);
    List<String> followUps = suggestFollowUps(effectiveQuestion, snapshot, filters);

    boolean consentPermitted = consentService == null
        || (ownerSub != null && consentService.hasActiveConsent(ownerSub));
    if (llmClient.isConfigured() && consentPermitted) {
      String systemPrompt = buildSystemPrompt(normalizedLang);
      String contextJson = serializeContext(snapshot, counterpartyMatch);
      String userPrompt = "Workspace Data (JSON):\n" + contextJson + "\n\nQuestion: " + question;
      Optional<String> llmReply = safeHistory.isEmpty()
          ? llmClient.generateGroundedAnswer(systemPrompt, userPrompt)
          : llmClient.generateGroundedAnswer(systemPrompt, safeHistory, userPrompt);
      boolean hasCashEvidence = DecisionLedger.hasCashEvidence(snapshot.allTransactions());
      if (llmReply.isPresent()
          && ComplianceGuardrail.isSafeAssistantOutput(llmReply.get(), hasCashEvidence)) {
        return new AssistantResponse(
            llmReply.get(), MODE_LLM_GROUNDED, WORKSPACE_NOTE, factsUsed, table, highlights, followUps);
      }
    }

    String answer = answerDeterministically(
        effectiveQuestion, snapshot, counterpartyMatch, filters, normalizedLang);
    return new AssistantResponse(
        answer, MODE_DETERMINISTIC, WORKSPACE_NOTE, factsUsed, table, highlights, followUps);
  }

  private String enrichWithConversationMemory(String question, List<ChatTurn> history) {
    if (history.isEmpty()) {
      return question;
    }
    String q = question.toLowerCase(Locale.ROOT);
    int wordCount = q.split("\\s+").length;
    boolean isShortFollowUp = wordCount <= 8 && (
        q.contains("above") || q.contains("over") || q.contains("under") || q.contains("below")
            || q.contains("only") || q.contains("those") || q.contains("them")
            || q.contains("what about") || q.contains("show") || q.contains("list")
            || q.contains("details") || q.contains("between") || detectMentionedMonth(q) != null
    );
    if (!isShortFollowUp) {
      return question;
    }

    for (int i = history.size() - 1; i >= 0; i--) {
      ChatTurn turn = history.get(i);
      if (turn != null && "user".equalsIgnoreCase(turn.role()) && turn.content() != null) {
        String prev = turn.content().trim();
        if (!prev.isBlank() && !prev.equalsIgnoreCase(question)) {
          // Avoid stacking multiple thresholds; carry forward the earlier topic text
          String prevClean = MIN_AMOUNT_PATTERN.matcher(prev).replaceAll("");
          prevClean = MAX_AMOUNT_PATTERN.matcher(prevClean).replaceAll("").trim();
          return (prevClean.isBlank() ? prev : prevClean) + " " + question;
        }
      }
    }
    return question;
  }

  private QueryFilters parseFilters(String question) {
    String q = question.toLowerCase(Locale.ROOT);

    BigDecimal minAmount = null;
    BigDecimal maxAmount = null;
    Matcher betweenMatcher = BETWEEN_AMOUNT_PATTERN.matcher(question);
    if (betweenMatcher.find()) {
      BigDecimal a = parseDecimal(betweenMatcher.group(1));
      BigDecimal b = parseDecimal(betweenMatcher.group(2));
      if (a != null && b != null) {
        minAmount = a.min(b);
        maxAmount = a.max(b);
      }
    } else {
      Matcher minM = MIN_AMOUNT_PATTERN.matcher(question);
      if (minM.find()) {
        minAmount = parseDecimal(minM.group(1));
      }
      Matcher maxM = MAX_AMOUNT_PATTERN.matcher(question);
      if (maxM.find()) {
        maxAmount = parseDecimal(maxM.group(1));
      }
    }

    Month month = detectMentionedMonth(q);
    Integer daysWindow = null;
    boolean yesterdayOnly = false;
    if (q.contains("yesterday")) {
      yesterdayOnly = true;
    } else if (q.contains("today")) {
      daysWindow = 1;
    } else if (q.contains("7 day") || q.contains("last week") || q.contains("this week") || q.contains("past week")) {
      daysWindow = 7;
    } else if (q.contains("30 day") || q.contains("past month") || q.contains("this month")) {
      daysWindow = 30;
    }

    String direction = null; // "SENT" or "RECEIVED"
    boolean mentionsSent = q.contains("paid") || q.contains("spent") || q.contains("spend")
        || q.contains("sent") || q.contains("outgoing") || q.contains("expense");
    boolean mentionsRec = q.contains("received") || q.contains("sent me") || q.contains("incoming")
        || q.contains("income") || q.contains("credited");
    if (mentionsSent && !mentionsRec && !q.contains("flow")) {
      direction = "SENT";
    } else if (mentionsRec && !mentionsSent && !q.contains("flow")) {
      direction = "RECEIVED";
    }

    String category = isCategoryQuestion(q) ? null : detectCategoryFilter(q);

    int limit = 15;
    Matcher limitMatcher = LIMIT_PATTERN.matcher(question);
    if (limitMatcher.find()) {
      try {
        limit = Math.max(1, Math.min(30, Integer.parseInt(limitMatcher.group(1))));
      } catch (NumberFormatException ignored) {
      }
    }

    return new QueryFilters(minAmount, maxAmount, month, daysWindow, yesterdayOnly, direction, category, limit);
  }

  private BigDecimal parseDecimal(String raw) {
    try {
      return new BigDecimal(raw);
    } catch (Exception ex) {
      return null;
    }
  }

  private VerifiedSnapshot buildVerifiedSnapshot(String mid) {
    LocalDate today = LocalDate.now();
    LocalDateTime todayStart = today.atStartOfDay();
    LocalDateTime tomorrowStart = today.plusDays(1).atStartOfDay();
    LocalDateTime weekStart = today.minusDays(6).atStartOfDay();

    BigDecimal todaySuccessValue = safe(
        repo.sumAmountByMerchantStatusAndTimeRange(mid, STATUS_SUCCESS, todayStart, tomorrowStart));
    long todaySuccessCount =
        repo.countByMerchantStatusAndTimeRange(mid, STATUS_SUCCESS, todayStart, tomorrowStart);
    long todayFailedCount =
        repo.countByMerchantStatusAndTimeRange(mid, STATUS_FAILED, todayStart, tomorrowStart);

    BigDecimal weekSuccessValue = safe(
        repo.sumAmountByMerchantStatusAndTimeRange(mid, STATUS_SUCCESS, weekStart, tomorrowStart));
    long weekFailedCount =
        repo.countByMerchantStatusAndTimeRange(mid, STATUS_FAILED, weekStart, tomorrowStart);

    DashboardResponse dashboard = merchantService.dashboard(mid);
    InsightsResponse insights = merchantService.insights(mid);
    SmartAnalyticsResponse smart = analyticsService.getSmartAnalytics(mid);
    ReconciliationResponse recon = reconciliationService.getReconciliationReport(mid);
    List<Transaction> allTransactions = repo.findByMerchantIdOrderByTransactionTimeDesc(mid);

    CashFlowSummary cashFlow = buildCashFlowSummary(allTransactions);
    List<CounterpartyStat> topPaid = rankCounterparties(allTransactions, false, 8);
    List<CounterpartyStat> topReceived = rankCounterparties(allTransactions, true, 8);
    Map<YearMonth, MonthlyTotals> monthlyBreakdown = buildMonthlyBreakdown(allTransactions);
    List<CategoryStat> categoryBreakdown = buildCategoryBreakdown(allTransactions);

    return new VerifiedSnapshot(
        today.toString(),
        todaySuccessValue,
        todaySuccessCount,
        todayFailedCount,
        weekSuccessValue,
        weekFailedCount,
        dashboard,
        insights,
        smart,
        recon.summary(),
        allTransactions,
        cashFlow,
        topPaid,
        topReceived,
        monthlyBreakdown,
        categoryBreakdown
    );
  }

  private String buildExecutiveDigest(VerifiedSnapshot s) {
    CashFlowSummary cf = s.cashFlow();
    String topPaidNote = s.topPaid().isEmpty()
        ? ""
        : String.format(" Highest recipient is %s (%s across %d txns).",
            s.topPaid().get(0).name(), money(s.topPaid().get(0).totalAmount()), s.topPaid().get(0).count());
    String topCatNote = findTopMerchantCategory(s.categoryBreakdown())
        .map(c -> String.format(" Top spend category: %s (%s).", c.category(), money(c.totalAmount())))
        .orElse("");

    if (cf.hasSplitDirections()) {
      BigDecimal net = cf.receivedTotal().subtract(cf.sentTotal());
      String netSign = net.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "-";
      return String.format(
          "From %s to %s (%d transactions), total outgoing spend is %s (%d txns) and incoming receipts total %s (%d txns), "
              + "with a net balance of %s%s.%s%s Average transaction is %s.",
          cf.earliestDate(),
          cf.latestDate(),
          s.dashboard().totalTransactions(),
          money(cf.sentTotal()),
          cf.sentCount(),
          money(cf.receivedTotal()),
          cf.receivedCount(),
          netSign,
          money(net.abs()),
          topPaidNote,
          topCatNote,
          money(cf.averageAmount())
      );
    }

    return String.format(
        "From %s to %s, total successful volume is %s across %d transactions (%.1f%% success rate). "
            + "Leading payment method is %s, peak day was %s (%s), and average amount is %s.%s",
        cf.earliestDate(),
        cf.latestDate(),
        money(s.dashboard().totalTransactionValue()),
        s.dashboard().totalTransactions(),
        s.dashboard().successRate(),
        s.insights().topPaymentMethod(),
        s.smart().peakActivity().highestDayDate(),
        money(s.smart().peakActivity().highestDayVolume()),
        money(cf.averageAmount()),
        topPaidNote
    );
  }

  private List<String> buildSummaryFacts(VerifiedSnapshot s) {
    List<String> facts = new ArrayList<>();
    facts.add("Range: " + s.cashFlow().earliestDate() + " to " + s.cashFlow().latestDate());
    if (s.cashFlow().hasSplitDirections()) {
      facts.add("Sent: " + money(s.cashFlow().sentTotal()) + " (" + s.cashFlow().sentCount() + " txns)");
      facts.add("Received: " + money(s.cashFlow().receivedTotal()) + " (" + s.cashFlow().receivedCount() + " txns)");
    } else {
      facts.add("Volume: " + money(s.dashboard().totalTransactionValue()));
      facts.add("Success rate: " + s.dashboard().successRate() + "%");
    }
    findTopMerchantCategory(s.categoryBreakdown()).ifPresent(c ->
        facts.add("Top category: " + c.category() + " (" + money(c.totalAmount()) + ")"));
    return facts;
  }

  private List<String> collectExecutiveHighlights(VerifiedSnapshot s) {
    Set<String> terms = new LinkedHashSet<>();
    if (s.cashFlow().hasSplitDirections()) {
      terms.add(money(s.cashFlow().sentTotal()));
      terms.add(money(s.cashFlow().receivedTotal()));
    } else {
      terms.add(money(s.dashboard().totalTransactionValue()));
    }
    if (!s.topPaid().isEmpty()) {
      terms.add(s.topPaid().get(0).name());
      terms.add(money(s.topPaid().get(0).totalAmount()));
    }
    findTopMerchantCategory(s.categoryBreakdown()).ifPresent(c -> {
      terms.add(c.category());
      terms.add(money(c.totalAmount()));
    });
    return new ArrayList<>(terms);
  }

  private AssistantTable buildTableForQuestion(
      String question,
      VerifiedSnapshot s,
      CounterpartyQueryResult counterpartyMatch,
      QueryFilters filters) {
    if (s.dashboard().totalTransactions() == 0) {
      return null;
    }

    String q = question.toLowerCase(Locale.ROOT);
    if (isCategoryQuestion(q) || isCoachingQuestion(q)) {
      return buildCategoryTable(s);
    }
    if (filters.category() != null) {
      return buildFilteredTransactionsTable(
          filters.category() + " Transactions", filterTransactions(s.allTransactions(), filters), filters.limit());
    }
    if (q.contains("recurring") || q.contains("most frequent") || q.contains("often")) {
      return buildTopCounterpartiesTable("Most Frequent Payees", rankFrequentCounterparties(s.allTransactions(), 10));
    }
    if (filters.month() != null) {
      return buildSingleMonthTable(filters.month(), s, filters);
    }
    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()
        && !isGenericOverviewQuestion(q)) {
      return buildCounterpartyTransactionsTable(counterpartyMatch);
    }
    if (hasTransactionSliceQuery(q, filters)) {
      List<Transaction> sliced = filterTransactions(s.allTransactions(), filters);
      if (q.contains("smallest") || q.contains("minimum") || q.contains("lowest")) {
        sliced = sliced.stream()
            .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
            .sorted(Comparator.comparing(t -> safe(t.getAmount())))
            .toList();
      } else if (q.contains("top ") && !q.contains("method") && !q.contains("reason")) {
        sliced = sliced.stream()
            .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
            .sorted(Comparator.comparing((Transaction t) -> safe(t.getAmount())).reversed())
            .toList();
      }
      return buildFilteredTransactionsTable(
          buildSliceTitle(q, filters), sliced, filters.limit());
    }
    if (q.contains("spend") || q.contains("spent") || q.contains("flow")
        || (q.contains("sent") && q.contains("receiv"))
        || q.contains("income") || q.contains("balance")) {
      return buildCashFlowTable(s);
    }
    if (q.contains("who") || q.contains("merchant") || q.contains("person")
        || q.contains("people") || q.contains("shop")
        || (q.contains("top") && !q.contains("method") && !q.contains("reason"))) {
      boolean askSenders = q.contains("received") || q.contains("sent me") || q.contains("from");
      List<CounterpartyStat> stats = askSenders && !s.topReceived().isEmpty()
          ? s.topReceived()
          : (s.topPaid().isEmpty() ? s.topReceived() : s.topPaid());
      String title = askSenders && !s.topReceived().isEmpty()
          ? "Top Senders"
          : "Top Recipients";
      return buildTopCounterpartiesTable(title, stats);
    }
    if (q.contains("largest") || q.contains("biggest") || q.contains("average") || q.contains("avg")) {
      return buildLargestTransactionsTable(s);
    }
    if (q.contains("breakdown") || q.contains("month") || q.contains("summari")
        || q.contains("summary") || q.contains("performance")) {
      return buildMonthlyTable(s);
    }
    if (q.contains("fail") || q.contains("issue") || q.contains("problem") || q.contains("reason")) {
      return buildFailureTable(s.smart().topFailureReasons());
    }
    if (q.contains("method") || q.contains("channel") || q.contains("mix")
        || q.contains("upi") || q.contains("card") || q.contains("wallet")) {
      return buildChannelTable(s.smart().channelReliability());
    }
    if (q.contains("reconcil") || q.contains("settle") || q.contains("discrepanc") || q.contains("unmatched")) {
      return buildReconciliationTable(s.reconciliation());
    }
    return buildFilteredTransactionsTable("Recent Transactions", s.allTransactions(), 10);
  }

  private boolean hasTransactionSliceQuery(String q, QueryFilters f) {
    if (q.contains("fail") || q.contains("issue") || q.contains("problem")
        || q.contains("reconcil") || q.contains("highest") || q.contains("best day")
        || q.contains("peak") || q.contains("success rate")) {
      return false;
    }
    return f.minAmount() != null || f.maxAmount() != null || f.daysWindow() != null || f.yesterdayOnly()
        || q.contains("recent") || q.contains("latest") || q.contains("last ") || q.contains("top ")
        || q.contains("smallest") || q.contains("minimum") || q.contains("lowest")
        || (f.direction() != null && (q.contains("show") || q.contains("list") || q.contains("all")));
  }

  private String buildSliceTitle(String q, QueryFilters f) {
    if (q.contains("smallest") || q.contains("minimum") || q.contains("lowest")) {
      return "Smallest Transactions";
    }
    if (f.minAmount() != null && f.maxAmount() != null) {
      return "Transactions between " + money(f.minAmount()) + " and " + money(f.maxAmount());
    }
    if (f.minAmount() != null) {
      return "Transactions >= " + money(f.minAmount());
    }
    if (f.maxAmount() != null) {
      return "Transactions <= " + money(f.maxAmount());
    }
    if (f.yesterdayOnly()) {
      return "Yesterday's Transactions";
    }
    if (f.daysWindow() != null) {
      return f.daysWindow() == 1 ? "Today's Transactions" : "Last " + f.daysWindow() + " Days Transactions";
    }
    if ("SENT".equals(f.direction())) {
      return "Outgoing Payments (up to " + f.limit() + ")";
    }
    if ("RECEIVED".equals(f.direction())) {
      return "Incoming Receipts (up to " + f.limit() + ")";
    }
    return "Matching Transactions (up to " + f.limit() + ")";
  }

  private AssistantTable buildFilteredTransactionsTable(String title, List<Transaction> items, int limit) {
    if (items == null || items.isEmpty()) {
      return null;
    }
    List<List<String>> rows = items.stream()
        .limit(limit)
        .map(t -> List.of(
            t.getTransactionTime().format(TX_TIME_FMT),
            t.getCustomerLabel(),
            classifyCategory(t),
            directionLabel(t),
            money(t.getAmount())
        ))
        .toList();
    return new AssistantTable(
        title,
        List.of("Date & Time", "Counterparty", "Category", "Direction / Channel", "Amount"),
        rows
    );
  }

  private AssistantTable buildCategoryTable(VerifiedSnapshot s) {
    if (s.categoryBreakdown().isEmpty()) {
      return null;
    }
    BigDecimal grandTotal = s.categoryBreakdown().stream()
        .map(CategoryStat::totalAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    List<List<String>> rows = new ArrayList<>();
    for (CategoryStat stat : s.categoryBreakdown()) {
      double share = grandTotal.compareTo(BigDecimal.ZERO) > 0
          ? stat.totalAmount().doubleValue() * 100.0 / grandTotal.doubleValue()
          : 0.0;
      rows.add(List.of(
          stat.category(),
          String.valueOf(stat.count()),
          money(stat.totalAmount()),
          String.format("%.1f%%", share),
          stat.topExample()
      ));
    }
    return new AssistantTable(
        "Spending Breakdown by Category",
        List.of("Category", "Txns", "Total Amount", "Share", "Top Merchant / Contact"),
        rows
    );
  }

  private AssistantTable buildCounterpartyTransactionsTable(CounterpartyQueryResult match) {
    List<List<String>> rows = match.matches().stream()
        .limit(20)
        .map(t -> List.of(
            t.getTransactionTime().format(TX_TIME_FMT),
            t.getCustomerLabel(),
            directionLabel(t),
            t.getReferenceId(),
            t.getStatus(),
            money(t.getAmount())
        ))
        .toList();
    return new AssistantTable(
        "Matching Transactions for \"" + match.queryTerm() + "\"",
        List.of("Date & Time", "Counterparty", "Direction / Channel", "Reference ID", "Status", "Amount"),
        rows
    );
  }

  private AssistantTable buildSingleMonthTable(Month month, VerifiedSnapshot s, QueryFilters filters) {
    List<Transaction> matches = filterTransactions(s.allTransactions(), filters).stream()
        .limit(25)
        .toList();
    if (matches.isEmpty()) {
      return null;
    }
    List<List<String>> rows = matches.stream()
        .map(t -> List.of(
            t.getTransactionTime().format(TX_TIME_FMT),
            t.getCustomerLabel(),
            directionLabel(t),
            t.getReferenceId(),
            money(t.getAmount())
        ))
        .toList();
    String monthTitle = month.name().charAt(0) + month.name().substring(1).toLowerCase(Locale.ENGLISH);
    return new AssistantTable(
        monthTitle + " Transactions",
        List.of("Date & Time", "Counterparty", "Direction / Channel", "Reference ID", "Amount"),
        rows
    );
  }

  private AssistantTable buildCashFlowTable(VerifiedSnapshot s) {
    CashFlowSummary cf = s.cashFlow();
    List<List<String>> rows = new ArrayList<>();
    if (cf.hasSplitDirections()) {
      BigDecimal avgSent = cf.sentCount() > 0
          ? cf.sentTotal().divide(BigDecimal.valueOf(cf.sentCount()), 2, RoundingMode.HALF_UP)
          : BigDecimal.ZERO;
      BigDecimal avgRec = cf.receivedCount() > 0
          ? cf.receivedTotal().divide(BigDecimal.valueOf(cf.receivedCount()), 2, RoundingMode.HALF_UP)
          : BigDecimal.ZERO;
      BigDecimal net = cf.receivedTotal().subtract(cf.sentTotal());
      String netFormatted = (net.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "-") + money(net.abs());
      rows.add(List.of("Sent (Outgoing)", String.valueOf(cf.sentCount()), money(cf.sentTotal()), money(avgSent)));
      rows.add(List.of("Received (Incoming)", String.valueOf(cf.receivedCount()), money(cf.receivedTotal()), money(avgRec)));
      rows.add(List.of("Net Cash Flow", String.valueOf(cf.sentCount() + cf.receivedCount()), netFormatted, money(cf.averageAmount())));
    } else {
      rows.add(List.of("Total Successful", String.valueOf(s.dashboard().successfulTransactions()),
          money(s.dashboard().totalTransactionValue()), money(cf.averageAmount())));
    }
    return new AssistantTable(
        "Cash Flow Summary (" + cf.earliestDate() + " to " + cf.latestDate() + ")",
        List.of("Category", "Transactions", "Total Amount", "Average Ticket"),
        rows
    );
  }

  private AssistantTable buildTopCounterpartiesTable(String title, List<CounterpartyStat> stats) {
    if (stats.isEmpty()) {
      return null;
    }
    List<List<String>> rows = new ArrayList<>();
    int rank = 1;
    for (CounterpartyStat stat : stats) {
      BigDecimal avg = stat.count() > 0
          ? stat.totalAmount().divide(BigDecimal.valueOf(stat.count()), 2, RoundingMode.HALF_UP)
          : BigDecimal.ZERO;
      rows.add(List.of(
          "#" + rank++,
          stat.name(),
          String.valueOf(stat.count()),
          money(stat.totalAmount()),
          money(avg)
      ));
    }
    return new AssistantTable(
        title,
        List.of("Rank", "Person / Merchant", "Txns", "Total Amount", "Avg Amount"),
        rows
    );
  }

  private AssistantTable buildLargestTransactionsTable(VerifiedSnapshot s) {
    List<Transaction> top = s.allTransactions().stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .sorted(Comparator.comparing((Transaction t) -> safe(t.getAmount())).reversed())
        .limit(8)
        .toList();
    if (top.isEmpty()) {
      return null;
    }
    List<List<String>> rows = new ArrayList<>();
    int rank = 1;
    for (Transaction t : top) {
      rows.add(List.of(
          "#" + rank++,
          t.getTransactionTime().toLocalDate().toString(),
          t.getCustomerLabel(),
          directionLabel(t),
          money(t.getAmount())
      ));
    }
    return new AssistantTable(
        "Largest Transactions",
        List.of("Rank", "Date", "Counterparty", "Direction / Channel", "Amount"),
        rows
    );
  }

  private AssistantTable buildMonthlyTable(VerifiedSnapshot s) {
    if (s.monthlyBreakdown().isEmpty()) {
      return null;
    }
    boolean split = s.cashFlow().hasSplitDirections();
    List<List<String>> rows = new ArrayList<>();
    for (Map.Entry<YearMonth, MonthlyTotals> entry : s.monthlyBreakdown().entrySet()) {
      MonthlyTotals m = entry.getValue();
      if (split) {
        BigDecimal net = m.receivedTotal().subtract(m.sentTotal());
        String netStr = (net.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "-") + money(net.abs());
        rows.add(List.of(
            entry.getKey().format(MONTH_LABEL_FMT),
            String.valueOf(m.totalCount()),
            money(m.sentTotal()),
            money(m.receivedTotal()),
            netStr
        ));
      } else {
        rows.add(List.of(
            entry.getKey().format(MONTH_LABEL_FMT),
            String.valueOf(m.totalCount()),
            money(m.totalAmount())
        ));
      }
    }
    return split
        ? new AssistantTable("Monthly Sent vs. Received Breakdown",
            List.of("Month", "Txns", "Sent (Out)", "Received (In)", "Net Flow"), rows)
        : new AssistantTable("Monthly Transaction Summary",
            List.of("Month", "Txns", "Total Volume"), rows);
  }

  private AssistantTable buildChannelTable(List<ChannelReliability> channels) {
    if (channels == null || channels.isEmpty()) {
      return null;
    }
    List<List<String>> rows = channels.stream()
        .map(c -> List.of(
            c.paymentChannel(),
            String.valueOf(c.totalCount()),
            c.failureRatePct() + "%",
            money(c.feePaid()),
            money(c.successfulVolume())
        ))
        .toList();
    return new AssistantTable(
        "Channel Breakdown",
        List.of("Channel", "Txns", "Failure Rate", "Fees Paid", "Volume"),
        rows
    );
  }

  private AssistantTable buildFailureTable(List<FailureReasonStat> reasons) {
    if (reasons == null || reasons.isEmpty()) {
      return null;
    }
    List<List<String>> rows = reasons.stream()
        .map(r -> List.of(r.reason(), String.valueOf(r.count()), money(r.lostVolume())))
        .toList();
    return new AssistantTable(
        "Failure Reason Diagnostics",
        List.of("Failure Reason", "Failed Txns", "Volume at Risk"),
        rows
    );
  }

  private AssistantTable buildReconciliationTable(SettlementSummary r) {
    List<List<String>> rows = List.of(
        List.of("Settled Transactions", r.settledCount() + " (" + r.reconciledRatePct() + "%)", money(r.actualSettledAmount())),
        List.of("Pending Settlement", String.valueOf(r.pendingSettlementCount()), money(r.pendingSettlementAmount())),
        List.of("Unmatched Exceptions", String.valueOf(r.unmatchedCount()), money(r.unmatchedAmount())),
        List.of("Discrepancy Shortfall", String.valueOf(r.discrepancyCount()), money(r.totalDiscrepancyGap()))
    );
    return new AssistantTable(
        "Settlement Reconciliation Summary",
        List.of("Category", "Count / Rate", "Amount"),
        rows
    );
  }

  private List<String> extractHighlights(
      String question, VerifiedSnapshot s, CounterpartyQueryResult counterpartyMatch, QueryFilters filters) {
    Set<String> terms = new LinkedHashSet<>();
    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()) {
      terms.add(counterpartyMatch.queryTerm());
      terms.add(counterpartyMatch.matches().get(0).getCustomerLabel());
    }
    if (filters.category() != null) {
      terms.add(filters.category());
    }
    if (filters.month() != null) {
      Month m = filters.month();
      terms.add(m.name().substring(0, 1) + m.name().substring(1, 3).toLowerCase(Locale.ENGLISH));
    }
    String q = question.toLowerCase(Locale.ROOT);
    if ((isCategoryQuestion(q) || isCoachingQuestion(q)) && !s.categoryBreakdown().isEmpty()) {
      findTopMerchantCategory(s.categoryBreakdown()).ifPresent(c -> {
        terms.add(c.category());
        terms.add(money(c.totalAmount()));
      });
    }
    if (s.cashFlow().hasSplitDirections() && (q.contains("spend") || q.contains("spent") || q.contains("sent") || q.contains("receiv"))) {
      terms.add(money(s.cashFlow().sentTotal()));
      terms.add(money(s.cashFlow().receivedTotal()));
    }
    if (q.contains("largest") || q.contains("biggest")) {
      Transaction max = s.cashFlow().largestTransaction();
      if (max != null) {
        terms.add(money(max.getAmount()));
        terms.add(max.getCustomerLabel());
      }
    }
    if (q.contains("highest") && s.smart().peakActivity() != null) {
      terms.add(money(s.smart().peakActivity().highestDayVolume()));
      terms.add(s.smart().peakActivity().highestDayDate());
    }
    if (q.contains("who") && !s.topPaid().isEmpty()) {
      terms.add(s.topPaid().get(0).name());
      terms.add(money(s.topPaid().get(0).totalAmount()));
    }
    return new ArrayList<>(terms);
  }

  private List<String> suggestFollowUps(String question, VerifiedSnapshot s, QueryFilters filters) {
    String q = question.toLowerCase(Locale.ROOT);
    List<String> suggestions = new ArrayList<>();
    if (filters.category() == null && !isCategoryQuestion(q)) {
      suggestions.add("Categorize my expenses");
    }
    if (!isCoachingQuestion(q)) {
      suggestions.add("How can I reduce spending?");
    }
    if (filters.minAmount() == null) {
      suggestions.add("Show payments above 500");
    }
    if (!q.contains("month") && !q.contains("breakdown")) {
      suggestions.add("Show monthly breakdown");
    }
    return suggestions.size() > 3 ? suggestions.subList(0, 3) : suggestions;
  }

  private String answerDeterministically(
      String question,
      VerifiedSnapshot s,
      CounterpartyQueryResult counterpartyMatch,
      QueryFilters filters,
      String lang) {
    String englishAnswer = answerDeterministicallyEn(question, s, counterpartyMatch, filters);
    if ("en".equals(lang)) {
      return englishAnswer;
    }
    return localizeDeterministic(lang, englishAnswer, question.toLowerCase(Locale.ROOT), s, counterpartyMatch, filters);
  }

  private String answerDeterministicallyEn(
      String question,
      VerifiedSnapshot s,
      CounterpartyQueryResult counterpartyMatch,
      QueryFilters filters) {
    if (s.dashboard().totalTransactions() == 0) {
      return "Your workspace has 0 transactions right now. Upload a statement PDF/CSV (or connect Razorpay if admin), then ask anything about your payments.";
    }

    String q = question.toLowerCase(Locale.ROOT);

    if (isCategoryQuestion(q)) {
      return formatCategoryAnswer(s);
    }

    if (isCoachingQuestion(q)) {
      return formatCoachingAnswer(s);
    }

    if (filters.category() != null) {
      return formatSpecificCategoryAnswer(filters.category(), s, filters);
    }

    if (q.contains("recurring") || q.contains("most frequent") || q.contains("often")) {
      return formatFrequentCounterpartiesAnswer(s);
    }

    if (filters.month() != null) {
      return answerForMonth(filters.month(), s, filters);
    }

    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()
        && !isGenericOverviewQuestion(q)) {
      return formatCounterpartyAnswer(counterpartyMatch, filters.minAmount(), filters.maxAmount());
    }

    if (hasTransactionSliceQuery(q, filters)) {
      return formatSliceAnswer(q, s, filters);
    }

    if (q.contains("spend") || q.contains("spent") || q.contains("flow")
        || (q.contains("sent") && q.contains("receiv"))
        || q.contains("income") || q.contains("balance")) {
      return formatCashFlowAnswer(s);
    }

    if (q.contains("who") || q.contains("merchant") || q.contains("person")
        || q.contains("people") || q.contains("shop")
        || (q.contains("top") && !q.contains("method") && !q.contains("reason"))) {
      return formatTopCounterpartiesAnswer(q, s);
    }

    if (q.contains("largest") || q.contains("biggest") || q.contains("average") || q.contains("avg")) {
      return formatTicketSizeAnswer(s);
    }

    if (q.contains("highest") || q.contains("best day") || q.contains("peak day") || q.contains("max")) {
      PeakActivity peak = s.smart().peakActivity();
      return String.format(
          "The highest successful transaction value was %s recorded on %s. "
              + "Your busiest day of week is %s and peak hour window is %s (%d transactions).",
          money(peak.highestDayVolume()),
          peak.highestDayDate(),
          peak.peakDayOfWeek(),
          peak.peakHourWindow(),
          peak.peakHourTransactions()
      );
    }

    if (q.contains("today")) {
      return String.format(
          "Today (%s), you recorded %s across %d successful transactions (with %d failed transactions today).",
          s.todayDate(),
          money(s.todaySuccessValue()),
          s.todaySuccessCount(),
          s.todayFailedCount()
      );
    }

    if (q.contains("breakdown") || (q.contains("month") && !q.contains("summar") && !q.contains("performance"))) {
      return formatMonthlyBreakdownAnswer(s);
    }

    if (q.contains("fail") && (q.contains("week") || q.contains("7 day") || q.contains("recent"))) {
      String topReason = s.smart().topFailureReasons().isEmpty()
          ? "none"
          : s.smart().topFailureReasons().get(0).reason();
      return String.format(
          "Over the last 7 days, %d transactions failed (successful volume: %s). "
              + "Overall across the workspace, %d transactions failed and the top failure reason is %s.",
          s.weekFailedCount(),
          money(s.weekSuccessValue()),
          s.dashboard().failedTransactions(),
          topReason
      );
    }

    if (q.contains("fail") || q.contains("issue") || q.contains("problem") || q.contains("reason")) {
      List<FailureReasonStat> reasons = s.smart().topFailureReasons();
      String topReason = reasons.isEmpty()
          ? "none"
          : reasons.get(0).reason() + " (" + reasons.get(0).count() + " txns, "
              + money(reasons.get(0).lostVolume()) + " at risk)";
      ChannelReliability worst = s.smart().channelReliability().isEmpty()
          ? null
          : s.smart().channelReliability().get(0);
      String worstChannel = worst == null
          ? "N/A"
          : worst.paymentChannel() + " (" + worst.failureRatePct() + "% failure rate)";
      return String.format(
          "%d failed transactions overall out of %d total (%.1f%% success rate). "
              + "Top failure reason is %s, and the highest-failure channel is %s.",
          s.dashboard().failedTransactions(),
          s.dashboard().totalTransactions(),
          s.dashboard().successRate(),
          topReason,
          worstChannel
      );
    }

    if (q.contains("month") || q.contains("summari") || q.contains("summary") || q.contains("performance")) {
      return buildExecutiveDigest(s);
    }

    if (q.contains("reconcil") || q.contains("settle") || q.contains("discrepanc") || q.contains("unmatched")) {
      SettlementSummary r = s.reconciliation();
      return String.format(
          "Reconciliation summary: %d of %d successful transactions are settled (%.1f%%). "
              + "Expected net settlement is %s vs %s settled; %s is pending settlement, "
              + "%d records are unmatched (%s), and %d records have discrepancies totaling %s.",
          r.settledCount(),
          r.totalSuccessfulCount(),
          r.reconciledRatePct(),
          money(r.expectedNetAmount()),
          money(r.actualSettledAmount()),
          money(r.pendingSettlementAmount()),
          r.unmatchedCount(),
          money(r.unmatchedAmount()),
          r.discrepancyCount(),
          money(r.totalDiscrepancyGap())
      );
    }

    if (q.contains("method") || q.contains("channel") || q.contains("mix")
        || q.contains("upi") || q.contains("card") || q.contains("wallet")) {
      return String.format(
          "Your leading payment method is %s (%s). UPI accounts for %.1f%% of successful volume. "
              + "Channels: %s.",
          s.insights().topPaymentMethod(),
          money(s.insights().paymentMethodTotals().getOrDefault(s.insights().topPaymentMethod(), BigDecimal.ZERO)),
          s.smart().paymentMixEconomics().upiVolumeSharePct(),
          formatChannelBreakdown(s.smart().channelReliability())
      );
    }

    if (q.contains("success rate")) {
      return String.format(
          "Overall success rate is %.1f%% (%d successful out of %d total; last 7 days: %.1f%%).",
          s.dashboard().successRate(),
          s.dashboard().successfulTransactions(),
          s.dashboard().totalTransactions(),
          s.smart().weeklyComparison().currentSuccessRate()
      );
    }

    if (q.contains("total") || q.contains("received") || q.contains("revenue")) {
      if (s.cashFlow().hasSplitDirections() && q.contains("received") && !q.contains("today")) {
        return formatCashFlowAnswer(s);
      }
      return String.format(
          "Total successful transaction value is %s across %d transactions (%s today).",
          money(s.dashboard().totalTransactionValue()),
          s.dashboard().successfulTransactions(),
          money(s.todaySuccessValue())
      );
    }

    return buildExecutiveDigest(s);
  }

  private String localizeDeterministic(
      String lang,
      String englishAnswer,
      String q,
      VerifiedSnapshot s,
      CounterpartyQueryResult counterpartyMatch,
      QueryFilters filters) {
    if (s.dashboard().totalTransactions() == 0) {
      return switch (lang) {
        case "hi" -> "आपके कार्यक्षेत्र में अभी 0 लेन-देन हैं। अपने भुगतान विश्लेषण देखने के लिए स्टेटमेंट PDF/CSV अपलोड करें।";
        case "hinglish" -> "Aapke workspace mein abhi 0 transactions hain. Apna payment breakdown dekhne ke liye statement PDF/CSV upload karein.";
        case "kn" -> "ನಿಮ್ಮ ಕಾರ್ಯಕ್ಷೇತ್ರದಲ್ಲಿ ಸದ್ಯಕ್ಕೆ 0 ವ್ಯವಹಾರಗಳಿವೆ. ಪಾವತಿ ವಿವರಗಳನ್ನು ನೋಡಲು ಸ್ಟೇಟ್‌ಮೆಂಟ್ PDF/CSV ಅಪ್‌ಲೋಡ್ ಮಾಡಿ.";
        default -> englishAnswer;
      };
    }
    if (isCategoryQuestion(q) && !s.categoryBreakdown().isEmpty()) {
      CategoryStat top = s.categoryBreakdown().get(0);
      return switch (lang) {
        case "hi" -> String.format("%d खर्च श्रेणियाँ मिलीं: सबसे बड़ी श्रेणी %s (%s, %d लेन-देन) है।",
            s.categoryBreakdown().size(), top.category(), money(top.totalAmount()), top.count());
        case "hinglish" -> String.format("%d spending categories mili: sabse badi category %s (%s, %d transactions) hai.",
            s.categoryBreakdown().size(), top.category(), money(top.totalAmount()), top.count());
        case "kn" -> String.format("%d ಖರ್ಚು ವಿಭಾಗಗಳು ಕಂಡುಬಂದಿವೆ: ಅತಿ ದೊಡ್ಡ ವಿಭಾಗ %s (%s, %d ವ್ಯವಹಾರಗಳು).",
            s.categoryBreakdown().size(), top.category(), money(top.totalAmount()), top.count());
        default -> englishAnswer;
      };
    }
    boolean specificQuery = isCoachingQuestion(q) || filters.category() != null
        || q.contains("recurring") || q.contains("most frequent") || q.contains("often")
        || filters.month() != null
        || (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty() && !isGenericOverviewQuestion(q))
        || hasTransactionSliceQuery(q, filters)
        || q.contains("who") || q.contains("merchant") || q.contains("person") || q.contains("people") || q.contains("shop")
        || q.contains("largest") || q.contains("biggest") || q.contains("average") || q.contains("avg")
        || q.contains("breakdown");
    if (!specificQuery && (q.contains("spend") || q.contains("spent") || q.contains("flow")
        || (q.contains("sent") && q.contains("receiv")) || q.contains("income") || q.contains("balance"))) {
      CashFlowSummary cf = s.cashFlow();
      if (cf.hasSplitDirections()) {
        BigDecimal net = cf.receivedTotal().subtract(cf.sentTotal());
        String netStr = (net.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "-") + money(net.abs());
        return switch (lang) {
          case "hi" -> String.format("%s से %s तक: आपने %s भेजे (%d भुगतान) और %s प्राप्त किए (%d प्राप्तियाँ), शुद्ध प्रवाह %s रहा। औसत लेन-देन %s है।",
              cf.earliestDate(), cf.latestDate(), money(cf.sentTotal()), cf.sentCount(),
              money(cf.receivedTotal()), cf.receivedCount(), netStr, money(cf.averageAmount()));
          case "hinglish" -> String.format("%s se %s tak: aapne %s bheje (%d payments) aur %s receive kiye (%d receipts), net flow %s raha. Average transaction %s hai.",
              cf.earliestDate(), cf.latestDate(), money(cf.sentTotal()), cf.sentCount(),
              money(cf.receivedTotal()), cf.receivedCount(), netStr, money(cf.averageAmount()));
          case "kn" -> String.format("%s ರಿಂದ %s ವರೆಗೆ: ನೀವು %s ಕಳುಹಿಸಿದ್ದೀರಿ (%d ಪಾವತಿಗಳು) ಮತ್ತು %s ಸ್ವೀಕರಿಸಿದ್ದೀರಿ (%d ಸ್ವೀಕೃತಿಗಳು), ನಿವ್ವಳ ಹರಿವು %s. ಸರಾಸರಿ ವ್ಯವಹಾರ %s.",
              cf.earliestDate(), cf.latestDate(), money(cf.sentTotal()), cf.sentCount(),
              money(cf.receivedTotal()), cf.receivedCount(), netStr, money(cf.averageAmount()));
          default -> englishAnswer;
        };
      }
      return switch (lang) {
        case "hi" -> String.format("%d सफल लेन-देन (%s से %s) में कुल राशि %s रही (औसत %s प्रति लेन-देन)।",
            s.dashboard().successfulTransactions(), cf.earliestDate(), cf.latestDate(),
            money(s.dashboard().totalTransactionValue()), money(cf.averageAmount()));
        case "hinglish" -> String.format("%d successful transactions (%s se %s) mein total volume %s raha (average %s per transaction).",
            s.dashboard().successfulTransactions(), cf.earliestDate(), cf.latestDate(),
            money(s.dashboard().totalTransactionValue()), money(cf.averageAmount()));
        case "kn" -> String.format("%d ಯಶಸ್ವಿ ವ್ಯವಹಾರಗಳಲ್ಲಿ (%s ರಿಂದ %s) ಒಟ್ಟು ಮೊತ್ತ %s (ಸರಾಸರಿ %s ಪ್ರತಿ ವ್ಯವಹಾರ).",
            s.dashboard().successfulTransactions(), cf.earliestDate(), cf.latestDate(),
            money(s.dashboard().totalTransactionValue()), money(cf.averageAmount()));
        default -> englishAnswer;
      };
    }
    if (!specificQuery && (q.contains("highest") || q.contains("best day") || q.contains("peak day") || q.contains("max"))) {
      PeakActivity peak = s.smart().peakActivity();
      return switch (lang) {
        case "hi" -> String.format("सबसे अधिक सफल लेन-देन मूल्य %s रहा जो %s को दर्ज हुआ। सबसे व्यस्त दिन %s और पीक समय %s (%d लेन-देन) है।",
            money(peak.highestDayVolume()), peak.highestDayDate(), peak.peakDayOfWeek(), peak.peakHourWindow(), peak.peakHourTransactions());
        case "hinglish" -> String.format("Sabse zyada successful transaction value %s tha jo %s ko record hua. Busiest day %s aur peak hour %s (%d transactions) hai.",
            money(peak.highestDayVolume()), peak.highestDayDate(), peak.peakDayOfWeek(), peak.peakHourWindow(), peak.peakHourTransactions());
        case "kn" -> String.format("ಅತಿ ಹೆಚ್ಚು ಯಶಸ್ವಿ ವ್ಯವಹಾರ ಮೌಲ್ಯ %s ಆಗಿದ್ದು %s ರಂದು ದಾಖಲಾಗಿದೆ. ಅತಿ ಹೆಚ್ಚು ವ್ಯವಹಾರದ ದಿನ %s ಮತ್ತು ಗರಿಷ್ಠ ಸಮಯ %s (%d ವ್ಯವಹಾರಗಳು).",
            money(peak.highestDayVolume()), peak.highestDayDate(), peak.peakDayOfWeek(), peak.peakHourWindow(), peak.peakHourTransactions());
        default -> englishAnswer;
      };
    }
    if (!specificQuery && q.contains("today")) {
      return switch (lang) {
        case "hi" -> String.format("आज (%s) %d सफल लेन-देन में कुल %s दर्ज हुए (आज %d विफल लेन-देन)।",
            s.todayDate(), s.todaySuccessCount(), money(s.todaySuccessValue()), s.todayFailedCount());
        case "hinglish" -> String.format("Aaj (%s) %d successful transactions mein total %s record hua (aaj %d failed transactions).",
            s.todayDate(), s.todaySuccessCount(), money(s.todaySuccessValue()), s.todayFailedCount());
        case "kn" -> String.format("ಇಂದು (%s) %d ಯಶಸ್ವಿ ವ್ಯವಹಾರಗಳಲ್ಲಿ ಒಟ್ಟು %s ದಾಖಲಾಗಿದೆ (ಇಂದು %d ವಿಫಲ ವ್ಯವಹಾರಗಳು).",
            s.todayDate(), s.todaySuccessCount(), money(s.todaySuccessValue()), s.todayFailedCount());
        default -> englishAnswer;
      };
    }
    if (!specificQuery && q.contains("fail") && (q.contains("week") || q.contains("7 day") || q.contains("recent"))) {
      String topReason = s.smart().topFailureReasons().isEmpty() ? "none" : s.smart().topFailureReasons().get(0).reason();
      return switch (lang) {
        case "hi" -> String.format("पिछले 7 दिनों में %d लेन-देन विफल रहे (सफल राशि: %s)। कुल %d लेन-देन विफल हुए और मुख्य कारण %s है।",
            s.weekFailedCount(), money(s.weekSuccessValue()), s.dashboard().failedTransactions(), topReason);
        case "hinglish" -> String.format("Pichle 7 dino mein %d transactions fail hue (successful volume: %s). Total %d transactions fail hue aur top failure reason %s hai.",
            s.weekFailedCount(), money(s.weekSuccessValue()), s.dashboard().failedTransactions(), topReason);
        case "kn" -> String.format("ಕಳೆದ 7 ದಿನಗಳಲ್ಲಿ %d ವ್ಯವಹಾರಗಳು ವಿಫಲವಾಗಿವೆ (ಯಶಸ್ವಿ ಮೊತ್ತ: %s). ಒಟ್ಟು %d ವ್ಯವಹಾರಗಳು ವಿಫಲವಾಗಿದ್ದು ಪ್ರಮುಖ ಕಾರಣ %s ಆಗಿದೆ.",
            s.weekFailedCount(), money(s.weekSuccessValue()), s.dashboard().failedTransactions(), topReason);
        default -> englishAnswer;
      };
    }
    if (!specificQuery && (q.contains("fail") || q.contains("issue") || q.contains("problem") || q.contains("reason"))) {
      String topReason = s.smart().topFailureReasons().isEmpty() ? "none" : s.smart().topFailureReasons().get(0).reason();
      return switch (lang) {
        case "hi" -> String.format("कुल %d में से %d लेन-देन विफल रहे (%.1f%% सफलता दर)। मुख्य विफलता कारण %s है।",
            s.dashboard().totalTransactions(), s.dashboard().failedTransactions(), s.dashboard().successRate(), topReason);
        case "hinglish" -> String.format("Total %d mein se %d transactions fail hue (%.1f%% success rate). Top failure reason %s hai.",
            s.dashboard().totalTransactions(), s.dashboard().failedTransactions(), s.dashboard().successRate(), topReason);
        case "kn" -> String.format("ಒಟ್ಟು %d ರಲ್ಲಿ %d ವ್ಯವಹಾರಗಳು ವಿಫಲವಾಗಿವೆ (%.1f%% ಯಶಸ್ಸಿನ ದರ). ಪ್ರಮುಖ ವಿಫಲತೆ ಕಾರಣ %s.",
            s.dashboard().totalTransactions(), s.dashboard().failedTransactions(), s.dashboard().successRate(), topReason);
        default -> englishAnswer;
      };
    }
    if (!specificQuery && (q.contains("reconcil") || q.contains("settle") || q.contains("discrepanc") || q.contains("unmatched"))) {
      SettlementSummary r = s.reconciliation();
      return switch (lang) {
        case "hi" -> String.format("निपटान सारांश: %d में से %d सफल लेन-देन निपटाए गए (%.1f%%)। अपेक्षित शुद्ध निपटान %s बनाम %s निपटाया गया; %s लंबित, %d असंगत (%s) और %d में अंतर %s है।",
            r.totalSuccessfulCount(), r.settledCount(), r.reconciledRatePct(), money(r.expectedNetAmount()),
            money(r.actualSettledAmount()), money(r.pendingSettlementAmount()), r.unmatchedCount(),
            money(r.unmatchedAmount()), r.discrepancyCount(), money(r.totalDiscrepancyGap()));
        case "hinglish" -> String.format("Reconciliation summary: %d mein se %d successful transactions settle hue (%.1f%%). Expected net %s vs %s settled; %s pending, %d unmatched (%s) aur %d discrepancies %s hain.",
            r.totalSuccessfulCount(), r.settledCount(), r.reconciledRatePct(), money(r.expectedNetAmount()),
            money(r.actualSettledAmount()), money(r.pendingSettlementAmount()), r.unmatchedCount(),
            money(r.unmatchedAmount()), r.discrepancyCount(), money(r.totalDiscrepancyGap()));
        case "kn" -> String.format("ಸೆಟಲ್‌ಮೆಂಟ್ ಸಾರಾಂಶ: %d ರಲ್ಲಿ %d ಯಶಸ್ವಿ ವ್ಯವಹಾರಗಳು ಸೆಟಲ್ ಆಗಿವೆ (%.1f%%). ನಿರೀಕ್ಷಿತ %s vs ಸೆಟಲ್ %s; %s ಬಾಕಿ, %d ಹೊಂದಾಣಿಕೆಯಾಗದ (%s) ಮತ್ತು %d ವ್ಯತ್ಯಾಸಗಳು %s.",
            r.totalSuccessfulCount(), r.settledCount(), r.reconciledRatePct(), money(r.expectedNetAmount()),
            money(r.actualSettledAmount()), money(r.pendingSettlementAmount()), r.unmatchedCount(),
            money(r.unmatchedAmount()), r.discrepancyCount(), money(r.totalDiscrepancyGap()));
        default -> englishAnswer;
      };
    }
    if (!specificQuery && q.contains("success rate")) {
      return switch (lang) {
        case "hi" -> String.format("कुल सफलता दर %.1f%% है (%d में से %d सफल लेन-देन; पिछले 7 दिन: %.1f%%)।",
            s.dashboard().successRate(), s.dashboard().totalTransactions(),
            s.dashboard().successfulTransactions(), s.smart().weeklyComparison().currentSuccessRate());
        case "hinglish" -> String.format("Overall success rate %.1f%% hai (%d mein se %d successful transactions; pichle 7 din: %.1f%%).",
            s.dashboard().successRate(), s.dashboard().totalTransactions(),
            s.dashboard().successfulTransactions(), s.smart().weeklyComparison().currentSuccessRate());
        case "kn" -> String.format("ಒಟ್ಟಾರೆ ಯಶಸ್ಸಿನ ದರ %.1f%% ಆಗಿದೆ (%d ರಲ್ಲಿ %d ಯಶಸ್ವಿ ವ್ಯವಹಾರಗಳು; ಕಳೆದ 7 ದಿನಗಳು: %.1f%%).",
            s.dashboard().successRate(), s.dashboard().totalTransactions(),
            s.dashboard().successfulTransactions(), s.smart().weeklyComparison().currentSuccessRate());
        default -> englishAnswer;
      };
    }
    if (!specificQuery && (q.contains("total") || q.contains("received") || q.contains("revenue"))) {
      return switch (lang) {
        case "hi" -> String.format("%d सफल लेन-देन का कुल मूल्य %s है (आज %s)।",
            s.dashboard().successfulTransactions(), money(s.dashboard().totalTransactionValue()), money(s.todaySuccessValue()));
        case "hinglish" -> String.format("%d successful transactions ka total value %s hai (aaj %s).",
            s.dashboard().successfulTransactions(), money(s.dashboard().totalTransactionValue()), money(s.todaySuccessValue()));
        case "kn" -> String.format("%d ಯಶಸ್ವಿ ವ್ಯವಹಾರಗಳ ಒಟ್ಟು ಮೌಲ್ಯ %s ಆಗಿದೆ (ಇಂದು %s).",
            s.dashboard().successfulTransactions(), money(s.dashboard().totalTransactionValue()), money(s.todaySuccessValue()));
        default -> englishAnswer;
      };
    }
    return switch (lang) {
      case "hi" -> "सत्यापित कार्यक्षेत्र विवरण: " + englishAnswer;
      case "hinglish" -> "Verified workspace summary: " + englishAnswer;
      case "kn" -> "ಪರಿಶೀಲಿಸಿದ ಕಾರ್ಯಕ್ಷೇತ್ರದ ವಿವರ: " + englishAnswer;
      default -> englishAnswer;
    };
  }

  private String formatCategoryAnswer(VerifiedSnapshot s) {
    if (s.categoryBreakdown().isEmpty()) {
      return "No outgoing transactions are available to categorize yet.";
    }
    CategoryStat topOverall = s.categoryBreakdown().get(0);
    String topSpendNote = findTopMerchantCategory(s.categoryBreakdown())
        .map(c -> String.format(" Among merchant spending, %s leads at %s (%d txns, top: %s).",
            c.category(), money(c.totalAmount()), c.count(), c.topExample()))
        .orElse("");
    return String.format(
        "Found %d spending categories: largest overall is %s with %s across %d transactions.%s",
        s.categoryBreakdown().size(),
        topOverall.category(),
        money(topOverall.totalAmount()),
        topOverall.count(),
        topSpendNote
    );
  }

  private String formatSpecificCategoryAnswer(String category, VerifiedSnapshot s, QueryFilters filters) {
    List<Transaction> matches = filterTransactions(s.allTransactions(), filters).stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .toList();
    if (matches.isEmpty()) {
      return String.format("No transactions matched the %s category in your workspace.", category);
    }
    BigDecimal total = matches.stream().map(t -> safe(t.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
    Transaction latest = matches.get(0);
    return String.format(
        "%s totals %s across %d transactions (latest: %s at %s on %s).",
        category, money(total), matches.size(),
        money(latest.getAmount()), latest.getCustomerLabel(), latest.getTransactionTime().toLocalDate()
    );
  }

  private String formatFrequentCounterpartiesAnswer(VerifiedSnapshot s) {
    List<CounterpartyStat> frequent = rankFrequentCounterparties(s.allTransactions(), 5);
    if (frequent.isEmpty()) {
      return "No repeat counterparties found yet.";
    }
    String top = frequent.stream()
        .map(c -> c.name() + " (" + c.count() + " txns, " + money(c.totalAmount()) + ")")
        .collect(Collectors.joining("; "));
    return "Most frequent payees: " + top + ".";
  }

  private String formatSliceAnswer(String q, VerifiedSnapshot s, QueryFilters filters) {
    List<Transaction> matches = filterTransactions(s.allTransactions(), filters).stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .toList();
    if (matches.isEmpty()) {
      return "No transactions matched those filters.";
    }

    if (q.contains("smallest") || q.contains("minimum") || q.contains("lowest")) {
      Transaction smallest = matches.stream()
          .min(Comparator.comparing(t -> safe(t.getAmount())))
          .orElse(matches.get(0));
      return String.format(
          "Your smallest successful transaction was %s with %s on %s (%s).",
          money(smallest.getAmount()), smallest.getCustomerLabel(),
          smallest.getTransactionTime().toLocalDate(), smallest.getPaymentChannel()
      );
    }

    if (q.contains("top ") && !q.contains("method") && !q.contains("reason")) {
      List<Transaction> topN = matches.stream()
          .sorted(Comparator.comparing((Transaction t) -> safe(t.getAmount())).reversed())
          .limit(filters.limit())
          .toList();
      BigDecimal sumTop = topN.stream().map(t -> safe(t.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
      Transaction largest = topN.get(0);
      return String.format(
          "Your top %d transactions total %s, led by %s (%s on %s).",
          topN.size(), money(sumTop), money(largest.getAmount()),
          largest.getCustomerLabel(), largest.getTransactionTime().toLocalDate()
      );
    }

    BigDecimal total = matches.stream().map(t -> safe(t.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal avg = total.divide(BigDecimal.valueOf(matches.size()), 2, RoundingMode.HALF_UP);
    BigDecimal sent = BigDecimal.ZERO;
    BigDecimal rec = BigDecimal.ZERO;
    for (Transaction t : matches) {
      if (isSentChannel(t)) {
        sent = sent.add(safe(t.getAmount()));
      } else if (isReceivedChannel(t)) {
        rec = rec.add(safe(t.getAmount()));
      }
    }
    if (sent.compareTo(BigDecimal.ZERO) > 0 && rec.compareTo(BigDecimal.ZERO) > 0 && filters.direction() == null) {
      return String.format(
          "%s: %d transactions totaling %s (Sent %s, Received %s; average %s).",
          buildSliceTitle(q, filters), matches.size(), money(total), money(sent), money(rec), money(avg)
      );
    }
    return String.format(
        "%s: %d transactions totaling %s (average %s per transaction).",
        buildSliceTitle(q, filters), matches.size(), money(total), money(avg)
    );
  }

  private String formatCoachingAnswer(VerifiedSnapshot s) {
    List<CategoryStat> discretionary = s.categoryBreakdown().stream()
        .filter(c -> !"P2P Transfers".equals(c.category()))
        .toList();
    if (discretionary.isEmpty()) {
      BigDecimal fees = s.smart().paymentMixEconomics().totalFeesPaid();
      if (fees.compareTo(BigDecimal.ZERO) > 0) {
        return String.format(
            "You paid %s in processing fees. Moving 35%% of non-UPI payments to zero-fee UPI would save about %s/month.",
            money(fees), money(s.smart().paymentMixEconomics().estimatedMonthlyFeeSavingsIfShift()));
      }
      return "Your outgoing payments are mostly person-to-person transfers; review your top recipients in the table to cap recurring transfers.";
    }
    BigDecimal discretionaryTotal = discretionary.stream()
        .map(CategoryStat::totalAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal targetSave = discretionaryTotal.multiply(new BigDecimal("0.20")).setScale(2, RoundingMode.HALF_UP);
    CategoryStat top = discretionary.get(0);
    return String.format(
        "Your merchant & discretionary spending totals %s, led by %s (%s across %d txns, top: %s). "
            + "Cutting %s and similar discretionary orders by 20%% frees up %s—focus on frequent small purchases.",
        money(discretionaryTotal),
        top.category(),
        money(top.totalAmount()),
        top.count(),
        top.topExample(),
        top.category(),
        money(targetSave)
    );
  }

  private String formatCashFlowAnswer(VerifiedSnapshot s) {
    CashFlowSummary cf = s.cashFlow();
    if (!cf.hasSplitDirections()) {
      return String.format(
          "Total volume across %d successful transactions (%s to %s) is %s (average %s per transaction).",
          s.dashboard().successfulTransactions(),
          cf.earliestDate(),
          cf.latestDate(),
          money(s.dashboard().totalTransactionValue()),
          money(cf.averageAmount())
      );
    }
    BigDecimal net = cf.receivedTotal().subtract(cf.sentTotal());
    String netSign = net.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "-";
    return String.format(
        "From %s to %s: you sent %s (%d payments) and received %s (%d receipts) "
            + "for a net flow of %s%s. Average transaction is %s.",
        cf.earliestDate(),
        cf.latestDate(),
        money(cf.sentTotal()),
        cf.sentCount(),
        money(cf.receivedTotal()),
        cf.receivedCount(),
        netSign,
        money(net.abs()),
        money(cf.averageAmount())
    );
  }

  private String formatTopCounterpartiesAnswer(String q, VerifiedSnapshot s) {
    boolean askSenders = q.contains("received") || q.contains("sent me") || q.contains("from");
    List<CounterpartyStat> targetList = askSenders && !s.topReceived().isEmpty()
        ? s.topReceived()
        : (s.topPaid().isEmpty() ? s.topReceived() : s.topPaid());

    if (targetList.isEmpty()) {
      return "No counterparty breakdown is available yet.";
    }

    String label = askSenders && !s.topReceived().isEmpty()
        ? "Top senders (Received from)"
        : (s.cashFlow().hasSplitDirections() ? "Top recipients (Paid to)" : "Top counterparties");
    String joined = targetList.stream()
        .limit(5)
        .map(c -> c.name() + " (" + money(c.totalAmount()) + " across " + c.count() + " txns)")
        .collect(Collectors.joining("; "));
    return label + ": " + joined + ".";
  }

  private String formatTicketSizeAnswer(VerifiedSnapshot s) {
    CashFlowSummary cf = s.cashFlow();
    if (cf.largestTransaction() == null) {
      return "No transactions recorded yet.";
    }
    Transaction maxTx = cf.largestTransaction();
    return String.format(
        "Your largest transaction was %s with %s on %s (%s). Across %d successful transactions, the average amount is %s.",
        money(maxTx.getAmount()),
        maxTx.getCustomerLabel(),
        maxTx.getTransactionTime().toLocalDate(),
        maxTx.getPaymentChannel(),
        s.dashboard().successfulTransactions(),
        money(cf.averageAmount())
    );
  }

  private String answerForMonth(Month month, VerifiedSnapshot s, QueryFilters filters) {
    List<Transaction> matches = filterTransactions(s.allTransactions(), filters).stream()
        .filter(this::isReportedTransfer)
        .toList();
    if (matches.isEmpty()) {
      return String.format("No matching transactions found for %s.", month.name());
    }
    if (filters.minAmount() != null || filters.maxAmount() != null) {
      BigDecimal sum = matches.stream().map(t -> safe(t.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
      return String.format("%s matching transactions: %s across %d payments.", month.name(), money(sum), matches.size());
    }
    List<Map.Entry<YearMonth, MonthlyTotals>> matching = s.monthlyBreakdown().entrySet().stream()
        .filter(e -> e.getKey().getMonth() == month)
        .toList();
    return matching.stream()
        .map(e -> {
          MonthlyTotals t = e.getValue();
          if (s.cashFlow().hasSplitDirections()) {
            return String.format("%s: %d txns — Sent %s (%d txns), Received %s (%d txns)",
                e.getKey().format(MONTH_LABEL_FMT),
                t.totalCount(),
                money(t.sentTotal()), t.sentCount(),
                money(t.receivedTotal()), t.receivedCount());
          }
          return String.format("%s: %s across %d transactions",
              e.getKey().format(MONTH_LABEL_FMT), money(t.totalAmount()), t.totalCount());
        })
        .collect(Collectors.joining(" · "));
  }

  private String formatMonthlyBreakdownAnswer(VerifiedSnapshot s) {
    if (s.monthlyBreakdown().isEmpty()) {
      return "No monthly history is available yet.";
    }
    String lines = s.monthlyBreakdown().entrySet().stream()
        .map(e -> {
          MonthlyTotals t = e.getValue();
          if (s.cashFlow().hasSplitDirections()) {
            return String.format("%s (Sent %s, Received %s · %d txns)",
                e.getKey().format(MONTH_LABEL_FMT),
                money(t.sentTotal()), money(t.receivedTotal()), t.totalCount());
          }
          return String.format("%s (%s · %d txns)",
              e.getKey().format(MONTH_LABEL_FMT), money(t.totalAmount()), t.totalCount());
        })
        .collect(Collectors.joining("; "));
    return "Monthly breakdown: " + lines + ".";
  }

  private String formatCounterpartyAnswer(
      CounterpartyQueryResult match, BigDecimal minThreshold, BigDecimal maxThreshold) {
    List<Transaction> rows = match.matches();
    BigDecimal sentTotal = BigDecimal.ZERO;
    BigDecimal receivedTotal = BigDecimal.ZERO;
    long sentCount = 0;
    long receivedCount = 0;
    for (Transaction t : rows) {
      if (!isReportedTransfer(t)) {
        continue;
      }
      if (isSentChannel(t)) {
        sentTotal = sentTotal.add(safe(t.getAmount()));
        sentCount++;
      } else if (isReceivedChannel(t)) {
        receivedTotal = receivedTotal.add(safe(t.getAmount()));
        receivedCount++;
      } else {
        sentTotal = sentTotal.add(safe(t.getAmount()));
        sentCount++;
      }
    }
    Transaction latest = rows.get(0);
    String note = minThreshold != null ? " (>= " + money(minThreshold) + ")" : "";
    if (maxThreshold != null) {
      note += " (<= " + money(maxThreshold) + ")";
    }
    if (sentCount > 0 && receivedCount > 0) {
      return String.format(
          "For \"%s\"%s (%d matching transactions): paid %s (%d txns) and received %s (%d txns). Most recent: %s on %s.",
          match.queryTerm(), note, rows.size(),
          money(sentTotal), sentCount,
          money(receivedTotal), receivedCount,
          money(latest.getAmount()), latest.getTransactionTime().toLocalDate()
      );
    }
    if (receivedCount > 0) {
      return String.format(
          "Received %s across %d transactions matching \"%s\"%s (most recent: %s from %s on %s).",
          money(receivedTotal), receivedCount, match.queryTerm(), note,
          money(latest.getAmount()), latest.getCustomerLabel(), latest.getTransactionTime().toLocalDate()
      );
    }
    return String.format(
        "Paid %s across %d transactions matching \"%s\"%s (most recent: %s to %s on %s).",
        money(sentTotal), sentCount, match.queryTerm(), note,
        money(latest.getAmount()), latest.getCustomerLabel(), latest.getTransactionTime().toLocalDate()
    );
  }

  private List<Transaction> filterTransactions(List<Transaction> all, QueryFilters f) {
    LocalDate today = LocalDate.now();
    return all.stream()
        .filter(t -> f.minAmount() == null || safe(t.getAmount()).compareTo(f.minAmount()) >= 0)
        .filter(t -> f.maxAmount() == null || safe(t.getAmount()).compareTo(f.maxAmount()) <= 0)
        .filter(t -> f.month() == null || t.getTransactionTime().getMonth() == f.month())
        .filter(t -> {
          if (f.yesterdayOnly()) {
            return t.getTransactionTime().toLocalDate().equals(today.minusDays(1));
          }
          if (f.daysWindow() != null) {
            return !t.getTransactionTime().toLocalDate().isBefore(today.minusDays(f.daysWindow() - 1L));
          }
          return true;
        })
        .filter(t -> {
          if ("SENT".equals(f.direction())) {
            return !isReceivedChannel(t);
          }
          if ("RECEIVED".equals(f.direction())) {
            return isReceivedChannel(t);
          }
          return true;
        })
        .filter(t -> f.category() == null || (!isReceivedChannel(t) && f.category().equals(classifyCategory(t))))
        .toList();
  }

  private CounterpartyQueryResult findMatchingCounterparties(
      String question, List<Transaction> all, QueryFilters filters) {
    if (all.isEmpty()) {
      return null;
    }
    String cleaned = question.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s@._-]", " ");
    List<String> keywords = new ArrayList<>();
    for (String token : cleaned.split("\\s+")) {
      if (token.length() >= 3 && !STOP_WORDS.contains(token) && !token.matches("\\d+")) {
        keywords.add(token);
      }
    }
    if (keywords.isEmpty()) {
      return null;
    }

    for (String kw : keywords) {
      List<Transaction> matched = all.stream()
          .filter(t -> t.getCustomerLabel() != null
              && t.getCustomerLabel().toLowerCase(Locale.ROOT).contains(kw))
          .filter(t -> filters.minAmount() == null || safe(t.getAmount()).compareTo(filters.minAmount()) >= 0)
          .filter(t -> filters.maxAmount() == null || safe(t.getAmount()).compareTo(filters.maxAmount()) <= 0)
          .filter(t -> filters.month() == null || t.getTransactionTime().getMonth() == filters.month())
          .toList();
      if (!matched.isEmpty()) {
        return new CounterpartyQueryResult(kw, matched);
      }
    }
    return null;
  }

  private List<CategoryStat> buildCategoryBreakdown(List<Transaction> all) {
    List<Transaction> outgoing = all.stream()
        .filter(this::isReportedTransfer)
        .filter(t -> !isReceivedChannel(t))
        .toList();

    Map<String, List<Transaction>> byCat = outgoing.stream()
        .collect(Collectors.groupingBy(this::classifyCategory));

    return byCat.entrySet().stream()
        .map(e -> {
          BigDecimal sum = e.getValue().stream().map(t -> safe(t.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
          String topName = e.getValue().stream()
              .collect(Collectors.groupingBy(
                  t -> t.getCustomerLabel() == null ? "Unknown" : t.getCustomerLabel(),
                  Collectors.reducing(BigDecimal.ZERO, t -> safe(t.getAmount()), BigDecimal::add)))
              .entrySet().stream()
              .max(Map.Entry.comparingByValue())
              .map(Map.Entry::getKey)
              .orElse("N/A");
          return new CategoryStat(e.getKey(), sum, e.getValue().size(), topName);
        })
        .sorted(Comparator.comparing(CategoryStat::totalAmount).reversed())
        .toList();
  }

  private Optional<CategoryStat> findTopMerchantCategory(List<CategoryStat> stats) {
    return stats.stream()
        .filter(c -> !"P2P Transfers".equals(c.category()))
        .findFirst();
  }

  private String detectCategoryFilter(String q) {
    if (q.contains("food") || q.contains("dining") || q.contains("eat") || q.contains("cafe") || q.contains("pizza")) {
      return "Food & Dining";
    }
    if (q.contains("grocer") || q.contains("shopping") || q.contains("store") || q.contains("ecommerce")) {
      return "Groceries & Shopping";
    }
    if (q.contains("travel") || q.contains("commute") || q.contains("cab") || q.contains("metro") || q.contains("fuel")) {
      return "Travel & Commute";
    }
    if (q.contains("entertain") || q.contains("movie") || q.contains("cinema")) {
      return "Entertainment";
    }
    if (q.contains("health") || q.contains("hospital") || q.contains("pharma") || q.contains("medical")) {
      return "Health & Pharmacy";
    }
    if (q.contains("bill") || q.contains("subscription") || q.contains("recharge")) {
      return "Bills & Subscriptions";
    }
    if (q.contains("p2p") || q.contains("transfer")) {
      return "P2P Transfers";
    }
    return null;
  }

  private String classifyCategory(Transaction t) {
    return classifyCategoryLabel(t == null ? null : t.getCustomerLabel());
  }

  private String classifyCategoryLabel(String rawLabel) {
    String label = (rawLabel == null ? "" : rawLabel).toLowerCase(Locale.ROOT);
    if (label.contains("dominos") || label.contains("pizza") || label.contains("cafe")
        || label.contains("restaurant") || label.contains("zomato") || label.contains("swiggy")
        || label.contains("mcdonald") || label.contains("mc donald") || label.contains("kfc")
        || label.contains("popeyes") || label.contains("jubilant") || label.contains("delicacy")
        || label.contains("mess") || label.contains("bakery") || label.contains("chips")
        || label.contains("tasty") || label.contains("condiments") || label.contains("food")
        || label.contains("shack")) {
      return "Food & Dining";
    }
    if (label.contains("zepto") || label.contains("blinkit") || label.contains("instamart")
        || label.contains("amazon") || label.contains("flipkart") || label.contains("ekart")
        || label.contains("meesho") || label.contains("fashnear") || label.contains("myntra")
        || label.contains("provision") || label.contains("departmental") || label.contains("store")
        || label.contains("mart") || label.contains("fruits")) {
      return "Groceries & Shopping";
    }
    if (label.contains("bmtc") || label.contains("bmrcl") || label.contains("metro")
        || label.contains("uber") || label.contains("ola") || label.contains("rapido")
        || label.contains("irctc") || label.contains("puncher") || label.contains("fuel")) {
      return "Travel & Commute";
    }
    if (label.contains("inox") || label.contains("pvr") || label.contains("movie")
        || label.contains("orbgen") || label.contains("cinema")) {
      return "Entertainment";
    }
    if (label.contains("hospital") || label.contains("pharma") || label.contains("medical")
        || label.contains("healthcare") || label.contains("clinic")) {
      return "Health & Pharmacy";
    }
    if (label.contains("apple media") || label.contains("ctrlx") || label.contains("technologies")
        || label.contains("jio") || label.contains("airtel") || label.contains("recharge")) {
      return "Bills & Subscriptions";
    }
    return "P2P Transfers";
  }

  private boolean isCategoryQuestion(String q) {
    return q.contains("categor") || q.contains("where is my money") || q.contains("spending type");
  }

  private boolean isCoachingQuestion(String q) {
    return q.contains("advice") || q.contains("save money") || q.contains("saving")
        || q.contains("budget") || q.contains("reduce") || q.contains("coach") || q.contains("tips");
  }

  private boolean isGenericOverviewQuestion(String q) {
    return q.contains("highest") || q.contains("month") || q.contains("summari")
        || q.contains("reconcil") || q.contains("discrepanc") || q.contains("success rate")
        || q.contains("channel") || q.contains("method") || q.contains("fail")
        || q.contains("recurring") || q.contains("frequent")
        || isCategoryQuestion(q) || isCoachingQuestion(q);
  }

  private Month detectMentionedMonth(String q) {
    if (q.contains("january") || q.matches(".*\\bjan\\b.*")) return Month.JANUARY;
    if (q.contains("february") || q.matches(".*\\bfeb\\b.*")) return Month.FEBRUARY;
    if (q.contains("march") || q.matches(".*\\bmar\\b.*")) return Month.MARCH;
    if (q.contains("april") || q.matches(".*\\bapr\\b.*")) return Month.APRIL;
    if (q.matches(".*\\bmay\\b.*")) return Month.MAY;
    if (q.contains("june") || q.matches(".*\\bjun\\b.*")) return Month.JUNE;
    if (q.contains("july") || q.matches(".*\\bjul\\b.*")) return Month.JULY;
    if (q.contains("august") || q.matches(".*\\baug\\b.*")) return Month.AUGUST;
    if (q.contains("september") || q.matches(".*\\bsep(t)?\\b.*")) return Month.SEPTEMBER;
    if (q.contains("october") || q.matches(".*\\boct\\b.*")) return Month.OCTOBER;
    if (q.contains("november") || q.matches(".*\\bnov\\b.*")) return Month.NOVEMBER;
    if (q.contains("december") || q.matches(".*\\bdec\\b.*")) return Month.DECEMBER;
    return null;
  }

  private CashFlowSummary buildCashFlowSummary(List<Transaction> all) {
    List<Transaction> successful = all.stream()
        .filter(this::isReportedTransfer)
        .toList();
    if (successful.isEmpty()) {
      return new CashFlowSummary(false, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, null, "N/A", "N/A");
    }

    BigDecimal sentTotal = BigDecimal.ZERO;
    BigDecimal receivedTotal = BigDecimal.ZERO;
    long sentCount = 0;
    long receivedCount = 0;
    boolean hasSplit = false;
    Transaction largest = successful.get(0);
    BigDecimal sum = BigDecimal.ZERO;

    LocalDate minDate = successful.get(0).getTransactionTime().toLocalDate();
    LocalDate maxDate = minDate;

    for (Transaction t : successful) {
      BigDecimal amt = safe(t.getAmount());
      sum = sum.add(amt);
      if (amt.compareTo(safe(largest.getAmount())) > 0) {
        largest = t;
      }
      LocalDate d = t.getTransactionTime().toLocalDate();
      if (d.isBefore(minDate)) minDate = d;
      if (d.isAfter(maxDate)) maxDate = d;

      if (isSentChannel(t)) {
        hasSplit = true;
        sentTotal = sentTotal.add(amt);
        sentCount++;
      } else if (isReceivedChannel(t)) {
        hasSplit = true;
        receivedTotal = receivedTotal.add(amt);
        receivedCount++;
      }
    }

    BigDecimal avg = sum.divide(BigDecimal.valueOf(successful.size()), 2, RoundingMode.HALF_UP);
    return new CashFlowSummary(
        hasSplit, sentTotal, sentCount, receivedTotal, receivedCount,
        avg, largest, minDate.toString(), maxDate.toString());
  }

  private List<CounterpartyStat> rankCounterparties(List<Transaction> all, boolean receivedOnly, int limit) {
    Map<String, List<Transaction>> grouped = all.stream()
        .filter(this::isReportedTransfer)
        .filter(t -> receivedOnly ? isReceivedChannel(t) : !isReceivedChannel(t))
        .collect(Collectors.groupingBy(
            t -> t.getCustomerLabel() == null ? "Unknown" : t.getCustomerLabel().trim()));

    return grouped.entrySet().stream()
        .map(e -> new CounterpartyStat(
            e.getKey(),
            e.getValue().stream().map(t -> safe(t.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add),
            e.getValue().size()
        ))
        .sorted(Comparator.comparing(CounterpartyStat::totalAmount).reversed())
        .limit(limit)
        .toList();
  }

  private List<CounterpartyStat> rankFrequentCounterparties(List<Transaction> all, int limit) {
    Map<String, List<Transaction>> grouped = all.stream()
        .filter(this::isReportedTransfer)
        .collect(Collectors.groupingBy(
            t -> t.getCustomerLabel() == null ? "Unknown" : t.getCustomerLabel().trim()));

    return grouped.entrySet().stream()
        .map(e -> new CounterpartyStat(
            e.getKey(),
            e.getValue().stream().map(t -> safe(t.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add),
            e.getValue().size()
        ))
        .sorted(Comparator.comparingLong(CounterpartyStat::count).reversed()
            .thenComparing(CounterpartyStat::totalAmount, Comparator.reverseOrder()))
        .limit(limit)
        .toList();
  }

  private Map<YearMonth, MonthlyTotals> buildMonthlyBreakdown(List<Transaction> all) {
    Map<YearMonth, List<Transaction>> byMonth = all.stream()
        .filter(this::isReportedTransfer)
        .collect(Collectors.groupingBy(
            t -> YearMonth.from(t.getTransactionTime()),
            TreeMap::new,
            Collectors.toList()
        ));

    Map<YearMonth, MonthlyTotals> result = new LinkedHashMap<>();
    for (Map.Entry<YearMonth, List<Transaction>> entry : byMonth.entrySet()) {
      BigDecimal total = BigDecimal.ZERO;
      BigDecimal sent = BigDecimal.ZERO;
      BigDecimal rec = BigDecimal.ZERO;
      long sentC = 0;
      long recC = 0;
      for (Transaction t : entry.getValue()) {
        BigDecimal amt = safe(t.getAmount());
        total = total.add(amt);
        if (isSentChannel(t)) {
          sent = sent.add(amt);
          sentC++;
        } else if (isReceivedChannel(t)) {
          rec = rec.add(amt);
          recC++;
        }
      }
      result.put(entry.getKey(), new MonthlyTotals(total, entry.getValue().size(), sent, sentC, rec, recC));
    }
    return result;
  }

  // A statement can describe a transfer without confirming gateway or settlement status.
  private boolean isReportedTransfer(Transaction t) {
    return STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()) ||
        ("UNKNOWN".equalsIgnoreCase(t.getStatus()) && (isSentChannel(t) || isReceivedChannel(t)));
  }

  private boolean isSentChannel(Transaction t) {
    return t.getPaymentChannel() != null && t.getPaymentChannel().toUpperCase(Locale.ROOT).endsWith("_SENT");
  }

  private boolean isReceivedChannel(Transaction t) {
    return t.getPaymentChannel() != null && t.getPaymentChannel().toUpperCase(Locale.ROOT).endsWith("_RECEIVED");
  }

  private String directionLabel(Transaction t) {
    if (isSentChannel(t)) {
      return "Sent (" + t.getPaymentChannel() + ")";
    }
    if (isReceivedChannel(t)) {
      return "Received (" + t.getPaymentChannel() + ")";
    }
    return t.getPaymentChannel() != null && !t.getPaymentChannel().isBlank()
        ? t.getPaymentChannel()
        : t.getPaymentMethod();
  }

  private List<String> selectRelevantFacts(
      String question, VerifiedSnapshot s, CounterpartyQueryResult counterpartyMatch, QueryFilters filters) {
    List<String> facts = new ArrayList<>();
    String q = question.toLowerCase(Locale.ROOT);

    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()) {
      BigDecimal sum = counterpartyMatch.matches().stream()
          .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
          .map(t -> safe(t.getAmount()))
          .reduce(BigDecimal.ZERO, BigDecimal::add);
      facts.add("Matched '" + counterpartyMatch.queryTerm() + "': "
          + counterpartyMatch.matches().size() + " txns (" + money(sum) + ")");
    }
    if (filters.category() != null) {
      facts.add("Category: " + filters.category());
    }
    if ((isCategoryQuestion(q) || isCoachingQuestion(q)) && !s.categoryBreakdown().isEmpty()) {
      findTopMerchantCategory(s.categoryBreakdown()).ifPresent(c ->
          facts.add("Top spend category: " + c.category() + " (" + money(c.totalAmount()) + ")"));
    }
    if (s.cashFlow().hasSplitDirections()
        && (q.contains("spend") || q.contains("spent") || q.contains("sent") || q.contains("receiv"))) {
      facts.add("Sent: " + money(s.cashFlow().sentTotal()) + " (" + s.cashFlow().sentCount() + " txns)");
      facts.add("Received: " + money(s.cashFlow().receivedTotal()) + " (" + s.cashFlow().receivedCount() + " txns)");
    }
    if (q.contains("today")) {
      facts.add("Today (" + s.todayDate() + "): " + money(s.todaySuccessValue())
          + " (" + s.todaySuccessCount() + " txns)");
    }
    if (q.contains("highest") || q.contains("best") || q.contains("peak")) {
      PeakActivity p = s.smart().peakActivity();
      facts.add("Highest day: " + p.highestDayDate() + " = " + money(p.highestDayVolume()));
    }
    if (q.contains("fail")) {
      facts.add("7-day failed txns: " + s.weekFailedCount()
          + " · Total failed: " + s.dashboard().failedTransactions());
    }
    if (q.contains("reconcil") || q.contains("settle") || q.contains("discrepanc")) {
      facts.add("Discrepancies: " + s.reconciliation().discrepancyCount()
          + " (" + money(s.reconciliation().totalDiscrepancyGap()) + " gap)");
      facts.add("Unmatched: " + s.reconciliation().unmatchedCount()
          + " (" + money(s.reconciliation().unmatchedAmount()) + ")");
    }
    if (facts.isEmpty()) {
      facts.add("Total volume: " + money(s.dashboard().totalTransactionValue()));
      facts.add("Transactions: " + s.dashboard().totalTransactions());
      facts.add("Success rate: " + s.dashboard().successRate() + "%");
    }
    return facts;
  }

  private String serializeContext(VerifiedSnapshot s, CounterpartyQueryResult counterpartyMatch) {
    PiiRedactor redactor = new PiiRedactor();
    Map<String, Object> ctx = new LinkedHashMap<>();
    ctx.put("todayDate", s.todayDate());
    ctx.put("todaySuccessfulValue", s.todaySuccessValue());
    ctx.put("todaySuccessfulCount", s.todaySuccessCount());
    ctx.put("todayFailedCount", s.todayFailedCount());
    ctx.put("last7DaysSuccessfulValue", s.weekSuccessValue());
    ctx.put("last7DaysFailedCount", s.weekFailedCount());
    ctx.put("dashboard", s.dashboard());
    ctx.put("insights", s.insights());
    ctx.put("cashFlowSummary", Map.of(
        "hasSentReceivedSplit", s.cashFlow().hasSplitDirections(),
        "sentTotal", s.cashFlow().sentTotal(),
        "sentCount", s.cashFlow().sentCount(),
        "receivedTotal", s.cashFlow().receivedTotal(),
        "receivedCount", s.cashFlow().receivedCount(),
        "averageAmount", s.cashFlow().averageAmount(),
        "dateRange", s.cashFlow().earliestDate() + " to " + s.cashFlow().latestDate()
    ));
    ctx.put("categoryBreakdown", s.categoryBreakdown().stream()
        .map(c -> new CategoryStat(
            c.category(), c.totalAmount(), c.count(), redactor.redactLabel(c.topExample())))
        .toList());
    ctx.put("topRecipients", s.topPaid().stream()
        .map(c -> new CounterpartyStat(redactor.redactLabel(c.name()), c.totalAmount(), c.count()))
        .toList());
    ctx.put("topSenders", s.topReceived().stream()
        .map(c -> new CounterpartyStat(redactor.redactLabel(c.name()), c.totalAmount(), c.count()))
        .toList());
    ctx.put("monthlyBreakdown", s.monthlyBreakdown());
    ctx.put("recentTransactions", s.allTransactions().stream().limit(25)
        .map(t -> t.getTransactionTime().toLocalDate() + " | " + redactCounterparty(t, redactor)
            + " | " + classifyCategory(t) + " | " + directionLabel(t)
            + " | " + money(t.getAmount()) + " | " + t.getStatus())
        .toList());
    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()) {
      ctx.put("matchedCounterparty", Map.of(
          "keyword", redactor.redactKeyword(counterpartyMatch.queryTerm(), counterpartyMatch.matches()),
          "count", counterpartyMatch.matches().size(),
          "recent", counterpartyMatch.matches().stream().limit(10)
              .map(t -> t.getTransactionTime().toLocalDate() + " | " + redactCounterparty(t, redactor)
                  + " | " + money(t.getAmount()) + " | " + t.getPaymentChannel())
              .toList()
      ));
    }
    ctx.put("weeklyComparison", s.smart().weeklyComparison());
    ctx.put("monthlyComparison", s.smart().monthlyComparison());
    ctx.put("peakActivity", s.smart().peakActivity());
    ctx.put("paymentMixEconomics", s.smart().paymentMixEconomics());
    ctx.put("topFailureReasons", s.smart().topFailureReasons());
    ctx.put("reconciliationSummary", s.reconciliation());

    try {
      return objectMapper.writeValueAsString(ctx);
    } catch (JsonProcessingException ex) {
      return ctx.toString();
    }
  }

  private String redactCounterparty(Transaction t, PiiRedactor redactor) {
    return t == null ? "Unknown" : redactor.redactLabel(t.getCustomerLabel());
  }

  private String normalizeLang(String lang) {
    if (lang == null || lang.isBlank()) {
      return "en";
    }
    return switch (lang.trim().toLowerCase(Locale.ROOT)) {
      case "hi", "hindi" -> "hi";
      case "hinglish", "hi-en", "hi_en" -> "hinglish";
      case "kn", "kannada" -> "kn";
      default -> "en";
    };
  }

  private String buildSystemPrompt(String lang) {
    String extra = switch (lang) {
      case "hi" ->
          "\nRespond in natural, clear Hindi (Devanagari script) using ONLY exact backend JSON facts and ₹ symbols for amounts.";
      case "hinglish" ->
          "\nRespond in natural Hinglish (conversational Hindi in Roman/Latin script mixed with clear English financial terms) using ONLY exact backend JSON facts and ₹ symbols for amounts.";
      case "kn" ->
          "\nRespond in natural, clear Kannada (ಕನ್ನಡ script) using ONLY exact backend JSON facts and ₹ symbols for amounts.";
      default -> "";
    };
    return SYSTEM_PROMPT + extra;
  }

  private final class PiiRedactor {
    private final Map<String, String> contactAliases = new LinkedHashMap<>();

    String redactLabel(String rawLabel) {
      if (rawLabel == null || rawLabel.isBlank()) {
        return "Unknown";
      }
      String trimmed = rawLabel.trim();
      String category = classifyCategoryLabel(trimmed);
      boolean hasSensitiveId = EMAIL_OR_VPA_PATTERN.matcher(trimmed).find()
          || PHONE_PATTERN.matcher(trimmed).find();
      if ("P2P Transfers".equals(category) || hasSensitiveId && isPureSensitiveLabel(trimmed)) {
        return contactAliases.computeIfAbsent(
            trimmed.toLowerCase(Locale.ROOT),
            ignored -> "Contact-" + (contactAliases.size() + 1));
      }
      if (hasSensitiveId) {
        String scrubbed = EMAIL_OR_VPA_PATTERN.matcher(trimmed).replaceAll("[REDACTED_ID]");
        return PHONE_PATTERN.matcher(scrubbed).replaceAll("[REDACTED_PHONE]").trim();
      }
      return trimmed;
    }

    String redactKeyword(String keyword, List<Transaction> matches) {
      if (keyword == null || keyword.isBlank()) {
        return "";
      }
      boolean allP2p = matches != null && !matches.isEmpty()
          && matches.stream().allMatch(t -> "P2P Transfers".equals(classifyCategory(t)));
      if (allP2p && matches.size() > 0) {
        return redactLabel(matches.get(0).getCustomerLabel());
      }
      if (EMAIL_OR_VPA_PATTERN.matcher(keyword).find() || PHONE_PATTERN.matcher(keyword).find()) {
        return "[REDACTED_QUERY]";
      }
      return keyword;
    }

    private boolean isPureSensitiveLabel(String trimmed) {
      String withoutPii = EMAIL_OR_VPA_PATTERN.matcher(trimmed).replaceAll("");
      withoutPii = PHONE_PATTERN.matcher(withoutPii).replaceAll("").replaceAll("[^A-Za-z]", "");
      return withoutPii.isEmpty();
    }
  }

  private String formatChannelBreakdown(List<ChannelReliability> channels) {
    if (channels == null || channels.isEmpty()) {
      return "No channels recorded";
    }
    return channels.stream()
        .limit(5)
        .map(c -> c.paymentChannel() + " " + money(c.successfulVolume()) + " (" + c.totalCount() + " txns)")
        .collect(Collectors.joining(", "));
  }

  private String normalizeMerchant(String merchantId) {
    return (merchantId == null || merchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : merchantId.trim();
  }

  private BigDecimal safe(BigDecimal value) {
    return value == null ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP) : value;
  }

  private String money(BigDecimal amount) {
    return "₹" + safe(amount).setScale(2, RoundingMode.HALF_UP);
  }

  private record QueryFilters(
      BigDecimal minAmount,
      BigDecimal maxAmount,
      Month month,
      Integer daysWindow,
      boolean yesterdayOnly,
      String direction,
      String category,
      int limit) {
  }

  private record CounterpartyStat(String name, BigDecimal totalAmount, long count) {
  }

  private record CategoryStat(String category, BigDecimal totalAmount, long count, String topExample) {
  }

  private record CounterpartyQueryResult(String queryTerm, List<Transaction> matches) {
  }

  private record MonthlyTotals(
      BigDecimal totalAmount, long totalCount,
      BigDecimal sentTotal, long sentCount,
      BigDecimal receivedTotal, long receivedCount) {
  }

  private record CashFlowSummary(
      boolean hasSplitDirections,
      BigDecimal sentTotal,
      long sentCount,
      BigDecimal receivedTotal,
      long receivedCount,
      BigDecimal averageAmount,
      Transaction largestTransaction,
      String earliestDate,
      String latestDate) {
  }

  private record VerifiedSnapshot(
      String todayDate,
      BigDecimal todaySuccessValue,
      long todaySuccessCount,
      long todayFailedCount,
      BigDecimal weekSuccessValue,
      long weekFailedCount,
      DashboardResponse dashboard,
      InsightsResponse insights,
      SmartAnalyticsResponse smart,
      SettlementSummary reconciliation,
      List<Transaction> allTransactions,
      CashFlowSummary cashFlow,
      List<CounterpartyStat> topPaid,
      List<CounterpartyStat> topReceived,
      Map<YearMonth, MonthlyTotals> monthlyBreakdown,
      List<CategoryStat> categoryBreakdown
  ) {
  }
}
