package app.album.events;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** First-party instrumentation. Writes to the events table; no third-party SDKs. */
@Component
public class EventLogger {
    private final JdbcClient jdbc;

    public EventLogger(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** propsJson must be a JSON object string built from non-personal values. */
    public void log(String name, UUID albumId, String actorRef, String propsJson) {
        jdbc.sql("INSERT INTO events (name, album_id, actor_ref, props) VALUES (?, ?, ?, ?::jsonb)")
            .params(name, albumId, actorRef, propsJson == null ? "{}" : propsJson)
            .update();
    }
}
