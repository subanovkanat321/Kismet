import type { ProfileFields } from './api'
import type { ProfileMessages } from './i18n/profile.ru'

type Options = ProfileMessages['options']

// Какой список вариантов у какого поля анкеты
const optionSets: Partial<Record<keyof ProfileFields, keyof Options>> = {
  sex: 'sex',
  region: 'region',
  birthRegion: 'region',
  partnerRegions: 'region',
  education: 'education',
  workField: 'workField',
  languages: 'languages',
  preferredLanguage: 'preferredLanguage',
  maritalStatus: 'maritalStatus',
  partnerMarital: 'maritalStatus',
  children: 'children',
  readyToMarry: 'readyToMarry',
  futureLiving: 'futureLiving',
  topValues: 'topValues',
  ownMeans: 'ownMeans',
  partnerMeans: 'partnerMeans',
  partnerReligionLevels: 'religion',
  partnerWithChildren: 'yesNo',
}

/** Значение поля анкеты словами на выбранном языке. Пустое поле — пустая строка. */
export function fieldText(texts: ProfileMessages, key: keyof ProfileFields, value: unknown): string {
  if (value === null || value === undefined) return ''
  const set = optionSets[key]
  const options = set ? (texts.options[set] as Record<string, string>) : undefined
  const one = (item: unknown) => (options ? (options[String(item)] ?? String(item)) : String(item))
  return Array.isArray(value) ? value.map(one).join(', ') : one(value)
}

export const fieldOrder: (keyof ProfileFields)[] = [
  'name', 'sex', 'birthDate', 'heightCm', 'weightKg', 'region', 'district', 'birthRegion', 'education', 'school',
  'workField', 'occupation', 'languages', 'preferredLanguage', 'maritalStatus', 'children', 'readyToMarry',
  'futureLiving', 'topValues',
  'ownMeans', 'partnerMeans', 'partnerAgeFrom', 'partnerAgeTo', 'partnerMarital', 'partnerWithChildren',
  'partnerReligionLevels', 'partnerRegions', 'about',
]
