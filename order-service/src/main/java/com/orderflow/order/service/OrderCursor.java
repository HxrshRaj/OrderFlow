package com.orderflow.order.service;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;

/** Position in a newest-first order listing: the sort key of the last order already returned. */
public record OrderCursor(Instant createdAt, long id) {

    public String encode() {
        String raw = createdAt + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws IllegalArgumentException (a 400 for the caller) if this is not a cursor we issued */
    public static OrderCursor decode(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
            if (parts.length != 2) {
                throw new IllegalArgumentException("expected two parts");
            }
            return new OrderCursor(Instant.parse(parts[0]), Long.parseLong(parts[1]));
        } catch (IllegalArgumentException | DateTimeException malformed) {
            throw new IllegalArgumentException("cursor is not valid; use nextCursor from a previous page");
        }
    }
}
