package de.throughput.ircbot.handler;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.imageio.ImageIO;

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
        assertThat(requestBody).containsEntry("width", 1280);
        assertThat(requestBody).containsEntry("height", 960);
        assertThat(requestBody).containsEntry("guidance_scale", 3.5);
    }

    @Test
    void embedsTitlePromptAndOriginalPromptInJpegXmpMetadata() throws Exception {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "jpeg", jpeg);

        byte[] result = XmpTool.addMetadata(jpeg.toByteArray(), "image title", "enhanced prompt", "original prompt");

        assertThat(result).startsWith((byte) 0xff, (byte) 0xd8);
        String metadata = new String(result, StandardCharsets.ISO_8859_1);
        assertThat(metadata).contains("image title", "enhanced prompt", "original prompt");
        assertThat(ImageIO.read(new ByteArrayInputStream(result))).isNotNull();
    }
}
