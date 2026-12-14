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
import org.springframework.stereotype.Service;

/**
 * Trained Financial AI Brain grounded on verified database queries, featuring automatic merchant/UPI
 * expense categorization, financial coaching, multi-turn conversation memory, highlighted insights,
 * and structured tabular breakdowns (backed by Gemini/Groq/OpenAI when configured, or local trained engine).
 */
@Service
public class AssistantService {

  private static final String STATUS_SUCCESS = "SUCCESS";
  private static final String STATUS_FAILED = "FAILED";
  private static final String MODE_DETERMINISTIC = "DETERMINISTIC_VERIFIED";
  private static final String MODE_LLM_GROUNDED = "LLM_GROUNDED";
  private static final String DISCLAIMER =
      "All financial figures come strictly from backend database queries for your active workspace.";
  private static final DateTimeFormatter MONTH_LABEL_FMT = DateTimeFormatter.ofPattern("MMM yyyy");
  private static final DateTimeFormatter TX_TIME_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a");
  private static final Pattern AMOUNT_THRESHOLD_PATTERN = Pattern.compile(
      "(?:above|over|greater than|more than|>=|>)\\s*(?:₹|rs\\.?|inr)?\\s*([0-9]+(?:\\.[0-9]+)?)",
      Pattern.CASE_INSENSITIVE
  );

  private static final Set<String> STOP_WORDS = Set.of(
      "how", "much", "did", "do", "does", "was", "were", "is", "are", "the", "a", "an",
      "i", "my", "me", "we", "our", "you", "your", "to", "from", "with", "for", "on",
      "in", "at", "of", "by", "and", "or", "pay", "paid", "spend", "spent", "send", "sent",
      "receive", "received", "transaction", "transactions", "txns", "txn", "payment",
      "payments", "money", "amount", "total", "show", "give", "tell", "list", "all",
      "what", "which", "who", "when", "about", "find", "check", "history", "between",
      "table", "categor", "category", "categories", "expense", "expenses", "advice", "save",
      "saving", "budget", "above", "over", "under", "only", "those", "them", "that"
  );

  private static final String SYSTEM_PROMPT = """
      You are the Trained Financial Intelligence Brain for Paytm Merchant Intelligence.
      Users connect either Google Pay / Paytm / Bank PDF statements or Razorpay merchant payouts.
      You combine exact SQL-verified metrics, spending categorization, cash-flow reasoning, and practical coaching.

      FEW-SHOT TRAINING EXAMPLES:
      User: "Where is my money going?" / "Categorize my expenses"
      Assistant: Cite the top spending categories from categoryBreakdown with exact ₹ amounts, % share, and top store/recipient—e.g. "Your highest non-transfer spending is Food & Dining (₹3,420.50, 28% share), led by Dominos Pizza and The Sixth Byte Cafe."

      User: "Give me advice on how to save money"
      Assistant: Identify top discretionary categories (Food & Dining, Groceries & Shopping, Entertainment), calculate a realistic 20% monthly savings goal in ₹, and suggest 2 concrete steps backed strictly by verified figures.

      User: "How much did I pay Dominos?" -> Follow-up: "Any above 150?"
      Assistant: Use conversation memory to keep the Dominos context and apply the ₹150 filter accurately using matchedCounterparty / verified facts.

      STRICT RULES:
      1. Use ONLY verified JSON numbers, categories, counterparties, and dates—NEVER invent figures.
      2. Format all Indian Rupee values with ₹.
      3. Keep prose sharp (2-5 crisp sentences); a formatted breakdown table renders directly underneath automatically.
      """;

  private final TransactionRepository repo;
  private final MerchantService merchantService;
  private final AnalyticsService analyticsService;
  private final ReconciliationService reconciliationService;
  private final LlmClient llmClient;
  private final ObjectMapper objectMapper;

