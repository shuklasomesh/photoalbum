package app.album.ai;

import app.album.common.ApiException;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Picks a provider per task: global kill switch, then the configured preference order. */
@Component
public class ProviderRouter {
    private final Map<String, EditProvider> byName;
    private final boolean enabled;
    private final Map<String, List<String>> order;

    public ProviderRouter(List<EditProvider> providers, @Value("${app.ai.enabled}") boolean enabled,
                          @Value("${app.ai.route.remove}") List<String> remove,
                          @Value("${app.ai.route.cutout}") List<String> cutout) {
        this.byName = providers.stream().collect(java.util.stream.Collectors.toMap(EditProvider::name, p -> p));
        this.enabled = enabled;
        this.order = Map.of("remove", remove, "cutout", cutout);
    }

    public boolean enabled() { return enabled; }

    public EditProvider pick(String task) {
        if (!enabled) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ai_disabled", "AI editing is paused right now");
        for (String name : order.getOrDefault(task, List.of())) {
            EditProvider p = byName.get(name);
            if (p != null && p.supports(task)) return p;
        }
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "no_provider", "No AI provider available for " + task);
    }

    public EditProvider byName(String name) { return byName.get(name); }
}
