package com.pawcycle.backend.catalog.engagement.api;

import com.pawcycle.backend.catalog.engagement.application.ProductEngagementException;
import com.pawcycle.backend.common.error.ApiErrorResponse;
import com.pawcycle.backend.common.error.UnexpectedErrors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(
    assignableTypes = {
      ProductReviewController.class,
      ProductQuestionController.class,
      AdminProductEngagementController.class
    })
public class ProductEngagementExceptionHandler {
  private static final Logger log =
      LoggerFactory.getLogger(ProductEngagementExceptionHandler.class);

  @ExceptionHandler(ProductEngagementException.class)
  ResponseEntity<ApiErrorResponse> engagement(ProductEngagementException exception) {
    return ResponseEntity.status(exception.status())
        .body(ApiErrorResponse.withoutFieldErrors(exception.code(), exception.getMessage()));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ApiErrorResponse> unexpected(Exception exception) throws Exception {
    return UnexpectedErrors.internalError(log, "product-engagement", exception);
  }
}