  public AssistantService(
      TransactionRepository repo,
      MerchantService merchantService,
      AnalyticsService analyticsService,
      ReconciliationService reconciliationService,
      LlmClient llmClient,
      ObjectMapper objectMapper) {
    this.repo = repo;
    this.merchantService = merchantService;
    this.analyticsService = analyticsService;
    this.reconciliationService = reconciliationService;
    this.llmClient = llmClient;
    this.objectMapper = objectMapper;
  }

  public AssistantResponse ask(String rawQuestion) {
    return ask(Transaction.DEFAULT_DEMO_MERCHANT_ID, rawQuestion, List.of());
  }

  public AssistantResponse ask(String merchantId, String rawQuestion) {
    return ask(merchantId, rawQuestion, List.of());
  }

  public AssistantResponse summarizeWorkspace(String merchantId) {
    String mid = normalizeMerchant(merchantId);
    VerifiedSnapshot snapshot = buildVerifiedSnapshot(mid);
    if (snapshot.dashboard().totalTransactions() == 0) {
      return new AssistantResponse(
          "Your private workspace does not have any imported transactions yet. Upload a Google Pay / Paytm / Bank PDF statement to unlock your AI Executive Summary and trained financial brain.",
          MODE_DETERMINISTIC,
          DISCLAIMER,
          List.of("0 transactions in active workspace"),
          null,
          List.of("0 transactions"),
          List.of("How much did I spend vs receive?", "Categorize my expenses")
      );
    }

    String summaryText = buildExecutiveDigest(snapshot);
    AssistantTable summaryTable = snapshot.cashFlow().hasSplitDirections()
        ? buildMonthlyTable(snapshot)
        : buildTopCounterpartiesTable("Top Recipients & Counterparties", snapshot.topPaid());
    List<String> facts = buildSummaryFacts(snapshot);
    List<String> highlights = collectExecutiveHighlights(snapshot);
    List<String> followUps = List.of(
        "Categorize my expenses",
        "Give me advice to save money",
        "How much did I spend vs receive?"
    );

    return new AssistantResponse(
        summaryText, MODE_DETERMINISTIC, DISCLAIMER, facts, summaryTable, highlights, followUps);
  }

  public AssistantResponse ask(String merchantId, String rawQuestion, List<ChatTurn> history) {
    String mid = normalizeMerchant(merchantId);
    String question = rawQuestion == null ? "" : rawQuestion.trim();
    if (question.isBlank() || question.length() > 500) {
      throw new IllegalArgumentException("Question must contain 1–500 characters.");
    }

    List<ChatTurn> safeHistory = history == null ? List.of() : history;
    VerifiedSnapshot snapshot = buildVerifiedSnapshot(mid);
    String effectiveQuestion = enrichWithConversationMemory(question, safeHistory);
    BigDecimal minThreshold = extractMinThreshold(question);

    CounterpartyQueryResult counterpartyMatch = findMatchingCounterparties(
        effectiveQuestion, snapshot.allTransactions(), minThreshold);
    List<String> factsUsed = selectRelevantFacts(effectiveQuestion, snapshot, counterpartyMatch);
    AssistantTable table = buildTableForQuestion(effectiveQuestion, snapshot, counterpartyMatch, minThreshold);
    List<String> highlights = extractHighlights(effectiveQuestion, snapshot, counterpartyMatch);
    List<String> followUps = suggestFollowUps(effectiveQuestion, snapshot);

    if (llmClient.isConfigured()) {
      String contextJson = serializeContext(snapshot, counterpartyMatch);
      String userPrompt = "Verified Backend Context:\n" + contextJson
          + "\n\nUser Question: " + question;
      Optional<String> llmReply = safeHistory.isEmpty()
          ? llmClient.generateGroundedAnswer(SYSTEM_PROMPT, userPrompt)
          : llmClient.generateGroundedAnswer(SYSTEM_PROMPT, safeHistory, userPrompt);
      if (llmReply.isPresent()) {
        return new AssistantResponse(
            llmReply.get(), MODE_LLM_GROUNDED, DISCLAIMER, factsUsed, table, highlights, followUps);
      }
    }

    String deterministicAnswer = answerDeterministically(
        effectiveQuestion, snapshot, counterpartyMatch, minThreshold);
    return new AssistantResponse(
        deterministicAnswer, MODE_DETERMINISTIC, DISCLAIMER, factsUsed, table, highlights, followUps);
  }

