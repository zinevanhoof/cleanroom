package com.zinevanhoof.cleanroom.web;

import com.zinevanhoof.cleanroom.api.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ApiExceptionHandler {

	@ExceptionHandler
	ResponseEntity<ErrorResponse> handle(ApiException e) {
		return ResponseEntity.status(e.status()).body(new ErrorResponse(e.code(), e.getMessage()));
	}

	@ExceptionHandler
	ResponseEntity<ErrorResponse> handle(MethodArgumentNotValidException e) {
		String message = e.getBindingResult().getFieldErrors().stream()
			.map(error -> error.getField() + " " + error.getDefaultMessage())
			.findFirst()
			.orElse("Invalid request");
		return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse("invalid_request", message));
	}

}
