package com.pawcycle.backend.commerce.payment.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;

class PaymentPersistenceQueriesTimezoneTests {

  @Test
  void jdbcTimeAlwaysConvertsInstantToUtcRegardlessOfJvmDefaultTimeZone() {
    TimeZone original = TimeZone.getDefault();
    try {
      Instant instant = Instant.parse("2026-12-21T05:30:00Z");
      Timestamp ts = Timestamp.from(instant);

      TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
      LocalDateTime nyResult = PaymentPersistenceQueries.jdbcTime(ts);

      TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
      LocalDateTime seoulResult = PaymentPersistenceQueries.jdbcTime(ts);

      assertThat(nyResult).isEqualTo(LocalDateTime.of(2026, 12, 21, 5, 30, 0));
      assertThat(seoulResult).isEqualTo(LocalDateTime.of(2026, 12, 21, 5, 30, 0));
      assertThat(PaymentPersistenceQueries.jdbcTime(null)).isNull();
    } finally {
      TimeZone.setDefault(original);
    }
  }
}
