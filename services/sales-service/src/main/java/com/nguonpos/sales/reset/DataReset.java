package com.nguonpos.sales.reset;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * When the data was last erased (deploy/vps/reset-data.sh). Records made
 * before it, arriving afterwards from a till or a browser that kept them, are
 * left out: they belong to the erased data (old gates, old cashiers).
 */
@Component
public class DataReset {

    private static final long CACHE_MS = 30_000;

    private final JdbcTemplate jdbc;
    private volatile Instant resetAt;
    private volatile long readAt;

    public DataReset(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** True when {@code at} is before the last reset. Unknown times are never left out. */
    public boolean before(Instant at) {
        if (at == null) return false;
        Instant r = resetAt();
        return r != null && at.isBefore(r);
    }

    private Instant resetAt() {
        long now = System.currentTimeMillis();
        if (now - readAt > CACHE_MS) {
            List<Timestamp> v = jdbc.queryForList("SELECT reset_at FROM sales.data_reset WHERE id = 1", Timestamp.class);
            resetAt = v.isEmpty() ? null : v.get(0).toInstant();
            readAt = now;
        }
        return resetAt;
    }
}
