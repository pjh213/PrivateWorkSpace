package com.pjh213.privateworkspace.global;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	@Override
	protected ResponseEntity<Object> createResponseEntity(Object body, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		return failure(status, headers);
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<Object> handleUnexpected(Exception exception) {
		if (exception instanceof ErrorResponse error) {
			return failure(error.getStatusCode(), error.getHeaders());
		}
		log.error("Unhandled API exception", exception);
		return failure(HttpStatus.INTERNAL_SERVER_ERROR, HttpHeaders.EMPTY);
	}

	private ResponseEntity<Object> failure(HttpStatusCode status, HttpHeaders headers) {
		HttpStatus knownStatus = HttpStatus.resolve(status.value());
		String code = knownStatus != null ? knownStatus.name() : "HTTP_" + status.value();
		return new ResponseEntity<>(ApiResponse.failure(code), headers, status);
	}
}