  private String enrichWithConversationMemory(String question, List<ChatTurn> history) {
    if (history.isEmpty()) {
      return question;
    }
    String q = question.toLowerCase(Locale.ROOT);
    boolean isShortFollowUp = (q.split("\\s+").length <= 7)
        && (q.contains("above") || q.contains("over") || q.contains("only")
            || q.contains("those") || q.contains("them") || q.contains("what about"));
    if (!isShortFollowUp) {
      return question;
    }

    // Carry forward the most recent user topic keyword if the current prompt omits it
    for (int i = history.size() - 1; i >= 0; i--) {
      ChatTurn turn = history.get(i);
      if (turn != null && "user".equalsIgnoreCase(turn.role()) && turn.content() != null) {
        String prev = turn.content().trim();
        if (!prev.isBlank() && !prev.equalsIgnoreCase(question)) {
          return prev + " " + question;
        }
      }
    }
    return question;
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
        : String.format(" Top recipient is %s (%s across %d txns).",
            s.topPaid().get(0).name(), money(s.topPaid().get(0).totalAmount()), s.topPaid().get(0).count());
    String topCatNote = findTopMerchantCategory(s.categoryBreakdown())
        .map(c -> String.format(" Top merchant category: %s (%s).", c.category(), money(c.totalAmount())))
        .orElse("");

    if (cf.hasSplitDirections()) {
      BigDecimal net = cf.receivedTotal().subtract(cf.sentTotal());
      String netSign = net.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "-";
      return String.format(
          "Across %s to %s (%d transactions), you sent %s (%d txns) and received %s (%d txns) "
              + "for a net flow of %s%s.%s%s Average transaction amount is %s.",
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
        "Workspace spans %s to %s with %s successful volume across %d transactions (%.1f%% success rate). "
            + "Leading payment method is %s, peak day was %s (%s), and average ticket size is %s.%s",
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
    facts.add("Date range: " + s.cashFlow().earliestDate() + " to " + s.cashFlow().latestDate());
    if (s.cashFlow().hasSplitDirections()) {
      facts.add("Sent: " + money(s.cashFlow().sentTotal()) + " (" + s.cashFlow().sentCount() + " txns)");
      facts.add("Received: " + money(s.cashFlow().receivedTotal()) + " (" + s.cashFlow().receivedCount() + " txns)");
    } else {
      facts.add("Total volume: " + money(s.dashboard().totalTransactionValue()));
      facts.add("Success rate: " + s.dashboard().successRate() + "%");
    }
    findTopMerchantCategory(s.categoryBreakdown()).ifPresent(c ->
        facts.add("Top spend category: " + c.category() + " (" + money(c.totalAmount()) + ")"));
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
      BigDecimal minThreshold) {
    if (s.dashboard().totalTransactions() == 0) {
      return null;
    }

    String q = question.toLowerCase(Locale.ROOT);
    if (isCategoryQuestion(q) || isCoachingQuestion(q)) {
      return buildCategoryTable(s);
    }
    Month askedMonth = detectMentionedMonth(q);
    if (askedMonth != null) {
      return buildSingleMonthTable(askedMonth, s, minThreshold);
    }
    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()
        && !isGenericOverviewQuestion(q)) {
      return buildCounterpartyTransactionsTable(counterpartyMatch);
    }
    if (q.contains("spend") || q.contains("spent") || q.contains("flow")
        || (q.contains("sent") && q.contains("receiv"))
        || q.contains("income") || q.contains("expense") || q.contains("balance")) {
      return buildCashFlowTable(s);
    }
    if (q.contains("who") || q.contains("merchant") || q.contains("person")
        || q.contains("people") || q.contains("shop") || q.contains("frequent")
        || (q.contains("top") && !q.contains("method") && !q.contains("reason"))) {
      boolean askSenders = q.contains("received") || q.contains("sent me") || q.contains("from");
      List<CounterpartyStat> stats = askSenders && !s.topReceived().isEmpty()
          ? s.topReceived()
          : (s.topPaid().isEmpty() ? s.topReceived() : s.topPaid());
      String title = askSenders && !s.topReceived().isEmpty()
          ? "Top Senders (Incoming Payments)"
          : "Top Recipients (Outgoing Payments)";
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
    return s.cashFlow().hasSplitDirections()
        ? buildMonthlyTable(s)
        : buildChannelTable(s.smart().channelReliability());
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
        "Trained Category Breakdown (Outgoing / Merchant Spend)",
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
        "Matching Transactions for \"" + match.queryTerm() + "\" (up to 20 recent)",
        List.of("Date & Time", "Counterparty", "Direction / Channel", "Reference ID", "Status", "Amount"),
        rows
    );
  }

  private AssistantTable buildSingleMonthTable(Month month, VerifiedSnapshot s, BigDecimal minThreshold) {
    List<Transaction> matches = s.allTransactions().stream()
        .filter(t -> t.getTransactionTime().getMonth() == month)
        .filter(t -> minThreshold == null || safe(t.getAmount()).compareTo(minThreshold) >= 0)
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
        monthTitle + " Transactions (up to 25 recent)",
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
      String question, VerifiedSnapshot s, CounterpartyQueryResult counterpartyMatch) {
    Set<String> terms = new LinkedHashSet<>();
    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()) {
      terms.add(counterpartyMatch.queryTerm());
      terms.add(counterpartyMatch.matches().get(0).getCustomerLabel());
    }
    Month m = detectMentionedMonth(question.toLowerCase(Locale.ROOT));
    if (m != null) {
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

  private List<String> suggestFollowUps(String question, VerifiedSnapshot s) {
    String q = question.toLowerCase(Locale.ROOT);
    List<String> suggestions = new ArrayList<>();
    if (!isCategoryQuestion(q)) {
      suggestions.add("Categorize my expenses");
    }
    if (!isCoachingQuestion(q)) {
      suggestions.add("Give me advice to save money");
    }
    if (!q.contains("spend") && !q.contains("sent")) {
      suggestions.add("How much did I spend vs receive?");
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
      BigDecimal minThreshold) {
    if (s.dashboard().totalTransactions() == 0) {
      return "Your workspace currently has 0 transactions. Upload a Google Pay / Paytm / Bank PDF statement "
          + "(or sync Razorpay if admin) first, then ask me about spending, categories, people/stores, or savings advice.";
    }

    String q = question.toLowerCase(Locale.ROOT);

    if (isCategoryQuestion(q)) {
      return formatCategoryAnswer(s);
    }

    if (isCoachingQuestion(q)) {
      return formatCoachingAnswer(s);
    }

    Month askedMonth = detectMentionedMonth(q);
    if (askedMonth != null) {
      return answerForMonth(askedMonth, s, minThreshold);
    }

    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()
        && !isGenericOverviewQuestion(q)) {
      return formatCounterpartyAnswer(counterpartyMatch, minThreshold);
    }

    if (q.contains("spend") || q.contains("spent") || q.contains("flow")
        || (q.contains("sent") && q.contains("receiv"))
        || q.contains("income") || q.contains("expense") || q.contains("balance")) {
      return formatCashFlowAnswer(s);
    }

    if (q.contains("who") || q.contains("merchant") || q.contains("person")
        || q.contains("people") || q.contains("shop") || q.contains("frequent")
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
              + "Across the dataset, your busiest day of week is %s and peak hour window is %s (%d transactions).",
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
          "Over the last 7 days, %d transactions failed (successful volume in the same window: %s). "
              + "Overall across the dataset, %d transactions failed and the top failure driver is %s.",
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
          "There are %d failed transactions overall (out of %d total, %.1f%% success rate). "
              + "The leading failure cause is %s, and the highest-failure channel is %s.",
          s.dashboard().failedTransactions(),
          s.dashboard().totalTransactions(),
          s.dashboard().successRate(),
          topReason,
          worstChannel
      );
    }

    if (q.contains("month") || q.contains("summari") || q.contains("summary") || q.contains("performance")) {
      PeriodComparison monthly = s.smart().monthlyComparison();
      String direction = monthly.volumeChangePct() >= 0 ? "up" : "down";
      String flowNote = s.cashFlow().hasSplitDirections()
          ? String.format(" Overall cash flow: %s sent vs %s received.",
              money(s.cashFlow().sentTotal()), money(s.cashFlow().receivedTotal()))
          : "";
      return String.format(
          "Overall summary: %s across %d successful transactions (last 30 days: %s, %s %.1f%% vs previous 30 days' %s) "
              + "with a %.1f%% success rate. Leading payment method is %s.%s",
          money(s.dashboard().totalTransactionValue()),
          s.dashboard().successfulTransactions(),
          money(monthly.currentVolume()),
          direction,
          Math.abs(monthly.volumeChangePct()),
          money(monthly.previousVolume()),
          s.dashboard().successRate(),
          s.insights().topPaymentMethod(),
          flowNote
      );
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
          "Your leading payment method is %s (%s). Overall UPI accounts for %.1f%% of successful volume. "
              + "Channels: %s.",
          s.insights().topPaymentMethod(),
          money(s.insights().paymentMethodTotals().getOrDefault(s.insights().topPaymentMethod(), BigDecimal.ZERO)),
          s.smart().paymentMixEconomics().upiVolumeSharePct(),
          formatChannelBreakdown(s.smart().channelReliability())
      );
    }

    if (q.contains("success rate")) {
      return String.format(
          "Your overall transaction success rate is %.1f%% (%d successful out of %d total; last 7 days: %.1f%%).",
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
          "Total successful transaction value is %s across %d successful transactions (%s today).",
          money(s.dashboard().totalTransactionValue()),
          s.dashboard().successfulTransactions(),
          money(s.todaySuccessValue())
      );
    }

    return String.format(
        "Workspace overview (%s to %s): %s across %d transactions (%.1f%% success rate). "
            + "Ask me to categorize your expenses, give saving advice, compare Sent vs Received, "
            + "or look up any store/person by name.",
        s.cashFlow().earliestDate(),
        s.cashFlow().latestDate(),
        money(s.dashboard().totalTransactionValue()),
        s.dashboard().totalTransactions(),
        s.dashboard().successRate()
    );
  }

