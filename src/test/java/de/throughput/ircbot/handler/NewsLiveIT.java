package de.throughput.ircbot.handler;

import com.openai.client.okhttp.OpenAIOkHttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** Explicit opt-in network checks; never connects to IRC or starts the application. */
@EnabledIfSystemProperty(named = "news.live", matches = "true")
class NewsLiveIT {

    @TempDir
    static Path directory;

    @Test
    void collectsRealDatedArticlesAndReusesTheDiskCache() {
        NewsService news = new NewsService(directory.resolve("articles.json").toString());
        Instant earliest = Instant.now().minus(Duration.ofHours(48));
        var articles = news.getArticles();
        Instant latest = Instant.now();

        assertThat(articles).isNotEmpty();
        assertThat(articles).allSatisfy(article -> {
            assertThat(article.publishedAt()).isAfterOrEqualTo(earliest);
            assertThat(article.publishedAt()).isBeforeOrEqualTo(latest);
        });
        System.out.println("Live articles: " + articles.size());
        System.out.println("By source: " + articles.stream().collect(Collectors.groupingBy(
                NewsArticle::source, java.util.TreeMap::new, Collectors.counting())));
        System.out.println("By subject: " + articles.stream().collect(Collectors.groupingBy(
                NewsArticle::category, java.util.TreeMap::new, Collectors.counting())));
        var fromDisk = new NewsService(directory.resolve("articles.json").toString()).getArticles();
        assertThat(fromDisk).isEqualTo(articles);
    }

    @Test
    @EnabledIfSystemProperty(named = "news.live.ai", matches = "true")
    @EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+")
    void generatesAnActualBriefingWithoutPostingToIrc() {
        var news = new NewsService(directory.resolve("articles.json").toString());
        var client = OpenAIOkHttpClient.builder().fromEnv()
                .timeout(Duration.ofSeconds(30)).maxRetries(0).build();
        try {
            var briefing = new NewsBriefingService(news, new SimpleAiService(client));
            var lines = briefing.getBriefing(Optional.empty());
            assertThat(lines).hasSizeBetween(1, 3);
            assertThat(lines).allSatisfy(line -> {
                assertThat(line).contains(" — ").endsWith(")");
                assertThat(line.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(360);
                System.out.println("LIVE BRIEFING: " + line);
            });
            assertThat(briefing.getBriefing(Optional.empty())).isEqualTo(lines);
        } finally {
            client.close();
        }
    }
}
