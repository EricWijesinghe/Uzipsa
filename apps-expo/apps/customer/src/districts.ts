/** Seoul districts (Flutter core districts.dart): code, Korean and English name; typed Seoul roads take their code from here. */
export const SEOUL_DISTRICTS: readonly { code: string; ko: string; en: string }[] = [
  { code: '11680', ko: '강남구', en: 'Gangnam-gu' },
  { code: '11650', ko: '서초구', en: 'Seocho-gu' },
  { code: '11710', ko: '송파구', en: 'Songpa-gu' },
  { code: '11740', ko: '강동구', en: 'Gangdong-gu' },
  { code: '11440', ko: '마포구', en: 'Mapo-gu' },
  { code: '11560', ko: '영등포구', en: 'Yeongdeungpo-gu' },
  { code: '11170', ko: '용산구', en: 'Yongsan-gu' },
  { code: '11200', ko: '성동구', en: 'Seongdong-gu' },
  { code: '11215', ko: '광진구', en: 'Gwangjin-gu' },
  { code: '11590', ko: '동작구', en: 'Dongjak-gu' },
  { code: '11620', ko: '관악구', en: 'Gwanak-gu' },
  { code: '11500', ko: '강서구', en: 'Gangseo-gu' },
  { code: '11470', ko: '양천구', en: 'Yangcheon-gu' },
  { code: '11530', ko: '구로구', en: 'Guro-gu' },
  { code: '11545', ko: '금천구', en: 'Geumcheon-gu' },
  { code: '11410', ko: '서대문구', en: 'Seodaemun-gu' },
  { code: '11380', ko: '은평구', en: 'Eunpyeong-gu' },
  { code: '11110', ko: '종로구', en: 'Jongno-gu' },
  { code: '11140', ko: '중구', en: 'Jung-gu' },
  { code: '11230', ko: '동대문구', en: 'Dongdaemun-gu' },
  { code: '11260', ko: '중랑구', en: 'Jungnang-gu' },
  { code: '11290', ko: '성북구', en: 'Seongbuk-gu' },
  { code: '11305', ko: '강북구', en: 'Gangbuk-gu' },
  { code: '11320', ko: '도봉구', en: 'Dobong-gu' },
  { code: '11350', ko: '노원구', en: 'Nowon-gu' },
];

/** A 시군구 code anywhere in the country: the five digits the address search gives (juso.go.kr admCd). */
export const isDistrict = (code: string) => /^\d{5}$/.test(code);

/** Size in 평: a whole number from 1 to 200, else null. */
export function parsePyeong(text: string): number | null {
  const n = Number(text.trim());
  return Number.isInteger(n) && n >= 1 && n <= 200 ? n : null;
}

/** The Seoul district named in a typed address ("서울 강남구 테헤란로 1" → 강남구), or null; elsewhere the search gives it. */
export function districtOf(road: string): string | null {
  const words = road.split(/\s+/);
  return SEOUL_DISTRICTS.find((d) => words.includes(d.ko))?.code ?? null;
}
