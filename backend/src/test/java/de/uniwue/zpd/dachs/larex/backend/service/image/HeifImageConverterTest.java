package de.uniwue.zpd.dachs.larex.backend.service.image;

import de.uniwue.zpd.dachs.larex.backend.config.ImagePresentationProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HeifImageConverterTest {
    @TempDir Path directory;

    @Test
    void recognisesHeifByMimeTypeOrExtension() {
        assertThat(HeifImageConverter.isHeif("IMG_0001.HEIC", "")).isTrue();
        assertThat(HeifImageConverter.isHeif("photo.heif", null)).isTrue();
        assertThat(HeifImageConverter.isHeif("upload", "image/heic")).isTrue();
        assertThat(HeifImageConverter.isHeif("scan.jpg", "image/jpeg")).isFalse();
        assertThat(HeifImageConverter.jpegFileName("IMG_0001.HEIC")).isEqualTo("IMG_0001.jpg");
    }

    @Test
    void convertsHeicToJpegNextToTheSource() throws Exception {
        Path source = copyProbe();
        var converter = new HeifImageConverter(new ImageDecoder(), ImagePresentationProperties.defaults());

        Path jpeg = converter.convertToJpeg(source);

        assertThat(jpeg.getParent()).isEqualTo(directory);
        var image = ImageIO.read(jpeg.toFile());
        assertThat(image.getWidth()).isEqualTo(16);
        assertThat(image.getHeight()).isEqualTo(16);
        int rgb = image.getRGB(8, 8);
        assertThat((rgb >> 16) & 0xff).isBetween(190, 210);
        assertThat((rgb >> 8) & 0xff).isBetween(110, 130);
        assertThat(rgb & 0xff).isBetween(30, 50);
    }

    @Test
    void refusesConversionWhenTheDecoderCannotDecodeHevc() throws Exception {
        Path source = copyProbe();
        var decoder = mock(ImageDecoder.class);
        when(decoder.average(any())).thenReturn(0.0);
        var converter = new HeifImageConverter(decoder, ImagePresentationProperties.defaults());

        assertThatThrownBy(() -> converter.convertToJpeg(source))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("HEVC decoder");
        verify(decoder, never()).convertToJpeg(any(), any(), any());
    }

    private Path copyProbe() throws IOException {
        Path source = directory.resolve("upload.tmp");
        try (var input = getClass().getResourceAsStream("/images/heif-probe.heic")) {
            Files.copy(input, source);
        }
        return source;
    }
}
