package de.throughput.ircbot.handler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

class NewsServiceTest {

    @TempDir
    Path tempDirectory;

    @Test
    void usesConfiguredNewsCache() throws IOException {
        Path newsCache = tempDirectory.resolve("news.cache");
        Files.writeString(newsCache, "cached news");
        NewsService service = new NewsService(newsCache.toString());

        assertThat(service.getNews()).isEqualTo("cached news");
    }

    @Test
    void acceptsMissingCacheConfiguration() {
        assertThatNoException().isThrownBy(() -> new NewsService(null));
    }
}
