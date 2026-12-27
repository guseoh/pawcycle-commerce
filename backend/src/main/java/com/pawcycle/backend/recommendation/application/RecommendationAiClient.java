package com.pawcycle.backend.recommendation.application;

import com.pawcycle.backend.recommendation.domain.RecommendationCandidate;

import java.util.List;

public interface RecommendationAiClient {
  List<AiRecommendation> recommend(
      List<RecommendationCandidate> candidates, List<String> preferredCategorySlugs);

  /** True when no provider is configured, so {@link #recommend} makes no external call. */
  default boolean disabled() {
    return false;
  }

  record AiRecommendation(Long productId, String reason) {}
}
