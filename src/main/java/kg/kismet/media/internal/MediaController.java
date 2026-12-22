package kg.kismet.media.internal;

import java.io.IOException;
import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import kg.kismet.shared.CurrentUser;

/**
 * Фото отдаются только через эти адреса и только вошедшему человеку: постоянной ссылки на
 * файл не существует, право проверяется при каждом запросе, браузеру запрещено сохранять копию.
 */
@RestController
class MediaController {

	private final MediaService media;

	MediaController(MediaService media) {
		this.media = media;
	}

	@GetMapping("/api/v1/profiles/{profileId}/photos")
	List<MediaService.Item> list(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId) {
		return media.list(user, profileId);
	}

	@GetMapping("/api/v1/profiles/{profileId}/photo-views")
	List<MediaService.Viewed> views(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId) {
		return media.views(user, profileId);
	}

	@PostMapping("/api/v1/profiles/{profileId}/photos")
	@ResponseStatus(HttpStatus.CREATED)
	MediaService.Item upload(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId,
			@RequestParam(defaultValue = "false") boolean selfie, @RequestParam MultipartFile file) throws IOException {
		return media.upload(user, profileId, selfie, file.getBytes());
	}

	@DeleteMapping("/api/v1/photos/{photoId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal CurrentUser user, @PathVariable long photoId) {
		media.delete(user, photoId);
	}

	@GetMapping("/api/v1/photos/{photoId}")
	ResponseEntity<byte[]> content(@AuthenticationPrincipal CurrentUser user, @PathVariable long photoId) {
		return jpeg(media.content(user, photoId));
	}

	@GetMapping("/api/admin/v1/profiles/{profileId}/photos")
	List<MediaService.Item> listForManager(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId) {
		return media.listForManager(manager, profileId);
	}

	@GetMapping("/api/admin/v1/photos/{photoId}")
	ResponseEntity<byte[]> contentForManager(@AuthenticationPrincipal CurrentUser manager, @PathVariable long photoId) {
		return jpeg(media.contentForManager(manager, photoId));
	}

	private static ResponseEntity<byte[]> jpeg(byte[] content) {
		return ResponseEntity.ok()
			.contentType(MediaType.IMAGE_JPEG)
			.cacheControl(CacheControl.noStore().cachePrivate())
			.header("X-Content-Type-Options", "nosniff")
			.body(content);
	}

}
