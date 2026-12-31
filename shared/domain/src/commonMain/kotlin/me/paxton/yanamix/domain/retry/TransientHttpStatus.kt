package me.paxton.yanamix.domain.retry

/**
 * Shared transient HTTP status classification across datasource mapping,
 * content partition retry eligibility, and offline sync replay.
 *
 * HTTP 408 (Request Timeout), HTTP 429 (Too Many Requests), and 5xx server errors
 * represent transient failures eligible for backoff retry.
 */
fun Int.isTransientHttpStatus(): Boolean =
    this == 408 || this == 429 || this in 500..599
