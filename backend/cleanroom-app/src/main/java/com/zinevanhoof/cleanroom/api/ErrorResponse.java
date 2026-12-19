package com.zinevanhoof.cleanroom.api;

/**
 * The body of every error response.
 *
 * @param error   a stable code the frontend can switch on, e.g. {@code stale_input}
 * @param message a sentence to show the user
 */
public record ErrorResponse(String error, String message) {
}
