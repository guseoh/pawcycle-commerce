package com.pawcycle.backend.catalog.product.application;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Finds medical terms in AI-generated catalog text (API-012 forbids medical claims).
 *
 * <p>"약" is also part of everyday words, so known harmless words are ignored before looking for it.
 * They count only at the start of a word: "관절약" (joint medicine) must not pass as "절약". Any other
 * "약" is still treated as medical, so an unknown word is rejected rather than exposed.
 */
public final class MedicalTermFilter {
  private static final List<String> TERMS =
      List.of(
          "질병",
          "치료",
          "약",
          "처방",
          "의학",
          "medical",
          "disease",
          "treatment",
          "medicine",
          "prescription");
  private static final Pattern HARMLESS_WORDS =
      Pattern.compile(
          "(?<![가-힣])(?:약간|약속|약점|약(?=[하한해했])|예약|절약|요약|계약|만약|치약|연약|활약"
              // "약 3kg", "약 2만 원": an approximate amount, not doses, counts or periods.
              + "|약(?=\\s*\\d[\\d,.]*\\s*(?:kg|g|cm|mm|ml|l|킬로|그램|센티|리터|[만천]?\\s*원|%|퍼센트)))");

  private MedicalTermFilter() {}

  public static boolean containsMedicalTerm(String text) {
    String remaining = HARMLESS_WORDS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ");
    return TERMS.stream().anyMatch(remaining::contains);
  }
}
