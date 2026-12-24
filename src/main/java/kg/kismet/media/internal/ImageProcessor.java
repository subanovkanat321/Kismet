package kg.kismet.media.internal;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Обработка загруженного фото. Файл человека как есть не хранится: картинка читается и
 * сохраняется заново как JPEG не больше 1600 px. Так из неё пропадают скрытые данные
 * (место и время съёмки, модель телефона), а «не картинка» не попадает в базу вовсе.
 */
final class ImageProcessor {

	static final int MAX_SIDE = 1600;

	/** Защита от «бомбы»: маленький файл, который раскрывается в гигабайты памяти. */
	private static final long MAX_PIXELS = 50_000_000L;

	/**
	 * Сколько загруженных фото обрабатывается одновременно. Раскрытая картинка занимает десятки
	 * мегабайт памяти; десять загрузок в одну секунду без этого предела исчерпали бы память сервера.
	 */
	static final int UPLOAD_SLOTS = 2;

	static final Semaphore UPLOADS = new Semaphore(UPLOAD_SLOTS, true);

	/** То же для показа чужих фото: на каждый показ картинка раскрывается, чтобы нанести номер. */
	static final int VIEW_SLOTS = 4;

	static final Semaphore VIEWS = new Semaphore(VIEW_SLOTS, true);

	/** Сколько загрузка или показ ждут свободного места, прежде чем человеку ответят «попробуйте позже». */
	static final long WAIT_SECONDS = 10;

	/** Сервер сейчас обрабатывает другие фото, место не освободилось за {@link #WAIT_SECONDS} секунд. */
	static final class Busy extends RuntimeException {

		private static final long serialVersionUID = 1L;

	}

	private ImageProcessor() {
	}

	record Image(byte[] jpeg, int width, int height) {
	}

	/**
	 * Пусто — файл не является картинкой JPEG или PNG либо слишком велик.
	 *
	 * @throws Busy сервер занят другими фото
	 */
	static Optional<Image> normalize(byte[] upload) {
		acquire(UPLOADS);
		try {
			return decode(upload);
		}
		finally {
			UPLOADS.release();
		}
	}

	private static void acquire(Semaphore slots) {
		try {
			if (!slots.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS)) {
				throw new Busy();
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new Busy();
		}
	}

	/**
	 * Во сколько раз уменьшить картинку прямо при чтении: читается каждая N-я точка, и в память
	 * попадает картинка не длиннее 3200 px (вдвое больше итоговой — чтобы потом уменьшить её плавно).
	 * Снимок 8000×6000 занимал бы около 150 МБ, а так — около 20.
	 */
	static int subsampling(int width, int height) {
		return Math.max(1, (int) Math.ceil(Math.max(width, height) / (2.0 * MAX_SIDE)));
	}

