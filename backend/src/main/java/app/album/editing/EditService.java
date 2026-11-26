package app.album.editing;

import app.album.common.ApiException;
import app.album.events.EventLogger;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EditService {
    public record Version(UUID id, UUID parentId, OffsetDateTime createdAt) {}
    public record State(UUID headId, JsonNode ops, boolean canUndo, boolean canRedo, int versionCount) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final EventLogger events;
    private final ObjectMapper json = new ObjectMapper();

    public EditService(JdbcClient jdbc, TransactionTemplate tx, EventLogger events) {
        this.jdbc = jdbc; this.tx = tx; this.events = events;
    }

    public State state(UUID assetId) {
        UUID head = head(assetId);
        JsonNode ops = head == null ? json.createArrayNode() : opsOf(head);
        int count = jdbc.sql("SELECT count(*) FROM edit_versions WHERE asset_id = ?").param(assetId).query(Integer.class).single();
        return new State(head, ops, head != null, redoTarget(assetId, head).isPresent(), count);
    }

    /**
     * Saves a new version as a child of the current head. baseHeadId must equal the current head
     * (optimistic concurrency): two tabs editing the same photo cannot silently overwrite each other.
     */
    public State save(UUID assetId, UUID userId, UUID baseHeadId, JsonNode ops) {
        OpValidator.validate(ops);
        validateAiChain(assetId, userId, ops);
        java.util.Set<String> before = aiJobIds(state(assetId).ops());
        tx.executeWithoutResult(s -> {
            lockHead(assetId);
            UUID head = head(assetId);
            if (!java.util.Objects.equals(head, baseHeadId)) {
                throw new ApiException(HttpStatus.CONFLICT, "stale_head", "This photo was edited elsewhere. Reload to continue.");
            }
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO edit_versions (id, asset_id, parent_id, ops, created_by) VALUES (?, ?, ?, ?::jsonb, ?)")
                .params(id, assetId, head, ops.toString(), userId).update();
            setHead(assetId, id);
        });
        events.log("edit_saved", null, userId.toString(), "{\"ops\":" + ops.size() + "}");
        java.util.Set<String> after = aiJobIds(ops);
        for (String j : after) if (!before.contains(j)) events.log("ai_edit_kept", null, userId.toString(), "{\"job\":\"" + j + "\"}");
        for (String j : before) if (!after.contains(j)) events.log("ai_edit_reverted", null, userId.toString(), "{\"job\":\"" + j + "\"}");
        return state(assetId);
    }

    private static java.util.Set<String> aiJobIds(JsonNode ops) {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        if (ops != null) for (JsonNode op : ops) if ("ai".equals(op.path("type").asText())) ids.add(op.get("jobId").asText());
        return ids;
    }

    /**
     * AI nodes must reference succeeded jobs of this user on this photo, and form an unbroken chain:
     * the first input is the original, every next input is the previous frozen output.
     * A forged, failed or reordered AI node is rejected.
     */
    private void validateAiChain(UUID assetId, UUID userId, JsonNode ops) {
        String expected = jdbc.sql("SELECT sha256 FROM assets WHERE id = ?").param(assetId).query(String.class).single();
        for (JsonNode op : ops) {
            if (!"ai".equals(op.path("type").asText())) continue;
            UUID jobId = UUID.fromString(op.get("jobId").asText());
            var row = jdbc.sql("SELECT asset_id, user_id, status, task, input_sha, output_sha FROM ai_jobs WHERE id = ?")
                .param(jobId).query((rs, i) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)})
                .optional().orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "invalid_ops", "unknown AI job"));
            if (!row[0].equals(assetId.toString()) || !row[1].equals(userId.toString()) || !"succeeded".equals(row[2])
                || !row[3].equals(op.get("task").asText())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_ops", "AI job does not belong to this photo");
            }
            if (!row[4].equals(expected)) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_ops", "AI edits are out of order");
            expected = row[5];
        }
    }

    public State undo(UUID assetId) {
        tx.executeWithoutResult(s -> {
            lockHead(assetId);
            UUID head = head(assetId);
            if (head == null) throw new ApiException(HttpStatus.CONFLICT, "nothing_to_undo", "Nothing to undo");
            UUID parent = nullableUuid("SELECT parent_id FROM edit_versions WHERE id = ?", head);
            setHead(assetId, parent);
        });
        return state(assetId);
    }

    public State redo(UUID assetId) {
        tx.executeWithoutResult(s -> {
            lockHead(assetId);
            UUID head = head(assetId);
            UUID next = redoTarget(assetId, head)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "nothing_to_redo", "Nothing to redo"));
            setHead(assetId, next);
        });
        return state(assetId);
    }

    /** Back to the untouched original. History is kept, so this is itself undoable via redo. */
    public State revert(UUID assetId) {
        tx.executeWithoutResult(s -> { lockHead(assetId); setHead(assetId, null); });
        return state(assetId);
    }

    public List<Version> history(UUID assetId) {
        return jdbc.sql("SELECT id, parent_id, created_at FROM edit_versions WHERE asset_id = ? ORDER BY seq")
            .param(assetId).query(Version.class).list();
    }

    /** Redo follows the most recent child of the head (the branch the user last worked on). */
    private Optional<UUID> redoTarget(UUID assetId, UUID head) {
        String sql = head == null
            ? "SELECT id FROM edit_versions WHERE asset_id = ? AND parent_id IS NULL ORDER BY seq DESC LIMIT 1"
            : "SELECT id FROM edit_versions WHERE asset_id = ? AND parent_id = ? ORDER BY seq DESC LIMIT 1";
        var q = jdbc.sql(sql).param(assetId);
        if (head != null) q = q.param(head);
        return q.query(UUID.class).optional();
    }

    private UUID head(UUID assetId) {
        return nullableUuid("SELECT head_id FROM edit_heads WHERE asset_id = ?", assetId);
    }

    /** Single nullable UUID column; a missing row and a NULL value both mean null. */
    private UUID nullableUuid(String sql, UUID param) {
        List<UUID> rows = jdbc.sql(sql).param(param).query((rs, i) -> (UUID) rs.getObject(1)).list();
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void lockHead(UUID assetId) {
        jdbc.sql("INSERT INTO edit_heads (asset_id, head_id) VALUES (?, NULL) ON CONFLICT (asset_id) DO NOTHING").param(assetId).update();
        jdbc.sql("SELECT asset_id FROM edit_heads WHERE asset_id = ? FOR UPDATE").param(assetId).query(UUID.class).single();
    }

    private void setHead(UUID assetId, UUID headId) {
        jdbc.sql("UPDATE edit_heads SET head_id = ?, updated_at = now() WHERE asset_id = ?").params(headId, assetId).update();
    }

    private JsonNode opsOf(UUID versionId) {
        String raw = jdbc.sql("SELECT ops::text FROM edit_versions WHERE id = ?").param(versionId).query(String.class).single();
        try { return json.readTree(raw); } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
