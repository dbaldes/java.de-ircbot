package de.throughput.ircbot.handler;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;

class NewsServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    @TempDir Path tempDirectory;

    @Test
    void collectsStructuredDatedRssArticles() throws Exception {
        NewsService service = service("rss.xml");
        var articles = service.getArticles();
        assertThat(articles).hasSize(1);
        var article = articles.get(0);
        assertThat(article.source()).isEqualTo("Fixture News");
        assertThat(article.category()).isEqualTo("science");
        assertThat(article.title()).isEqualTo("A new discovery & its implications");
        assertThat(article.description()).isEqualTo("Clean summary.");
        assertThat(article.publishedAt()).isEqualTo(Instant.parse("2026-12-03T10:00:00Z"));
        assertThat(article.url()).isEqualTo("https://example.org/story");
        assertThat(article.id()).isNotBlank();
    }

    @Test
    void excludesUndatedFutureAndOlderThan48HoursButKeepsYesterday() {
        assertThat(service("dates.xml").getArticles()).extracting(NewsArticle::title)
                .containsExactly("Recent", "Yesterday", "Boundary");
    }

    @Test
    void usesAtomPublishedDateNotUpdatedDate() {
        var articles = service("atom.xml").getArticles();
        assertThat(articles).hasSize(1);
        assertThat(articles.get(0).publishedAt()).isEqualTo(NOW.minusSeconds(3600));
        assertThat(articles.get(0).title()).isEqualTo("Atom article");
    }

    @Test
    void normalizesUrlsAndDeduplicatesConservatively() {
        var xml = rss(
                item("Café research team announces remarkable new discovery", "HTTPS://Example.org:443/a/../story?utm_source=rss&amp;id=7#top", NOW),
                item("Different headline at the same canonical URL", "https://example.org/story?id=7&amp;fbclid=tracking", NOW),
                item("Cafe\u0301 research team announces remarkable new discovery", "https://example.org/duplicate", NOW),
                item("Café research team announces remarkable new discovery!", "https://example.org/near", NOW),
                item("Research team announces 10 new discoveries", "https://example.org/numbers10", NOW),
                item("Research team announces 11 new discoveries", "https://example.org/numbers11", NOW),
                item("Distinct functional query", "https://example.org/story?id=8", NOW));
        var articles = serviceXml(xml).getArticles();
        assertThat(articles).hasSize(4);
        assertThat(articles).extracting(NewsArticle::url).contains("https://example.org/story?id=7", "https://example.org/story?id=8");
        assertThat(articles).extracting(NewsArticle::id).doesNotHaveDuplicates();
        assertThat(serviceXml(xml).getArticles()).isEqualTo(articles);
    }

    @Test
    void rejectsNonHttpArticleUrlsAndEmptyHeadlines() {
        var articles = serviceXml(rss(item("Unsafe", "file:///etc/passwd", NOW),
                item("Unsafe again", "javascript:alert(1)", NOW), item("", "https://example.org/blank", NOW),
                item("Safe", "https://example.org/safe", NOW))).getArticles();
        assertThat(articles).extracting(NewsArticle::title).containsExactly("Safe");
    }

    @Test
    void sortsAndFiltersBeforeSixArticleFeedLimit() {
        String[] items = new String[20];
        for (int i = 0; i < 20; i++) items[i] = item("Story " + i, "https://example.org/" + i, NOW.minusSeconds((20 - i) * 60L));
        var articles = serviceXml(rss(items)).getArticles();
        assertThat(articles).hasSize(6);
        assertThat(articles).extracting(NewsArticle::title).containsExactly("Story 19", "Story 18", "Story 17", "Story 16", "Story 15", "Story 14");
    }

    @Test
    void boundsDescriptionsTo600Characters() {
        String xml = rss(item("Long summary", "https://example.org/long", NOW).replace("</item>",
                "<description><![CDATA[<p>" + "x".repeat(900) + "</p>]]></description></item>"));
        assertThat(serviceXml(xml).getArticles().get(0).description()).hasSize(600);
    }

    @Test
    void fairlyRepresentsCategoriesWithTenPerSourceAndEightyOverall() {
        var feeds = new java.util.ArrayList<FeedEntry>();
        for (int i = 0; i < 30; i++) feeds.add(new FeedEntry("Source " + i, "general", "https://example.org/feed/" + i));
        for (int i = 0; i < 8; i++) feeds.add(new FeedEntry("Subject source", "subject" + i, "https://example.org/subject/" + i));
        NewsService service = new NewsService(tempDirectory.resolve("news.json"), CLOCK, feeds, url -> {
            String[] items = new String[12];
            for (int i = 0; i < 12; i++) items[i] = item("Story " + url + " " + i, url + "/" + i, NOW.minusSeconds(i));
            return rss(items).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        });
        var articles = service.getArticles();
        assertThat(articles).hasSize(80);
        for (int i = 0; i < 8; i++) {
            String category = "subject" + i;
            assertThat(articles).anyMatch(a -> a.category().equals(category));
        }
        assertThat(articles.stream().collect(java.util.stream.Collectors.groupingBy(NewsArticle::source,
                java.util.stream.Collectors.counting())).values()).allMatch(count -> count <= 10);
        assertThat(articles).extracting(NewsArticle::id).doesNotHaveDuplicates();
    }

    @Test
    void persistsVersionedSnapshotAndReusesItAcrossInstances() throws Exception {
        Path path = tempDirectory.resolve("news.json");
        var expected = service("rss.xml").getArticles();
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(Files.readString(path));
        assertThat(json.path("version").asInt()).isEqualTo(1);
        assertThat(json.path("fetchedAt").asText()).isEqualTo(NOW.toString());
        var restarted = new NewsService(path, CLOCK, List.of(), url -> { throw new AssertionError("Fresh cache must not fetch"); });
        assertThat(restarted.getArticles()).isEqualTo(expected);
    }

    @Test
    void expiresUsingFetchedAtEvenWhenMtimeWasTouched() throws Exception {
        service("rss.xml").getArticles();
        Path path = tempDirectory.resolve("news.json");
        Files.setLastModifiedTime(path, java.nio.file.attribute.FileTime.from(NOW.plusSeconds(7200)));
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var expired = new NewsService(path, Clock.offset(CLOCK, java.time.Duration.ofHours(1)),
                List.of(new FeedEntry("Fixture", "science", "https://example.org/feed")), url -> {
                    calls.incrementAndGet(); return rss(item("Refreshed", "https://example.org/new", NOW)).getBytes();
                });
        assertThat(expired.getArticles()).extracting(NewsArticle::title).containsExactly("Refreshed");
        assertThat(calls).hasValue(1);
    }

    @Test
    void ignoresLegacyMalformedAndFutureDatedCaches() throws Exception {
        Path path = tempDirectory.resolve("news.json");
        for (String invalid : List.of("old plain text news", "{broken", "{\"version\":999}",
                "{\"version\":1,\"fetchedAt\":\"2027-01-01T00:00:00Z\",\"articles\":[]}")) {
            Files.writeString(path, invalid);
            assertThat(service("rss.xml").getArticles()).hasSize(1);
        }
    }

    @Test
    void refiltersCachedArticlesAsTheyCross48HourBoundary() {
        service("dates.xml").getArticles();
        var later = new NewsService(tempDirectory.resolve("news.json"), Clock.offset(CLOCK, java.time.Duration.ofMinutes(30)),
                List.of(), url -> { throw new AssertionError("Fresh cache must not fetch"); });
        assertThat(later.getArticles()).extracting(NewsArticle::title).containsExactly("Recent", "Yesterday");
    }

    @Test
    void cacheIoFailureStillReturnsFetchedArticles() throws Exception {
        var service = new NewsService(tempDirectory, CLOCK,
                List.of(new FeedEntry("Fixture", "science", "https://example.org/feed")),
                url -> NewsServiceTest.class.getResourceAsStream("/news/rss.xml").readAllBytes());
        assertThat(service.getArticles()).hasSize(1);
        assertThat(service.getArticles()).hasSize(1);
    }

    @Test
    void emptyOrAllFailedFeedsDoNotWriteFreshEmptyCache() {
        for (FeedFetcher fetcher : List.<FeedFetcher>of(url -> rss().getBytes(), url -> { throw new java.io.IOException("offline"); })) {
            var service = new NewsService(tempDirectory.resolve("empty.json"), CLOCK,
                    List.of(new FeedEntry("Fixture", "science", "https://example.org/feed")), fetcher);
            assertThat(service.getArticles()).isEmpty();
            assertThat(tempDirectory.resolve("empty.json")).doesNotExist();
        }
    }

    @Test
    void isolatesFailuresAndRejectsNonHttpFeedsBeforeFetching() {
        var called = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var service = new NewsService(tempDirectory.resolve("news.json"), CLOCK, List.of(
                new FeedEntry("Failed", "general", "https://example.org/failure"),
                new FeedEntry("Invalid", "general", "file:///not-a-feed"),
                new FeedEntry("Working", "science", "https://example.org/working")), url -> {
                    called.add(url);
                    if (url.endsWith("failure")) throw new java.io.IOException("feed down");
                    return NewsServiceTest.class.getResourceAsStream("/news/rss.xml").readAllBytes();
                });
        assertThat(service.getArticles()).hasSize(1).allMatch(a -> a.source().equals("Working"));
        assertThat(called).doesNotContain("file:///not-a-feed");
    }

    @Test
    void coldCollectionHasOverallDeadlineEvenWithStuckFeed() {
        var service = new NewsService(tempDirectory.resolve("news.json"), CLOCK, List.of(
                new FeedEntry("Stuck", "general", "https://example.org/stuck"),
                new FeedEntry("Working", "science", "https://example.org/working")), url -> {
                    if (url.endsWith("stuck")) Thread.sleep(30_000);
                    return NewsServiceTest.class.getResourceAsStream("/news/rss.xml").readAllBytes();
                }, java.time.Duration.ofMillis(200));
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> assertThat(service.getArticles()).hasSize(1));
    }

    @Test
    void realHttpTransportReadsFixtureAndRejectsOversizedBodyAndUnsafeRedirect() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rss", exchange -> {
            byte[] body = NewsServiceTest.class.getResourceAsStream("/news/rss.xml").readAllBytes();
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.createContext("/big", exchange -> {
            exchange.sendResponseHeaders(200, 2 * 1024 * 1024 + 1);
            try (var out = exchange.getResponseBody()) { out.write(new byte[2 * 1024 * 1024 + 1]); }
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "file:///not-allowed");
            exchange.sendResponseHeaders(302, -1); exchange.close();
        });
        server.start();
        try {
            String root = "http://127.0.0.1:" + server.getAddress().getPort();
            var service = new NewsService(tempDirectory.resolve("news.json"), CLOCK,
                    List.of(new FeedEntry("Local", "science", root + "/rss")), NewsService::fetchHttp);
            assertThat(service.getArticles()).hasSize(1);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> NewsService.fetchHttp(root + "/big")).isInstanceOf(java.io.IOException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> NewsService.fetchHttp(root + "/redirect")).isInstanceOf(java.io.IOException.class);
        } finally { server.stop(0); }
    }

    @Test
    void validatesAndBoundsDiskCacheArticlesRatherThanTrustingSerializedIds() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        Path path = tempDirectory.resolve("news.json");
        var cached = mapper.createObjectNode();
        cached.put("version", 1).put("fetchedAt", NOW.toString());
        var articles = cached.putArray("articles");
        articles.addNull();
        for (int i = 0; i < 2; i++) {
            articles.addObject().put("id", "duplicate-untrusted-id").put("source", "Fixture").put("category", "science")
                    .put("title", "Cache story " + i).put("description", "x".repeat(900))
                    .put("publishedAt", NOW.toString()).put("url", "https://example.org/" + i + "?utm_source=rss#top");
        }
        Files.writeString(path, mapper.writeValueAsString(cached));
        var service = new NewsService(path, CLOCK, List.of(), url -> { throw new AssertionError("No fetch"); });
        assertThat(service.getArticles()).hasSize(2).allSatisfy(a -> {
            assertThat(a.description()).hasSize(600);
            assertThat(a.url()).doesNotContain("utm_", "#");
        });
        assertThat(service.getArticles()).extracting(NewsArticle::id).doesNotHaveDuplicates();
    }


    private NewsService serviceXml(String xml) {
        return new NewsService(tempDirectory.resolve("news.json"), CLOCK,
                List.of(new FeedEntry("Fixture News", "science", "https://example.org/feed")),
                url -> xml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String rss(String... items) {
        return "<rss version=\"2.0\"><channel><title>Fixture</title><link>https://example.org</link><description>Fixture</description>"
                + String.join("", items) + "</channel></rss>";
    }

    private static String item(String title, String url, Instant published) {
        return "<item><title>" + title + "</title><link>" + url + "</link><pubDate>"
                + java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(published.atZone(ZoneOffset.UTC))
                + "</pubDate></item>";
    }

    private NewsService service(String fixture) {
        return new NewsService(tempDirectory.resolve("news.json"), CLOCK,
                List.of(new FeedEntry("Fixture News", "science", "https://example.org/feed")),
                url -> NewsServiceTest.class.getResourceAsStream("/news/" + fixture).readAllBytes());
    }
}
