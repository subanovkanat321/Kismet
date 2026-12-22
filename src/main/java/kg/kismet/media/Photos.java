package kg.kismet.media;

import java.util.List;

import org.springframework.stereotype.Service;

import kg.kismet.media.internal.PhotoRepository;

/** Для других модулей: какие фото есть у анкеты (сами файлы отдаёт только модуль media). */
@Service
public class Photos {

	private final PhotoRepository repository;

	Photos(PhotoRepository repository) {
		this.repository = repository;
	}

	public List<Long> photoIds(long profileId) {
		return repository.list(profileId).stream().filter(photo -> !photo.selfie()).map(PhotoRepository.Row::id).toList();
	}

}
