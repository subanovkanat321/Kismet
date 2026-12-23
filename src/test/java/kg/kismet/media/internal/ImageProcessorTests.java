package kg.kismet.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import kg.kismet.TestWorld;

class ImageProcessorTests {

	@Test
	void bigPhotoIsShrunkKeepingProportions() {
		var image = ImageProcessor.normalize(TestWorld.picture(4000, 3000)).orElseThrow();

		assertThat(image.width()).isEqualTo(1600);
		assertThat(image.height()).isEqualTo(1200);
	}

	/**
	 * Большой снимок уменьшается уже при чтении: в память попадает картинка не длиннее 3200 px,
	 * а не все его десятки мегапикселей.
	 */
	@Test
	void hugePhotoIsReadReduced() {
		assertThat(ImageProcessor.subsampling(640, 480)).isEqualTo(1);
		assertThat(ImageProcessor.subsampling(3200, 2400)).isEqualTo(1);
		assertThat(ImageProcessor.subsampling(100, 3201)).isEqualTo(2);
		assertThat(ImageProcessor.subsampling(8000, 6000)).isEqualTo(3);
		assertThat(ImageProcessor.subsampling(25000, 2000)).isEqualTo(8);

		var image = ImageProcessor.normalize(TestWorld.picture(4800, 3600)).orElseThrow();

		assertThat(image.width()).isEqualTo(1600);
		assertThat(image.height()).isEqualTo(1200);
	}

	@Test
	void smallPhotoIsNotEnlarged() {
		var image = ImageProcessor.normalize(TestWorld.picture(300, 200)).orElseThrow();

		assertThat(image.width()).isEqualTo(300);
		assertThat(image.height()).isEqualTo(200);
	}

	@Test
	void notAPictureIsRejected() {
		assertThat(ImageProcessor.normalize("<html>not a picture</html>".getBytes(StandardCharsets.UTF_8))).isEmpty();
		assertThat(ImageProcessor.normalize(new byte[0])).isEmpty();
		// обрезанный файл с правильным началом
		assertThat(ImageProcessor.normalize(Arrays.copyOf(TestWorld.picture(300, 200), 120))).isEmpty();
	}

	/** Скрытые данные снимка (место, время, модель телефона) в сохранённую копию не попадают. */
	@Test
	void hiddenDataIsDroppedAndSidewaysPhotoIsTurned() throws Exception {
		var upload = withExif(TestWorld.picture(400, 200), 6);
		assertThat(ImageProcessor.exifOrientation(upload)).isEqualTo(6);

		var image = ImageProcessor.normalize(upload).orElseThrow();

		assertThat(new String(image.jpeg(), StandardCharsets.ISO_8859_1)).doesNotContain("Exif").doesNotContain("SECRET-GPS");
		// метка 6 — «повернуть на 90°»: ширина и высота меняются местами
		assertThat(image.width()).isEqualTo(200);
		assertThat(image.height()).isEqualTo(400);
	}

	@Test
	void watermarkChangesPictureButKeepsSize() throws Exception {
		var original = ImageProcessor.normalize(TestWorld.picture(800, 600)).orElseThrow().jpeg();

		var marked = ImageProcessor.watermark(original, "№1234");

		var picture = ImageIO.read(new ByteArrayInputStream(marked));
		assertThat(picture.getWidth()).isEqualTo(800);
		assertThat(picture.getHeight()).isEqualTo(600);
		assertThat(marked).isNotEqualTo(original);
	}

	/** Вставляет в JPEG блок EXIF с меткой поворота и «секретным» текстом. */
	private static byte[] withExif(byte[] jpeg, int orientation) {
		var secret = "SECRET-GPS".getBytes(StandardCharsets.US_ASCII);
		var tiff = new ByteArrayOutputStream();
		tiff.writeBytes(new byte[] { 'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0, 0,
				0, 0, 0 });
		tiff.writeBytes(secret);
		var body = tiff.toByteArray();
		int length = 2 + 6 + body.length;
		var out = new ByteArrayOutputStream();
		out.write(jpeg, 0, 2);
		out.writeBytes(new byte[] { (byte) 0xFF, (byte) 0xE1, (byte) (length >> 8), (byte) length, 'E', 'x', 'i', 'f', 0, 0 });
		out.writeBytes(body);
		out.write(jpeg, 2, jpeg.length - 2);
		return out.toByteArray();
	}

}