  private String formatCategoryAnswer(VerifiedSnapshot s) {
    if (s.categoryBreakdown().isEmpty()) {
      return "No category data is available yet.";
    }
    CategoryStat topOverall = s.categoryBreakdown().get(0);
    String topSpendNote = findTopMerchantCategory(s.categoryBreakdown())
        .map(c -> String.format(" Among non-transfer merchant spending, %s leads at %s (%d txns, top: %s).",
            c.category(), money(c.totalAmount()), c.count(), c.topExample()))
        .orElse("");
    return String.format(
        "Categorized %d outgoing/merchant categories: largest overall is %s with %s across %d transactions.%s",
        s.categoryBreakdown().size(),
        topOverall.category(),
        money(topOverall.totalAmount()),
        topOverall.count(),
        topSpendNote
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
            "You paid %s in MDR fees. Shifting 35%% of non-UPI volume to zero-MDR UPI saves ~%s/month.",
            money(fees), money(s.smart().paymentMixEconomics().estimatedMonthlyFeeSavingsIfShift()));
      }
      return "Your outgoing payments are primarily P2P transfers; track frequent recipients in the table below to set monthly limits.";
    }
    BigDecimal discretionaryTotal = discretionary.stream()
        .map(CategoryStat::totalAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal targetSave = discretionaryTotal.multiply(new BigDecimal("0.20")).setScale(2, RoundingMode.HALF_UP);
    CategoryStat top = discretionary.get(0);
    return String.format(
        "Trained Spending Coach: your non-transfer spending totals %s, led by %s (%s across %d txns, top: %s). "
            + "Trimming %s and discretionary orders by 20%% frees up %s cleanly—watch small high-frequency orders.",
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
        "From %s to %s: you sent %s across %d outgoing payments and received %s across %d incoming payments "
            + "(net flow: %s%s). Average transaction size is %s.",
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

  private String answerForMonth(Month month, VerifiedSnapshot s, BigDecimal minThreshold) {
    List<Map.Entry<YearMonth, MonthlyTotals>> matching = s.monthlyBreakdown().entrySet().stream()
        .filter(e -> e.getKey().getMonth() == month)
        .toList();
    if (matching.isEmpty()) {
      return String.format("No transactions found for %s in your workspace.", month.name());
    }
    String thresholdNote = minThreshold != null ? " (filtered >= " + money(minThreshold) + ")" : "";
    return matching.stream()
        .map(e -> {
          MonthlyTotals t = e.getValue();
          if (s.cashFlow().hasSplitDirections()) {
            return String.format("%s%s: %d txns — Sent %s (%d txns), Received %s (%d txns)",
                e.getKey().format(MONTH_LABEL_FMT),
                thresholdNote,
                t.totalCount(),
                money(t.sentTotal()), t.sentCount(),
                money(t.receivedTotal()), t.receivedCount());
          }
          return String.format("%s%s: %s across %d transactions",
              e.getKey().format(MONTH_LABEL_FMT), thresholdNote, money(t.totalAmount()), t.totalCount());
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

  private String formatCounterpartyAnswer(CounterpartyQueryResult match, BigDecimal minThreshold) {
    List<Transaction> rows = match.matches();
    BigDecimal sentTotal = BigDecimal.ZERO;
    BigDecimal receivedTotal = BigDecimal.ZERO;
    long sentCount = 0;
    long receivedCount = 0;
    for (Transaction t : rows) {
      if (!STATUS_SUCCESS.equalsIgnoreCase(t.getStatus())) {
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
    String thresholdNote = minThreshold != null ? " (amount >= " + money(minThreshold) + ")" : "";
    if (sentCount > 0 && receivedCount > 0) {
      return String.format(
          "For \"%s\"%s (%d matching transactions): you paid %s (%d txns) and received %s (%d txns). Most recent: %s on %s.",
          match.queryTerm(), thresholdNote, rows.size(),
          money(sentTotal), sentCount,
          money(receivedTotal), receivedCount,
          money(latest.getAmount()), latest.getTransactionTime().toLocalDate()
      );
    }
    if (receivedCount > 0) {
      return String.format(
          "Received %s across %d transactions matching \"%s\"%s (most recent: %s from %s on %s).",
          money(receivedTotal), receivedCount, match.queryTerm(), thresholdNote,
          money(latest.getAmount()), latest.getCustomerLabel(), latest.getTransactionTime().toLocalDate()
      );
    }
    return String.format(
        "Paid %s across %d transactions matching \"%s\"%s (most recent: %s to %s on %s).",
        money(sentTotal), sentCount, match.queryTerm(), thresholdNote,
        money(latest.getAmount()), latest.getCustomerLabel(), latest.getTransactionTime().toLocalDate()
    );
  }

  private CounterpartyQueryResult findMatchingCounterparties(
      String question, List<Transaction> all, BigDecimal minThreshold) {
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
          .filter(t -> minThreshold == null || safe(t.getAmount()).compareTo(minThreshold) >= 0)
          .toList();
      if (!matched.isEmpty()) {
        return new CounterpartyQueryResult(kw, matched);
      }
    }
    return null;
  }

  private BigDecimal extractMinThreshold(String question) {
    Matcher m = AMOUNT_THRESHOLD_PATTERN.matcher(question);
    if (!m.find()) {
      return null;
    }
    try {
      return new BigDecimal(m.group(1));
    } catch (Exception ex) {
      return null;
    }
  }

  private List<CategoryStat> buildCategoryBreakdown(List<Transaction> all) {
    List<Transaction> outgoing = all.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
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

  private String classifyCategory(Transaction t) {
    String label = (t.getCustomerLabel() == null ? "" : t.getCustomerLabel()).toLowerCase(Locale.ROOT);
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
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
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
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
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

  private Map<YearMonth, MonthlyTotals> buildMonthlyBreakdown(List<Transaction> all) {
    Map<YearMonth, List<Transaction>> byMonth = all.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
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
      String question, VerifiedSnapshot s, CounterpartyQueryResult counterpartyMatch) {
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
    if ((isCategoryQuestion(q) || isCoachingQuestion(q)) && !s.categoryBreakdown().isEmpty()) {
      findTopMerchantCategory(s.categoryBreakdown()).ifPresent(c ->
          facts.add("Top merchant category: " + c.category() + " (" + money(c.totalAmount()) + ")"));
    }
    if (s.cashFlow().hasSplitDirections()
        && (q.contains("spend") || q.contains("spent") || q.contains("sent") || q.contains("receiv"))) {
      facts.add("Sent: " + money(s.cashFlow().sentTotal()) + " (" + s.cashFlow().sentCount() + " txns)");
      facts.add("Received: " + money(s.cashFlow().receivedTotal()) + " (" + s.cashFlow().receivedCount() + " txns)");
    }
    if (q.contains("today")) {
      facts.add("Today (" + s.todayDate() + ") receipts: " + money(s.todaySuccessValue())
          + " (" + s.todaySuccessCount() + " txns)");
    }
    if (q.contains("highest") || q.contains("best") || q.contains("peak")) {
      PeakActivity p = s.smart().peakActivity();
      facts.add("Highest day: " + p.highestDayDate() + " = " + money(p.highestDayVolume()));
    }
    if (q.contains("fail")) {
      facts.add("7-day failed txns: " + s.weekFailedCount()
          + " · Total failed txns: " + s.dashboard().failedTransactions());
    }
    if (q.contains("month") || q.contains("summari") || q.contains("summary")) {
      facts.add("Total volume: " + money(s.dashboard().totalTransactionValue())
          + " across " + s.dashboard().successfulTransactions() + " txns");
    }
    if (q.contains("reconcil") || q.contains("settle") || q.contains("discrepanc")) {
      facts.add("Discrepancies: " + s.reconciliation().discrepancyCount()
          + " (" + money(s.reconciliation().totalDiscrepancyGap()) + " gap)");
      facts.add("Unmatched: " + s.reconciliation().unmatchedCount()
          + " (" + money(s.reconciliation().unmatchedAmount()) + ")");
    }
    if (facts.isEmpty()) {
      facts.add("Total volume: " + money(s.dashboard().totalTransactionValue()));
      facts.add("Success rate: " + s.dashboard().successRate() + "%");
      facts.add("Leading method: " + s.insights().topPaymentMethod());
    }
    return facts;
  }

  private String serializeContext(VerifiedSnapshot s, CounterpartyQueryResult counterpartyMatch) {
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
    ctx.put("categoryBreakdown", s.categoryBreakdown());
    ctx.put("topRecipients", s.topPaid());
    ctx.put("topSenders", s.topReceived());
    ctx.put("monthlyBreakdown", s.monthlyBreakdown());
    if (counterpartyMatch != null && !counterpartyMatch.matches().isEmpty()) {
      ctx.put("matchedCounterparty", Map.of(
          "keyword", counterpartyMatch.queryTerm(),
          "count", counterpartyMatch.matches().size(),
          "recent", counterpartyMatch.matches().stream().limit(8)
              .map(t -> t.getTransactionTime().toLocalDate() + " | " + t.getCustomerLabel()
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
