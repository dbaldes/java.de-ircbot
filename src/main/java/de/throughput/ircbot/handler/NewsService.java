package de.throughput.ircbot.handler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.FeedException;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;
import lombok.Getter;
import lombok.Setter;
import org.jsoup.Jsoup;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;

@Component
public class NewsService {

    private static final long CACHE_DURATION_MILLIS = 3_600_000;

    private final Path newsCachePath;

    public NewsService(@Value("${news.cache.path:}") String newsCachePath) {
        this.newsCachePath = cachePath(newsCachePath, "news.cache");
    }

    public synchronized String getNews() {
        return getCachedNews(newsCachePath, "/config/rss-feeds.json");
    }

    private String getCachedNews(Path cachePath, String configResource) {
        try {
            // Check if cached file exists and is recent (under 1 hour old)
            var newsFile = cachePath.toFile();
            if (newsFile.exists()) {
                long ageInMillis = System.currentTimeMillis() - newsFile.lastModified();
                // If file is under an hour old, read and return its content
                if (ageInMillis < CACHE_DURATION_MILLIS) {
                    return java.nio.file.Files.readString(cachePath);
                }
            }

            // Otherwise, generate a new version of the news and cache it
            var baos = new java.io.ByteArrayOutputStream();
            try (var ps = new PrintStream(baos)) {
                writeNews(ps, configResource);
            }

            String newsContent = baos.toString(java.nio.charset.StandardCharsets.UTF_8);
            java.nio.file.Files.writeString(cachePath, newsContent, java.nio.charset.StandardCharsets.UTF_8);
            return newsContent;
        } catch (IOException | FeedException e) {
            throw new RuntimeException("Failed to retrieve news.", e);
        }
    }

    private static void writeNews(PrintStream out, String configResource) throws IOException, FeedException {
        FeedsConfig feedsConfig = getFeedsConfig(configResource);
        for (FeedEntry feed : feedsConfig.getFeeds()) {
            out.println("================================");
            out.println(feed.getTitle() + " - " + feed.getLabel() + ":");

            SyndFeedInput input = new SyndFeedInput();
            SyndFeed syndFeed = input.build(new XmlReader(new URL(feed.getFeed_url())));

            for (SyndEntry entry : syndFeed.getEntries()) {
                String title = stripHtmlTags(entry.getTitle());
                String description = entry.getDescription() == null ? "" : stripHtmlTags(entry.getDescription().getValue());
                out.print(title);
                if (!description.isEmpty()) {
                    out.printf(": %s", description);
                }
                if (entry.getLink() != null && !entry.getLink().isBlank()) {
                    out.printf(" [%s]", entry.getLink());
                }
                out.println();
            }
        }
    }

    private static Path cachePath(String configuredPath, String defaultFilename) {
        if (configuredPath == null || configuredPath.isBlank()) {
            return Path.of(System.getProperty("java.io.tmpdir"), defaultFilename);
        }
        return Path.of(configuredPath);
    }

    private static String stripHtmlTags(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        return Jsoup.parse(html).text().trim();
    }

    private static FeedsConfig getFeedsConfig(String configResource) throws IOException {
        try (var configStream = NewsService.class.getResourceAsStream(configResource)) {
            return new ObjectMapper().readValue(configStream, FeedsConfig.class);
        }
    }
}

@Getter
@Setter
class FeedsConfig {
    private List<FeedEntry> feeds;
}

@Getter
@Setter
class FeedEntry {
    private String title;
    private String political_circle;
    private String category;
    private String feed_url;

    public String getLabel() {
        return category == null ? political_circle : category;
    }
}
