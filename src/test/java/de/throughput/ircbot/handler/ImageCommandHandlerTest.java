package de.throughput.ircbot.handler;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ImageCommandHandlerTest {

    @Test
    void usesConfiguredFlux2DevModelAndCompatibleParameters() {
        ImageCommandHandler handler = new ImageCommandHandler(
                mock(SimpleAiService.class), "api-key", "/tmp", "https://example.test/images/",
                "black-forest-labs/FLUX.2-dev", 100);

        Map<String, Object> requestBody = handler.createImageRequestBody("a test image");

        assertThat(requestBody).containsEntry("model", "black-forest-labs/FLUX.2-dev");
        assertThat(requestBody).containsEntry("response_format", "base64");
        assertThat(requestBody).containsEntry("steps", 20);
        assertThat(requestBody).containsEntry("width", 1024);
        assertThat(requestBody).containsEntry("height", 1024);
        assertThat(requestBody).containsEntry("guidance_scale", 3.5);
    }
}
