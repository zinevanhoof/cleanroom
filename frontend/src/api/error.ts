// Mirrors backend `api/ErrorResponse`.

/** The body of every error response. */
export interface ErrorResponse {
  /** A stable code to switch on, e.g. `stale_action`. */
  error: string
  /** A sentence to show the user. */
  message: string
}
