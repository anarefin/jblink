package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.model.EventPage;
import com.jblink.ledger.web.dto.response.EventPageResponse;
import com.jblink.ledger.web.dto.response.LedgerEventResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The event feed (jledger 10, Q13, D-110.1), the replacement for webhooks: {@code GET
 * /events?after=<seq>&limit=&type=} returns the ledger's events with {@code seq > after}, in seq
 * order, and {@code next_cursor}. {@code after} defaults to 0, {@code limit} to 20 (1 to 100, as
 * every list), and {@code type} filters by event type. Needs {@code events:read}.
 */
@RestController
public class EventController {

  static final String INVALID_AFTER = "Invalid after value";
  static final String INVALID_LIMIT = "Invalid limit value";
  static final String INVALID_TYPE = "Invalid type value";

  private final LedgerEventService events;

  public EventController(LedgerEventService events) {
    this.events = events;
  }

  @GetMapping("/events")
  public ResponseEntity<EventPageResponse> events(
      @RequestParam(name = "after", required = false) @Nullable String after,
      @RequestParam(name = "limit", required = false) @Nullable String limit,
      @RequestParam(name = "type", required = false) @Nullable String type) {
    long cursor = number(after, 0, 0, Long.MAX_VALUE, INVALID_AFTER);
    int size =
        (int)
            number(
                limit,
                LedgerEventService.DEFAULT_LIMIT,
                1,
                LedgerEventService.MAX_LIMIT,
                INVALID_LIMIT);
    if (type != null && type.isBlank()) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, INVALID_TYPE);
    }
    EventPage page = events.feed(cursor, size, type == null ? null : type.trim());
    return ResponseEntity.ok(
        new EventPageResponse(
            page.events().stream()
                .map(e ->
                    new LedgerEventResponse(
                        e.seq(),
                        e.eventId(),
                        e.type(),
                        e.aggregateType(),
                        e.aggregateId(),
                        e.payload(),
                        e.occurredAt()))
                .toList(),
            page.nextCursor()));
  }

  private static long number(
      @Nullable String value, long fallback, long min, long max, String message) {
    if (value == null) {
      return fallback;
    }
    try {
      long n = Long.parseLong(value.trim());
      if (n >= min && n <= max) {
        return n;
      }
    } catch (NumberFormatException e) {
      // falls through to the validation error
    }
    throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, message);
  }
}
