package de.throughput.ircbot.handler;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;

class XmpToolIT {

    @Test
    void addsReadableXmpToGeneratedJpegWithoutDamagingImage() throws Exception {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", jpeg);

        byte[] taggedJpeg = XmpTool.addMetadata(jpeg.toByteArray(), "integration title", "generated prompt", "source prompt");

        assertThat(ImageIO.read(new ByteArrayInputStream(taggedJpeg))).isNotNull();
        assertThat(new String(taggedJpeg, StandardCharsets.ISO_8859_1))
                .contains("integration title", "generated prompt", "source prompt");
    }
}
