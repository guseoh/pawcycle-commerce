package com.pawcycle.backend.member.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pawcycle.backend.common.error.ApiErrorResponse;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;

@ExtendWith(OutputCaptureExtension.class)
class AuthExceptionHandlerTests {

  private final AuthExceptionHandler authExceptionHandler = new AuthExceptionHandler();

  @Test
  void unexpectedExceptionIsLoggedRedactedWithoutChangingSafeResponse(CapturedOutput output)
      throws Exception {
    RuntimeException exception = new RuntimeException("secret diagnostic cause");

    ResponseEntity<ApiErrorResponse> response =
        authExceptionHandler.handleUnexpectedException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody())
        .isEqualTo(new ApiErrorResponse("INTERNAL_ERROR", "요청을 처리할 수 없습니다.", java.util.List.of()));
    assertThat(output.getOut())
        .contains("area=auth, cause=RuntimeException")
        .doesNotContain("secret diagnostic cause");
  }

  @Test
  void springErrorResponseIsRethrownRatherThanConvertedToInternalError() {
    var methodNotAllowed =
        new HttpRequestMethodNotSupportedException("DELETE", Set.of(HttpMethod.POST.name()));

    assertThatThrownBy(() -> authExceptionHandler.handleUnexpectedException(methodNotAllowed))
        .isSameAs(methodNotAllowed);
  }
}
