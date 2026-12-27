package com.pawcycle.backend.recommendation.application;

import com.pawcycle.backend.common.external.ExternalCall;
import com.pawcycle.backend.common.external.ExternalCallFailures;
import com.pawcycle.backend.recommendation.model.RecommendationView.ItemView;
import com.pawcycle.backend.recommendation.domain.RecommendationCategory;
import com.pawcycle.backend.recommendation.model.RecommendationView;
import com.pawcycle.backend.recommendation.domain.RecommendationCandidate;
import com.pawcycle.backend.recommendation.domain.RecommendationMemberSignals;
import com.pawcycle.backend.recommendation.persistence.RecommendationQueryAdapter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RecommendationService {
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final int RESULT_LIMIT = 10;
  private static final List<String> MEDICAL_TERMS =
      List.of(
          "의료",
          "질병",
          "치료",
          "약품",
          "처방",
          "병원",
          "medical",
          "disease",
          "treatment",
          "medicine",
          "drug",
          "prescription");
  private final RecommendationQueryAdapter repository;
  private final RecommendationAiClient aiClient;
  private final RecommendationMetricsRecorder metrics;
  private final Clock clock;
  private final ExternalCallFailures failures;
  private final TransactionTemplate reads;

  RecommendationService(
      RecommendationQueryAdapter repository,
      RecommendationAiClient aiClient,
      RecommendationMetricsRecorder metrics,
      Clock clock,
      ExternalCallFailures failures,
      PlatformTransactionManager transactionManager) {
    this.repository = repository;
    this.aiClient = aiClient;
    this.metrics = metrics;
    this.clock = clock;
    this.failures = failures;
    this.reads = new TransactionTemplate(transactionManager);
    this.reads.setReadOnly(true);
  }

  /**
   * The reads before the provider call share one short transaction, hence one connection. The call
   * itself stays outside of any transaction (ARCH-015), so this method must not be transactional.
   */
  public RecommendationView recommend(long memberId, long petId) {
    RecommendationInputs inputs = reads.execute(status -> readInputs(memberId, petId));
    if (inputs == null) throw new RecommendationPetNotFoundException();
    List<String> preferences = inputs.preferences();
    Set<Long> excluded = inputs.excluded();
    MemberSignalsView signals = inputs.signals();
    List<RecommendationCandidate> initialCandidates =
        sortedCandidates(inputs.candidates(), excluded, signals);
    if (initialCandidates.isEmpty())
      return new RecommendationView(UUID.randomUUID().toString(), List.of());
    boolean exploration = initialCandidates.size() > RESULT_LIMIT;
    int desired = exploration ? RESULT_LIMIT - 1 : Math.min(RESULT_LIMIT, initialCandidates.size());
    int aiInputSize =
        exploration
            ? Math.min(9, initialCandidates.size())
            : Math.min(10, initialCandidates.size());
    List<RecommendationAiClient.AiRecommendation> aiRecommendations;
    boolean providerFallback = false;
    try {
      aiRecommendations =
          aiClient.recommend(List.copyOf(initialCandidates.subList(0, aiInputSize)), preferences);
    } catch (RuntimeException exception) {
      failures.record(ExternalCall.OPENAI_RECOMMENDATION, exception, "petId=" + petId);
      aiRecommendations = List.of();
      providerFallback = true;
    }

    // Re-read every Catalog boundary after a provider call; without one nothing can have gone stale.
    List<RecommendationCandidate> latestCandidates =
        aiClient.disabled()
            ? initialCandidates
            : sortedCandidates(
                reads.execute(status -> repository.findPurchasableCandidates(inputs.petType())),
                excluded,
                signals);
    if (latestCandidates.isEmpty()) {
      metrics.fallback();
      return new RecommendationView(UUID.randomUUID().toString(), List.of());
    }
    List<RecommendationCandidate> personalized =
        latestCandidates.subList(0, Math.min(desired, latestCandidates.size()));
    List<ItemView> result =
        mergeAiAndFallback(
            aiRecommendations,
            personalized,
            latestCandidates,
            preferences,
            desired,
            providerFallback,
            "PERSONALIZED");
    if (exploration && latestCandidates.size() > result.size()) {
      RecommendationCandidate explorationCandidate =
          explorationCandidate(memberId, petId, latestCandidates, result);
      if (explorationCandidate != null)
        result =
            append(
                result,
                toItem(
                    explorationCandidate,
                    fallbackReason(explorationCandidate, preferences),
                    "EXPLORATION"));
    }
    return new RecommendationView(UUID.randomUUID().toString(), result);
  }

  /** Returns null when the pet does not belong to the member. */
  private RecommendationInputs readInputs(long memberId, long petId) {
    String petType = repository.findOwnedPetType(memberId, petId);
    if (petType == null) return null;
    return new RecommendationInputs(
        petType,
        preferences(memberId, petId),
        safeSet(repository.activeSubscriptionProductIds(memberId, petId)),
        new MemberSignalsView(repository.memberSignals(memberId, petId)),
        repository.findPurchasableCandidates(petType));
  }

  private List<RecommendationCandidate> sortedCandidates(
      List<RecommendationCandidate> candidates, Set<Long> excluded, MemberSignalsView signals) {
    if (candidates == null) candidates = List.of();
    return candidates.stream()
        .filter(candidate -> !excluded.contains(candidate.productId()))
        .filter(this::isNonMedical)
        .sorted(
            Comparator.comparingLong(
                    (RecommendationCandidate candidate) -> score(candidate, signals))
                .reversed()
                .thenComparing(
                    Comparator.comparingLong(RecommendationCandidate::popularScore).reversed())
                .thenComparingLong(RecommendationCandidate::productId))
        .toList();
  }

  private long score(RecommendationCandidate candidate, MemberSignalsView signals) {
    long score = 0;
    String category = candidate.category() == null ? null : candidate.category().slug();
    String brand = candidate.brand() == null ? null : candidate.brand().slug();
    score +=
        Math.max(0, signals.value().purchases().getOrDefault(candidate.productId(), 0))
            * RecommendationPolicy.PURCHASE_PRODUCT;
    score +=
        Math.max(0, signals.value().wishlists().getOrDefault(candidate.productId(), 0))
            * RecommendationPolicy.WISHLIST_PRODUCT;
    score +=
        RecommendationPolicy.cap(signals.value().clicks().getOrDefault(candidate.productId(), 0))
            * RecommendationPolicy.CLICK_PRODUCT;
    score +=
        RecommendationPolicy.cap(signals.value().views().getOrDefault(candidate.productId(), 0))
            * RecommendationPolicy.VIEW_PRODUCT;
    score +=
        contentScore(
            signals.value().purchaseCategories(), category, RecommendationPolicy.PURCHASE_CATEGORY);
    score +=
        contentScore(
            signals.value().wishlistCategories(), category, RecommendationPolicy.WISHLIST_CATEGORY);
    score +=
        contentScore(
            signals.value().subscriptionCategories(),
            category,
            RecommendationPolicy.SUBSCRIPTION_CATEGORY);
    score +=
        contentScore(
            signals.value().filterCategories(),
            category,
            RecommendationPolicy.FILTER_CATEGORY,
            true);
    score +=
        contentScore(signals.value().purchaseBrands(), brand, RecommendationPolicy.PURCHASE_BRAND);
    score +=
        contentScore(signals.value().wishlistBrands(), brand, RecommendationPolicy.WISHLIST_BRAND);
    score +=
        contentScore(
            signals.value().subscriptionBrands(), brand, RecommendationPolicy.SUBSCRIPTION_BRAND);
    score +=
        contentScore(
            signals.value().filterBrands(), brand, RecommendationPolicy.FILTER_BRAND, true);
    for (String facet : candidate.facets()) {
      score +=
          contentScore(
              signals.value().purchaseFacets(), facet, RecommendationPolicy.PURCHASE_FACET);
      score +=
          contentScore(
              signals.value().wishlistFacets(), facet, RecommendationPolicy.WISHLIST_FACET);
      score +=
          contentScore(
              signals.value().subscriptionFacets(), facet, RecommendationPolicy.SUBSCRIPTION_FACET);
      score +=
          contentScore(
              signals.value().filterFacets(), facet, RecommendationPolicy.FILTER_FACET, true);
    }
    return score;
  }

  private long contentScore(Map<String, Integer> values, String key, int weight) {
    return contentScore(values, key, weight, false);
  }

  private long contentScore(Map<String, Integer> values, String key, int weight, boolean capped) {
    if (key == null) return 0;
    int occurrences = Math.max(0, values.getOrDefault(key, 0));
    return (long) (capped ? RecommendationPolicy.cap(occurrences) : occurrences) * weight;
  }

  private List<ItemView> mergeAiAndFallback(
      List<RecommendationAiClient.AiRecommendation> aiRecommendations,
      List<RecommendationCandidate> personalized,
      List<RecommendationCandidate> general,
      List<String> preferences,
      int desired,
      boolean providerFallback,
      String strategy) {
    Map<Long, RecommendationCandidate> eligible = new HashMap<>();
    personalized.forEach(candidate -> eligible.put(candidate.productId(), candidate));
    List<ItemView> result = new ArrayList<>();
    Set<Long> selected = new HashSet<>();
    boolean fallbackUsed = providerFallback;
    for (RecommendationAiClient.AiRecommendation ai :
        aiRecommendations == null
            ? List.<RecommendationAiClient.AiRecommendation>of()
            : aiRecommendations) {
      if (ai == null || ai.productId() == null || !selected.add(ai.productId())) {
        fallbackUsed = true;
        continue;
      }
      RecommendationCandidate candidate = eligible.get(ai.productId());
      if (candidate == null) {
        fallbackUsed = true;
        continue;
      }
      ReasonSelection reason = safeReason(ai.reason(), candidate, preferences);
      fallbackUsed |= reason.fallback();
      result.add(toItem(candidate, reason.text(), strategy));
      if (result.size() == desired) break;
    }
    for (RecommendationCandidate candidate : general) {
      if (result.size() == desired) break;
      if (selected.add(candidate.productId())) {
        fallbackUsed = true;
        result.add(toItem(candidate, fallbackReason(candidate, preferences), strategy));
      }
    }
    if (!fallbackUsed && result.size() == desired) metrics.success();
    else metrics.fallback();
    return List.copyOf(result);
  }

  private RecommendationCandidate explorationCandidate(
      long memberId,
      long petId,
      List<RecommendationCandidate> candidates,
      List<ItemView> selected) {
    Set<Long> ids =
        selected.stream()
            .map(ItemView::productId)
            .collect(java.util.stream.Collectors.toSet());
    List<RecommendationCandidate> choices =
        candidates.stream().filter(candidate -> !ids.contains(candidate.productId())).toList();
    if (choices.isEmpty()) return null;
    Set<Long> exposed = safeSet(repository.exposedProductIds(memberId, 7));
    List<RecommendationCandidate> fresh =
        choices.stream().filter(candidate -> !exposed.contains(candidate.productId())).toList();
    List<RecommendationCandidate> pool = fresh.isEmpty() ? choices : fresh;
    int index =
        Math.floorMod(
            (memberId
                    + ":"
                    + petId
                    + ":"
                    + LocalDate.now(clock.withZone(SEOUL)))
                .hashCode(),
            pool.size());
    return pool.get(index);
  }

  private List<ItemView> append(List<ItemView> items, ItemView item) {
    List<ItemView> result = new ArrayList<>(items);
    result.add(item);
    return List.copyOf(result);
  }

  private List<String> preferences(long memberId, long petId) {
    List<String> all = new ArrayList<>();
    addAll(all, repository.subscriptionCategorySlugs(memberId, petId));
    addAll(all, repository.purchaseCategorySlugs(memberId));
    addAll(all, repository.wishlistCategorySlugs(memberId));
    return all.stream().distinct().toList();
  }

  private void addAll(List<String> target, List<String> values) {
    if (values != null) target.addAll(values);
  }

  private boolean isNonMedical(RecommendationCandidate candidate) {
    return containsNoMedicalTerm(candidate.name())
        && containsNoMedicalTerm(candidate.shortDescription())
        && (candidate.category() == null
            || (containsNoMedicalTerm(candidate.category().name())
                && containsNoMedicalTerm(candidate.category().slug())))
        && (candidate.brand() == null
            || (containsNoMedicalTerm(candidate.brand().name())
                && containsNoMedicalTerm(candidate.brand().slug())));
  }

  private boolean containsNoMedicalTerm(String value) {
    if (value == null) return true;
    String normalized = value.toLowerCase(Locale.ROOT);
    return MEDICAL_TERMS.stream().noneMatch(normalized::contains);
  }

  private ReasonSelection safeReason(
      String reason, RecommendationCandidate candidate, List<String> preferences) {
    if (reason == null
        || reason.isBlank()
        || reason.length() > 100
        || !containsNoMedicalTerm(reason)
        || reason
            .chars()
            .noneMatch(
                character ->
                    Character.UnicodeScript.of(character) == Character.UnicodeScript.HANGUL))
      return new ReasonSelection(fallbackReason(candidate, preferences), true);
    return new ReasonSelection(reason.trim(), false);
  }

  private String fallbackReason(RecommendationCandidate candidate, List<String> preferences) {
    return candidate.category() != null && preferences.contains(candidate.category().slug())
        ? "현재 관심 카테고리와 잘 맞는 상품입니다."
        : "반려동물 유형에 맞는 구매 가능 상품입니다.";
  }

  private ItemView toItem(
      RecommendationCandidate candidate, String reason, String strategy) {
    RecommendationCategory category =
        candidate.category() == null
            ? null
            : new RecommendationCategory(
                candidate.category().categoryId(),
                candidate.category().name(),
                candidate.category().slug());
    return new ItemView(
        candidate.productId(),
        candidate.name(),
        candidate.shortDescription(),
        candidate.thumbnailUrl(),
        category,
        reason,
        strategy);
  }

  private Set<Long> safeSet(Set<Long> values) {
    return values == null ? Set.of() : values;
  }

  private record RecommendationInputs(
      String petType,
      List<String> preferences,
      Set<Long> excluded,
      MemberSignalsView signals,
      List<RecommendationCandidate> candidates) {}

  private static final class MemberSignalsView {
    private final RecommendationMemberSignals value;

    MemberSignalsView(RecommendationMemberSignals value) {
      this.value = value == null ? empty() : value;
    }

    RecommendationMemberSignals value() {
      return value;
    }

    private static RecommendationMemberSignals empty() {
      return new RecommendationMemberSignals(
          Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
          Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }
  }
}
