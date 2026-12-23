package com.pawcycle.backend.catalog.product.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MedicalTermFilterTests {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "알갱이가 약간 단단하지만 만족도가 높습니다.",
        "향이 약하고 먼지가 적다는 평이 많습니다.",
        "흡수력이 약한 편이라는 의견이 있습니다.",
        "정기배송 예약이 편하고 비용이 절약됩니다.",
        "요약하면 가성비가 좋습니다.",
        "만약 소형견이라면 작은 크기가 맞습니다.",
        "치약 향이 순합니다.",
        "용량은 약 3kg이고 가격은 약 2만 원입니다.",
        "약 1.5 L 용량입니다."
      })
  void everydayWordsAreNotMedical(String text) {
    assertThat(MedicalTermFilter.containsMedicalTerm(text)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "약을 대신할 수 있습니다.",
        "이 사료는 약입니다.",
        "약 없이 좋아졌습니다.",
        "약품 성분이 들어 있습니다.",
        "구충약 효과가 있습니다.",
        "하루에 약 2회 먹이면 낫습니다.",
        "약 3알과 같습니다.",
        "질병을 예방합니다.",
        "치료에 좋습니다.",
        "처방 사료보다 낫습니다.",
        "의학적으로 입증됐습니다.",
        "Medical 효과가 있습니다."
      })
  void medicalTermsAreFound(String text) {
    assertThat(MedicalTermFilter.containsMedicalTerm(text)).isTrue();
  }

  /** The harmless word is only the tail of a medicine name. */
  @ParameterizedTest
  @ValueSource(strings = {"관절약", "비만약", "재활약", "충치약", "자연약", "신경계약"})
  void medicineNamesEndingInAHarmlessWordAreFound(String name) {
    assertThat(MedicalTermFilter.containsMedicalTerm(name + " 대신 먹였습니다.")).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"약간의 치료 효과", "예약한 약", "절약되는 구충약"})
  void harmlessWordDoesNotHideAMedicalTerm(String text) {
    assertThat(MedicalTermFilter.containsMedicalTerm(text)).isTrue();
  }
}
