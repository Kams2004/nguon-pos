package com.nguonpos.sales.ticket;

import io.jsonwebtoken.Claims;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reprinted tickets, for Rapports and the back office's alerts. */
@RestController
@RequestMapping("/sales/admin/reprints")
@PreAuthorize("hasAnyRole('SUPER_ADMIN', 'COORDINATOR')")
public class ReprintController {

    private final TicketPrints prints;

    public ReprintController(TicketPrints prints) {
        this.prints = prints;
    }

    /** Every reprint in [from, to) (default: the last 24 h; at most 93 days). */
    @GetMapping
    public List<Map<String, Object>> list(@AuthenticationPrincipal Claims claims,
                                          @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to) {
        Instant end = to != null ? to : Instant.now().plusSeconds(60);
        Instant start = from != null ? from : end.minus(Duration.ofDays(1));
        if (Duration.between(start, end).toDays() > 93) start = end.minus(Duration.ofDays(93));
        return prints.reprints(UUID.fromString(claims.get("establishmentId", String.class)), start, end);
    }
}
