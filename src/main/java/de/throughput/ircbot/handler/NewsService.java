package de.throughput.ircbot.handler;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.file.Files;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
public class NewsService {
    private static final Logger LOG = LoggerFactory.getLogger(NewsService.class);
    private static final int MAX_PER_FEED = 6;
    private static final int MAX_PER_SOURCE = 10;
    private static final int MAX_ARTICLES = 80;
    private static final Comparator<NewsArticle> NEWEST = Comparator.comparing(NewsArticle::publishedAt).reversed();
    private final Path cachePath;
    private final Clock clock;
    private final List<FeedEntry> feeds;
    private final FeedFetcher fetcher;
    private final Duration collectionTimeout;
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private CacheSnapshot snapshot;

    @Autowired
    public NewsService(@Value("${news.cache.path:}") String cachePath) {
        this(cachePath == null || cachePath.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "news.cache") : Path.of(cachePath),
                Clock.systemUTC(), configuredFeeds(), NewsService::fetchHttp);
    }

    NewsService(Path cachePath, Clock clock, List<FeedEntry> feeds, FeedFetcher fetcher) {
        this(cachePath, clock, feeds, fetcher, Duration.ofSeconds(15));
    }

    NewsService(Path cachePath, Clock clock, List<FeedEntry> feeds, FeedFetcher fetcher, Duration collectionTimeout) {
        this.cachePath = cachePath;
        this.clock = clock;
        this.feeds = List.copyOf(feeds);
        this.fetcher = fetcher;
        this.collectionTimeout = collectionTimeout;
    }

    public synchronized List<NewsArticle> getArticles() {
        if (snapshot == null && Files.exists(cachePath)) {
            try {
                snapshot = mapper.readValue(Files.readString(cachePath), CacheSnapshot.class);
            } catch (Exception e) {
                LOG.warn("Ignoring unreadable or legacy news cache {}: {}", cachePath, e.toString());
            }
        }
        if (snapshot != null && snapshot.version() == 1 && snapshot.fetchedAt() != null
                && !snapshot.fetchedAt().isAfter(clock.instant())
                && snapshot.fetchedAt().plus(Duration.ofHours(1)).isAfter(clock.instant())
                && snapshot.articles() != null && !snapshot.articles().isEmpty()) {
            var usable = selectFairly(snapshot.articles().stream().filter(a -> a != null
                    && a.publishedAt() != null && !a.publishedAt().isAfter(clock.instant())
                    && !a.publishedAt().isBefore(clock.instant().minus(Duration.ofHours(48)))
                    && a.title() != null && !a.title().isBlank() && a.source() != null && !a.source().isBlank()
                    && a.category() != null && !a.category().isBlank() && normalizeUrl(a.url()) != null)
                    .map(a -> article(a.source(), a.category(), a.title(), a.description(), a.publishedAt(), normalizeUrl(a.url()))).toList());
            LOG.info("News cache: kept={}, rejected={} (rolling previous 48h)", usable.size(), snapshot.articles().size() - usable.size());
            if (!usable.isEmpty()) return usable;
        }
        if (snapshot != null) LOG.info("Ignoring expired, unsupported or empty news cache {}", cachePath);
        snapshot = null;
        var selected = selectFairly(fetchAll());
        if (!selected.isEmpty()) {
            snapshot = new CacheSnapshot(1, clock.instant(), selected);
            try {
                Files.writeString(cachePath, mapper.writeValueAsString(snapshot));
            } catch (Exception e) {
                LOG.warn("Cannot write news cache {}: {}", cachePath, e.toString());
            }
        }
        return selected;
    }

    private record CacheSnapshot(int version, Instant fetchedAt, List<NewsArticle> articles) { }

    private List<NewsArticle> fetchAll() {
        if (feeds.isEmpty()) return List.of();
        var executor = Executors.newFixedThreadPool(Math.min(8, feeds.size()), task -> {
            Thread worker = new Thread(task, "news-feed");
            worker.setDaemon(true);
            return worker;
        });
        List<NewsArticle> articles = new ArrayList<>();
        try {
            List<Callable<List<NewsArticle>>> tasks = feeds.stream()
                    .<Callable<List<NewsArticle>>>map(feed -> () -> collect(feed)).toList();
            var results = executor.invokeAll(tasks, collectionTimeout.toMillis(), TimeUnit.MILLISECONDS);
            for (int i = 0; i < results.size(); i++) {
                var result = results.get(i);
                if (result.isCancelled()) LOG.warn("News feed exceeded collection deadline: {}", feeds.get(i).feed_url());
                else {
                    try { articles.addAll(result.get()); }
                    catch (ExecutionException e) { LOG.warn("News feed worker failed: {}", feeds.get(i).feed_url(), e.getCause()); }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("News collection interrupted");
        } finally {
            // Never wait for uncooperative networking/DNS after the overall deadline.
            executor.shutdownNow();
        }
        LOG.info("News collection: feeds={}, candidateArticles={} (previous 48h)", feeds.size(), articles.size());
        return articles;
    }

    static byte[] fetchHttp(String url) throws IOException {
        final int maxBytes = 2 * 1024 * 1024;
        String current = url;
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        for (int redirect = 0; redirect <= 3; redirect++) {
            if (normalizeUrl(current) == null) throw new IOException("Only HTTP(S) feed URLs are allowed");
            var connection = (HttpURLConnection) URI.create(current).toURL().openConnection();
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(4000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "java.de-ircbot/1.0 (RSS reader)");
            connection.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml");
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Redirect without Location");
                    current = URI.create(current).resolve(location).toString();
                    continue;
                }
                if (status < 200 || status >= 300) throw new IOException("HTTP " + status);
                if (connection.getContentLengthLong() > maxBytes) throw new IOException("Feed exceeds 2 MiB body limit");
                try (var input = connection.getInputStream(); var output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline) throw new IOException("Feed read deadline exceeded");
                        if (output.size() + read > maxBytes) throw new IOException("Feed exceeds 2 MiB body limit");
                        output.write(buffer, 0, read);
                    }
                    return output.toByteArray();
                }
            } finally { connection.disconnect(); }
        }
        throw new IOException("Too many feed redirects");
    }

    private List<NewsArticle> collect(FeedEntry feed) {
        List<NewsArticle> articles = new ArrayList<>();
        if (normalizeUrl(feed.feed_url()) == null) {
            LOG.warn("Skipping non-HTTP(S) news feed: {}", feed.feed_url());
            return List.of();
        }
        try (var reader = new XmlReader(new ByteArrayInputStream(fetcher.fetch(feed.feed_url())))) {
            var parsed = new SyndFeedInput().build(reader);
            int undated = 0, future = 0, old = 0, invalid = 0;
            for (var entry : parsed.getEntries()) {
                if (entry.getPublishedDate() == null) { undated++; continue; }
                var publishedAt = entry.getPublishedDate().toInstant();
                if (publishedAt.isAfter(clock.instant())) { future++; continue; }
                if (publishedAt.isBefore(clock.instant().minus(Duration.ofHours(48)))) { old++; continue; }
                String url = normalizeUrl(entry.getLink());
                String title = text(entry.getTitle());
                if (url == null || title.isBlank()) { invalid++; continue; }
                String description = entry.getDescription() == null ? "" : text(entry.getDescription().getValue());
                articles.add(article(feed.title(), feed.category(), title, description, publishedAt, url));
            }
            LOG.info("News feed {}: entries={}, undated={}, future={}, olderThan48h={}, invalid={}",
                    feed.feed_url(), parsed.getEntries().size(), undated, future, old, invalid);
        } catch (Exception e) {
            LOG.warn("News feed failed: {} ({})", feed.feed_url(), e.toString());
        }
        articles.sort(NEWEST);
        return deduplicate(articles).stream().limit(MAX_PER_FEED).toList();
    }

    private static NewsArticle article(String source, String category, String title, String description, Instant publishedAt, String url) {
        String cleanDescription = text(description);
        return new NewsArticle(UUID.nameUUIDFromBytes(url.getBytes(StandardCharsets.UTF_8)).toString(),
                source, category, text(title), cleanDescription.substring(0, Math.min(cleanDescription.length(), 600)), publishedAt, url);
    }

    private static List<NewsArticle> deduplicate(List<NewsArticle> articles) {
        List<NewsArticle> unique = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        for (var article : articles) {
            if (seenUrls.add(article.url()) && unique.stream().noneMatch(prior -> sameHeadline(prior.title(), article.title()))) unique.add(article);
        }
        return List.copyOf(unique);
    }

    private static List<NewsArticle> selectFairly(List<NewsArticle> articles) {
        // Round-robin categories rather than filling the snapshot from general feeds first.
        var categories = new TreeMap<String, ArrayDeque<NewsArticle>>(
                Comparator.comparing((String c) -> c.equals("general")).thenComparing(c -> c));
        articles.stream().sorted(NEWEST).forEach(a -> categories.computeIfAbsent(a.category(), k -> new ArrayDeque<>()).add(a));
        List<NewsArticle> selected = new ArrayList<>();
        Map<String, Integer> sourceCounts = new HashMap<>();
        Set<String> seenUrls = new HashSet<>();
        boolean progress;
        do {
            progress = false;
            for (var queue : categories.values()) {
                while (!queue.isEmpty() && selected.size() < MAX_ARTICLES) {
                    var article = queue.remove();
                    if (sourceCounts.getOrDefault(article.source(), 0) >= MAX_PER_SOURCE) continue;
                    if (!seenUrls.add(article.url()) || selected.stream().anyMatch(a -> sameHeadline(a.title(), article.title()))) continue;
                    selected.add(article);
                    sourceCounts.merge(article.source(), 1, Integer::sum);
                    progress = true;
                    break;
                }
            }
        } while (progress && selected.size() < MAX_ARTICLES);
        selected.sort(NEWEST);
        return List.copyOf(selected);
    }

    private static String normalizeUrl(String value) {
        try {
            var uri = URI.create(value).normalize();
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if ((!scheme.equals("http") && !scheme.equals("https")) || uri.getHost() == null || uri.getUserInfo() != null) return null;
            int port = uri.getPort();
            if ((scheme.equals("http") && port == 80) || (scheme.equals("https") && port == 443)) port = -1;
            String query = uri.getRawQuery();
            if (query != null) {
                query = Arrays.stream(query.split("&"))
                        .filter(part -> {
                            String key = URLDecoder.decode(part.split("=", 2)[0], StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                            return !key.startsWith("utm_") && !Set.of("fbclid", "gclid", "dclid", "msclkid", "mc_cid", "mc_eid", "igshid").contains(key);
                        }).collect(Collectors.joining("&"));
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getRawPath();
            return scheme + "://" + host + (port == -1 ? "" : ":" + port)
                    + (path == null || path.isEmpty() ? "/" : path)
                    + (query == null || query.isEmpty() ? "" : "?" + query);
        } catch (RuntimeException e) { return null; }
    }

    private static boolean sameHeadline(String left, String right) {
        String a = headline(left), b = headline(right);
        if (a.equals(b)) return true;
        // Only ignore punctuation in long headlines; preserve every word and digit.
        // Do not merge merely topical or translated stories, or changed numbers.
        return a.length() >= 32 && b.length() >= 32
                && a.replaceAll("[^\\p{L}\\p{N}]+", " ").strip()
                .equals(b.replaceAll("[^\\p{L}\\p{N}]+", " ").strip());
    }

    private static String headline(String title) {
        return Normalizer.normalize(title, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    private static String text(String html) {
        return html == null ? "" : Jsoup.parse(html).text().strip();
    }

    private static List<FeedEntry> configuredFeeds() {
        try (var input = NewsService.class.getResourceAsStream("/config/rss-feeds.json")) {
            return new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                    .readValue(input, FeedsConfig.class).feeds();
        } catch (Exception e) {
            LOG.error("Cannot read news feed configuration", e);
            return List.of();
        }
    }
}

record FeedEntry(String title, String category, String feed_url) { }
record FeedsConfig(List<FeedEntry> feeds) { }
@FunctionalInterface
interface FeedFetcher {
    byte[] fetch(String url) throws Exception;
}
