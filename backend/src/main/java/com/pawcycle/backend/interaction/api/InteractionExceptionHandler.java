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
  ResponseEntity<InteractionErrorResponse> handle(InteractionException exception) {
    return ResponseEntity.status(exception.status())
        .body(new InteractionErrorResponse(exception.code(), exception.getMessage()));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<InteractionErrorResponse> unexpected(Exception exception) throws Exception {
    ResponseEntity<ApiErrorResponse> response =
        UnexpectedErrors.internalError(log, "interaction", exception);
    ApiErrorResponse body = response.getBody();
    return ResponseEntity.status(response.getStatusCode())
        .body(new InteractionErrorResponse(body.code(), body.message()));
  }
}
