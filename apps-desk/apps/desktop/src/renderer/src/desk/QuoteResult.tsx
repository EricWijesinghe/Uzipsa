import { formatMultiplier, formatNumber, formatWon, Icon, IconButton, t } from '@desk/ui';

import type { Quote, QuoteBreakdown, QuoteMatrixCell } from '@desk/api';
import type { ReactElement, ReactNode } from 'react';

function ResultBox({ children }: { readonly children: ReactNode }): ReactElement {
  return (
    <div className="result">
      <div className="result__top">
        <span className="result__label">{t('예상 견적')}</span>
      </div>
      {children}
    </div>
  );
}

// 조건이 덜 찼거나 아직 받아 오는 중일 때.
export function QuoteBlank(): ReactElement {
  return (
    <ResultBox>
      <div className="result__total result__total--empty">-</div>
    </ResultBox>
  );
}

// 견적을 받아 오지 못했을 때. 스스로 다시 받아 오므로 단추는 없다.
export function QuoteFailed(): ReactElement {
  return (
    <div className="result" role="alert">
      <div className="result__top">
        <span className="result__label">{t('예상 견적')}</span>
      </div>
      <div className="result__failed">
        <Icon name="alert" size={14} />
        {t('견적을 불러오지 못했어요')}
      </div>
    </div>
  );
}

export interface QuoteTotalProps {
  readonly quote: QuoteBreakdown;
  readonly pyeong: number;
  readonly onCopy: () => void;
}

// 예상 견적 · 현장 편차 범위 · 산출 내역.
export function QuoteTotal({ quote, pyeong, onCopy }: QuoteTotalProps): ReactElement {
  const tier =
    quote.tierMaxPyeong === null ? t('마지막 구간') : t('구간 ~{0}평', quote.tierMaxPyeong);
  return (
    <div className="result">
      <div className="result__top">
        <span className="result__label">{t('예상 견적')}</span>
        <IconButton className="result__copy" icon="copy" label={t('견적 복사')} onClick={onCopy} />
      </div>
      <div className="result__total">{formatWon(quote.total)}</div>
      <div className="result__range">
        {formatWon(quote.rangeMin)} ~ {formatWon(quote.rangeMax)}
      </div>
      <dl className="result__why">
        <dt>{t('평당 기본')}</dt>
        <dd>{formatWon(quote.pricePerPyeong)}</dd>
        <dt>{tier}</dt>
        <dd>{formatMultiplier(quote.tierMultiplier)}</dd>
        <dt>{t('평당')}</dt>
        <dd>{formatWon(quote.tierPricePerPyeong)}</dd>
        <dt>{t('× {0}평', pyeong)}</dt>
        <dd>{formatWon(quote.areaAmount)}</dd>
        <dt>{t(quote.conditionLabel)}</dt>
        <dd>{formatMultiplier(quote.conditionMultiplier)}</dd>
        <dt>{t(quote.housingTypeLabel)}</dt>
        <dd>{formatMultiplier(quote.housingTypeMultiplier)}</dd>
      </dl>
    </div>
  );
}

// 그 조합의 가격 정책이 없을 때. 어느 조합인지 적는다.
export function QuoteUnavailable({ combination }: { readonly combination: string }): ReactElement {
  return (
    <div className="result result--none" role="status">
      <div className="result__title">{t('가격 없음')}</div>
      <div className="result__desc">{combination}</div>
    </div>
  );
}

// 유입 경로가 없는 줄은 0 으로 가린다.
function rowKey(cell: QuoteMatrixCell): number {
  return cell.inflowSourceId ?? 0;
}

export interface QuoteMatrixProps {
  readonly quote: Quote;
  readonly regionName: string;
  readonly onPick: (brandId: number, inflowSourceId: number | null) => void;
}

// 같은 지역의 다른 조합. 줄 = 유입 경로(없음은 마지막), 칸 = 브랜드.
// "카카오로 봤으면 얼마예요?"에 바로 답하려는 표다. 칸을 누르면 그 조합으로 바뀐다.
export function QuoteMatrix({ quote, regionName, onPick }: QuoteMatrixProps): ReactElement | null {
  const { matrix } = quote;
  if (matrix.length === 0) {
    return null;
  }
  // 줄은 서버가 준 차례(유입 경로 이름순, 없음은 마지막)를 따른다.
  const rows = [...new Map(matrix.map((cell) => [rowKey(cell), cell.inflowSourceName])).entries()];
  const brands = [
    ...new Map(matrix.map((cell) => [cell.brandId, cell.brandName])).entries(),
  ].toSorted(([, a], [, b]) => a.localeCompare(b, 'ko'));

  return (
    <div className="matrix">
      <div className="matrix__title">
        {t('{0} 다른 조합', regionName)}
        <span>{t('{0}평 · 원', quote.pyeong)}</span>
      </div>
      <table>
        <thead>
          <tr>
            <th scope="col">
              <span className="sr-only">{t('유입 경로')}</span>
            </th>
            {brands.map(([brandId, brandName]) => (
              <th key={brandId} scope="col">
                {brandName}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map(([key, name]) => (
            <tr key={key}>
              <th scope="row" title={name ?? t('없음')}>
                {name ?? t('없음')}
              </th>
              {brands.map(([brandId]) => {
                const cell = matrix.find(
                  (each) => each.brandId === brandId && rowKey(each) === key,
                );
                return (
                  <td key={brandId}>
                    {cell === undefined ? (
                      <span className="matrix__empty" aria-label={t('가격 없음')}>
                        -
                      </span>
                    ) : (
                      <button
                        type="button"
                        className="matrix__cell"
                        aria-pressed={cell.current}
                        onClick={() => {
                          onPick(cell.brandId, cell.inflowSourceId);
                        }}
                      >
                        <b>{formatNumber(cell.total)}</b>
                        <small>{t('{0}/평', formatNumber(cell.tierPricePerPyeong))}</small>
                      </button>
                    )}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