	private static Optional<Image> decode(byte[] upload) {
		try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
			var readers = ImageIO.getImageReaders(input);
			if (!readers.hasNext()) {
				return Optional.empty();
			}
			var reader = readers.next();
			try {
				var format = reader.getFormatName().toLowerCase(Locale.ROOT);
				if (!format.equals("jpeg") && !format.equals("png")) {
					return Optional.empty();
				}
				reader.setInput(input);
				if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
					return Optional.empty();
				}
				var param = reader.getDefaultReadParam();
				int step = subsampling(reader.getWidth(0), reader.getHeight(0));
				param.setSourceSubsampling(step, step, 0, 0);
				var picture = rotate(reader.read(0, param), format.equals("jpeg") ? exifOrientation(upload) : 1);
				double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(picture.getWidth(), picture.getHeight()));
				int width = Math.max(1, (int) Math.round(picture.getWidth() * scale));
				int height = Math.max(1, (int) Math.round(picture.getHeight() * scale));
				var canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
				var g = canvas.createGraphics();
				g.setColor(Color.WHITE);
				g.fillRect(0, 0, width, height);
				g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
				g.drawImage(picture, 0, 0, width, height, null);
				g.dispose();
				return Optional.of(new Image(jpeg(canvas), width, height));
			}
			finally {
				reader.dispose();
			}
		}
		catch (IOException | RuntimeException e) {
			return Optional.empty();
		}
	}

	/**
	 * Номер смотрящего поверх фото, по всей площади. Если фото переснимут или перешлют,
	 * по номеру видно, из чьего кабинета оно ушло.
	 */
	static byte[] watermark(byte[] jpeg, String text) {
		acquire(VIEWS);
		try {
			var picture = ImageIO.read(new ByteArrayInputStream(jpeg));
			var g = picture.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			int size = Math.max(14, Math.max(picture.getWidth(), picture.getHeight()) / 22);
			g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, size));
			g.rotate(Math.toRadians(-30), picture.getWidth() / 2.0, picture.getHeight() / 2.0);
			int stepX = g.getFontMetrics().stringWidth(text) + size * 3;
			int stepY = size * 5;
			int reach = picture.getWidth() + picture.getHeight();
			for (int y = -reach, row = 0; y < reach; y += stepY, row++) {
				for (int x = -reach + (row % 2) * stepX / 2; x < reach; x += stepX) {
					g.setColor(new Color(0, 0, 0, 70));
					g.drawString(text, x + 2, y + 2);
					g.setColor(new Color(255, 255, 255, 110));
					g.drawString(text, x, y);
				}
			}
			g.dispose();
			return jpeg(picture);
		}
		catch (IOException e) {
			throw new IllegalStateException("Не удалось нанести номер на фото", e);
		}
		finally {
			VIEWS.release();
		}
	}

	private static byte[] jpeg(BufferedImage picture) throws IOException {
		var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
		var out = new ByteArrayOutputStream();
		try (var stream = new MemoryCacheImageOutputStream(out)) {
			var params = writer.getDefaultWriteParam();
			params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			params.setCompressionQuality(0.85f);
			writer.setOutput(stream);
			writer.write(null, new IIOImage(picture, null, null), params);
		}
		finally {
			writer.dispose();
		}
		return out.toByteArray();
	}

	/** Телефон часто хранит снимок «на боку» и пишет в файл, как его повернуть. Поворачиваем сами. */
	private static BufferedImage rotate(BufferedImage picture, int orientation) {
		int w = picture.getWidth();
		int h = picture.getHeight();
		var t = new AffineTransform();
		switch (orientation) {
			case 2 -> { t.scale(-1, 1); t.translate(-w, 0); }
			case 3 -> { t.translate(w, h); t.rotate(Math.PI); }
			case 4 -> { t.scale(1, -1); t.translate(0, -h); }
			case 5 -> { t.rotate(-Math.PI / 2); t.scale(-1, 1); }
			case 6 -> { t.translate(h, 0); t.rotate(Math.PI / 2); }
			case 7 -> { t.scale(-1, 1); t.translate(-h, 0); t.translate(0, w); t.rotate(3 * Math.PI / 2); }
			case 8 -> { t.translate(0, w); t.rotate(3 * Math.PI / 2); }
			default -> {
				return picture;
			}
		}
		boolean swap = orientation >= 5;
		var turned = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
		var g = turned.createGraphics();
		g.setColor(Color.WHITE);
		g.fillRect(0, 0, turned.getWidth(), turned.getHeight());
		g.drawImage(picture, t, null);
		g.dispose();
		return turned;
	}

	/** Читает из JPEG метку «как повернуть» (EXIF Orientation, 1–8). Нет метки — 1 (не поворачивать). */
	static int exifOrientation(byte[] jpeg) {
		try {
			int at = 2;
			while (at + 4 < jpeg.length && (jpeg[at] & 0xFF) == 0xFF) {
				int marker = jpeg[at + 1] & 0xFF;
				int length = ((jpeg[at + 2] & 0xFF) << 8) | (jpeg[at + 3] & 0xFF);
				if (marker == 0xDA) {
					break;
				}
				if (marker == 0xE1 && jpeg[at + 4] == 'E' && jpeg[at + 5] == 'x' && jpeg[at + 6] == 'i' && jpeg[at + 7] == 'f') {
					int tiff = at + 10;
					boolean little = jpeg[tiff] == 'I';
					int ifd = tiff + (int) number(jpeg, tiff + 4, 4, little);
					int entries = (int) number(jpeg, ifd, 2, little);
					for (int i = 0; i < entries; i++) {
						int entry = ifd + 2 + i * 12;
						if (number(jpeg, entry, 2, little) == 0x0112) {
							int value = (int) number(jpeg, entry + 8, 2, little);
							return value >= 1 && value <= 8 ? value : 1;
						}
					}
					return 1;
				}
				at += 2 + length;
			}
		}
		catch (ArrayIndexOutOfBoundsException e) {
			// Битая метка — считаем, что поворота нет
		}
		return 1;
	}

	private static long number(byte[] data, int at, int bytes, boolean little) {
		long value = 0;
		for (int i = 0; i < bytes; i++) {
			int b = data[at + (little ? bytes - 1 - i : i)] & 0xFF;
			value = (value << 8) | b;
		}
		return value;
	}

}
