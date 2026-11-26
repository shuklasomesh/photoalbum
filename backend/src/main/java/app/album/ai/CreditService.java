package app.album.ai;

import app.album.common.ApiException;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Append-only credit ledger. Balance = sum(amount). A job reserves (negative), then either commits
 * (a zero-amount settlement marker) or is refunded (positive). The database forbids updates/deletes
 * and allows only one reserve and one settlement per job.
 */
@Service
public class CreditService {
    private final JdbcClient jdbc;
    private final int freeGrant;

    public CreditService(JdbcClient jdbc, @Value("${app.ai.free-credits}") int freeGrant) {
        this.jdbc = jdbc; this.freeGrant = freeGrant;
    }

    /** Must be called inside a transaction. Serializes per user so two taps cannot overspend. */
    public void lockUser(UUID userId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(?))").param("credits:" + userId).query(Object.class).list();
        int rows = jdbc.sql("SELECT count(*) FROM credit_ledger WHERE user_id = ?").param(userId).query(Integer.class).single();
        if (rows == 0 && freeGrant > 0) {
            jdbc.sql("INSERT INTO credit_ledger (user_id, kind, amount, note) VALUES (?, 'grant', ?, 'welcome credits')")
                .params(userId, freeGrant).update();
        }
    }

    public int balance(UUID userId) {
        Integer b = jdbc.sql("SELECT COALESCE(sum(amount), 0)::int FROM credit_ledger WHERE user_id = ?").param(userId).query(Integer.class).single();
        int rows = jdbc.sql("SELECT count(*) FROM credit_ledger WHERE user_id = ?").param(userId).query(Integer.class).single();
        return rows == 0 ? freeGrant : b;
    }

    /** Inside the caller's transaction, after lockUser. */
    public void reserve(UUID userId, UUID jobId, int amount) {
        if (balance(userId) < amount) {
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED, "no_credits", "You have no AI credits left");
        }
        jdbc.sql("INSERT INTO credit_ledger (user_id, kind, amount, job_id) VALUES (?, 'reserve', ?, ?)").params(userId, -amount, jobId).update();
    }

    public void commit(UUID userId, UUID jobId) {
        jdbc.sql("INSERT INTO credit_ledger (user_id, kind, amount, job_id) VALUES (?, 'commit', 0, ?) ON CONFLICT DO NOTHING")
            .params(userId, jobId).update();
    }

    public void refund(UUID userId, UUID jobId, int amount, String why) {
        jdbc.sql("INSERT INTO credit_ledger (user_id, kind, amount, job_id, note) VALUES (?, 'refund', ?, ?, ?) ON CONFLICT DO NOTHING")
            .params(userId, amount, jobId, why).update();
    }
}
