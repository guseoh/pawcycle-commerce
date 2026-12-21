package com.pawcycle.backend.interaction.api;

import com.pawcycle.backend.common.error.ApiErrorResponse;
import com.pawcycle.backend.common.error.UnexpectedErrors;
import com.pawcycle.backend.interaction.application.InteractionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = InteractionController.class)
class InteractionExceptionHandler {
  private static final Logger log = LoggerFactory.getLogger(InteractionExceptionHandler.class);

  @ExceptionHandler(InteractionException.class)
  ResponseEntity<ApiErrorResponse> handle(InteractionException exception) {
    return ResponseEntity.status(exception.status())
        .body(ApiErrorResponse.withoutFieldErrors(exception.code(), exception.getMessage()));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ApiErrorResponse> unexpected(Exception exception) throws Exception {
    return UnexpectedErrors.internalError(log, "interaction", exception);
  }
}
