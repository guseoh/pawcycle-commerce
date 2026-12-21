package com.pawcycle.backend.recommendation.application;

import java.util.function.Supplier;

/** Application port for recording recommendation AI call outcomes and latency. */
public interface RecommendationMetricsRecorder {
  void success();

  void fallback();

  <T> T recordAiCall(Supplier<T> call);
}
