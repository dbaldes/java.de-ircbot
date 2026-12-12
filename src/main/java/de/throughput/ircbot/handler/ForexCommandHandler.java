package de.throughput.ircbot.handler;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import de.throughput.ircbot.api.Command;
import de.throughput.ircbot.api.CommandEvent;
import de.throughput.ircbot.api.CommandHandler;
import org.springframework.stereotype.Component;

import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Component
public class ForexCommandHandler implements CommandHandler {

    /** Frankfurter first; the second host serves the same ECB rates in the same format and is only asked when the first fails. */
    private static final List<String> HOSTS = List.of(
            "https://api.frankfurter.dev/v1",
            "https://allratestoday.com/api/compat/frankfurter");

    private static final Command CMD_FX = new Command("fx", "fx <CURRENCYPAIR> [YYYY-MM-DD]  - get currency exchange rates. example: !fx USDEUR 2024-12-15");

    @Override
    public Set<Command> getCommands() {
        return Set.of(CMD_FX);
    }

    @Override
    public boolean onCommand(CommandEvent command) {
        String[] args = command.getArgLine().map(s -> s.split("\\s+")).orElse(new String[0]);
        if (args.length < 1) {
            command.respond(CMD_FX.getUsage());
            return true;
        }

        String pair = args[0].toUpperCase();
        if (pair.length() != 6) {
            command.respond(CMD_FX.getUsage());
            return true;
        }
        String base = pair.substring(0, 3);
        String symbols = pair.substring(3);

        Optional<String> date = args.length > 1 ? Optional.of(args[1]) : Optional.empty();
        String path = String.format("/%s?base=%s&symbols=%s", date.orElse("latest"), base, symbols);

        fetchRates(path, 0)
                .thenAccept(map -> {
                    Map<String, Double> rates = (Map<String, Double>) map.get("rates");
                    if (rates == null || rates.isEmpty()) {
                        command.respond("No rate found.");
                    } else {
                        BigDecimal rate = BigDecimal.valueOf(rates.values().iterator().next());
                        if (date.isPresent()) {
                            command.respond(String.format("1 %s = %.4f %s: on %s", base, rate, symbols, date.get()));
                        } else {
                            command.respond(String.format("1 %s = %.4f %s", base, rate, symbols));
                        }
                    }
                }).exceptionally(ex -> {
                    command.respond("Error retrieving rate.");
                    return null;
                });

        return true;
    }

    /** The JSON from {@code HOSTS[hostIndex] + path}; the next host when the request fails, answers 5xx or isn't JSON. */
    private CompletableFuture<Map<String, Object>> fetchRates(String path, int hostIndex) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(HOSTS.get(hostIndex) + path))
                .header("Accept", "application/json")
                .GET()
                .build();

        CompletableFuture<Map<String, Object>> attempt = HttpClient.newHttpClient()
                .sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> {
                    if (response.statusCode() >= 500) {
                        throw new IllegalStateException("HTTP " + response.statusCode());
                    }
                    Map<String, Object> map = parseJson(response.body());
                    if (map == null) {
                        throw new IllegalStateException("empty response");
                    }
                    return map;
                });
        if (hostIndex + 1 >= HOSTS.size()) {
            return attempt;
        }
        return attempt
                .handle((map, ex) -> ex == null ? CompletableFuture.completedFuture(map) : fetchRates(path, hostIndex + 1))
                .thenCompose(future -> future);
    }

    private Map<String, Object> parseJson(String json) {
        Type mapType = new TypeToken<Map<String, Object>>() {}.getType();
        return new Gson().fromJson(json, mapType);
    }
}
