package kg.kismet.profile;

import java.util.Optional;

/**
 * Условие отправки анкеты на проверку, которое знает другой модуль: «тест пройден» (questionnaire),
 * «есть фото и селфи» (media). Анкета не зависит от этих модулей — они сами подключаются сюда.
 */
public interface SubmissionRequirement {

	/** @return код причины, по которой анкету ещё нельзя отправить, или пусто */
	Optional<String> missing(long profileId);

}
