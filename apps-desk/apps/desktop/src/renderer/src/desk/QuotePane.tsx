import {
  HOUSING_TYPE_LABELS,
  HOUSING_TYPES,
  PROPERTY_CONDITION_LABELS,
  PROPERTY_CONDITIONS,
} from '@desk/api';
import {
  Badge,
  Button,
  Field,
  formatPhone,
  formatWon,
  Icon,
  IconButton,
  NumberBox,
  PaneHead,
  Segmented,
  Select,
  t,
  Tooltip,
} from '@desk/ui';
import { useEffect } from 'react';

import { useDeskPanes } from '../layout/desk-panes-context';

import { QuoteBlank, QuoteFailed, QuoteMatrix, QuoteTotal, QuoteUnavailable } from './QuoteResult';
import { useDeskStores, useLookupState, useQuoteState } from './desk-context';
import { PYEONG_PRESETS } from './quote-options';
import { QUOTE_MAX_PYEONG, QUOTE_MIN_PYEONG } from './quote-store';
import { useCopy } from './use-copy';

import type { QuoteState } from './quote-store';
import type { Quote } from '@desk/api';
import type { ReactElement } from 'react';

interface Named {
  // 지역은 우집사 regions.code(글자), 브랜드 · 유입 경로는 번호다.
  readonly id: number | string;
  readonly name: string;
}

// 고를 목록. 지금 값이 목록에 없으면(꺼 둔 지역 · 브랜드로 온 통화) 그 이름으로 한 줄을 더한다.
function optionsOf(
  list: readonly Named[],
  id: number | string | null,
  name: string | null,
): readonly Named[] {
  return id === null || list.some((each) => each.id === id)
    ? list
    : [...list, { id, name: name ?? t('목록에 없음') }];
}

function nameOf(list: readonly Named[], id: number | string | null): string | null {
  return list.find((each) => each.id === id)?.name ?? null;
}

const CONDITION_OPTIONS = PROPERTY_CONDITIONS.map((value) => ({
  value,
  label: PROPERTY_CONDITION_LABELS[value],
}));
const HOUSING_OPTIONS = HOUSING_TYPES.map((value) => ({
  value,
  label: HOUSING_TYPE_LABELS[value],
}));
const PRESET_OPTIONS = PYEONG_PRESETS.map((pyeong) => ({
  value: String(pyeong),
  label: String(pyeong),
}));

// 칸 머리: 통화의 조합 그대로면 "통화 기준", 상담사가 바꿨으면 되돌리는 단추.
function QuoteHead({ state }: { readonly state: QuoteState }): ReactElement {
  const { quotes } = useDeskStores();
  const panes = useDeskPanes();
  const { basis } = state;
  return (
    <PaneHead
      title={t('견적')}
      actions={
        <>
          {basis !== null && state.fromCall && (
            <Tooltip
              label={t(
                '{0} 통화',
                basis.callerNumber === null
                  ? t('발신번호 표시 제한')
                  : formatPhone(basis.callerNumber),
              )}
            >
              <Badge tone="ring">
                <Icon name="link" size={12} />
                {t('통화 기준')}
              </Badge>
            </Tooltip>
          )}
          {basis !== null && !state.fromCall && (
            <Button variant="accentText" size="s" onClick={quotes.reset}>
              <Icon name="refresh" size={14} />
              {t('통화 기준으로')}
            </Button>
          )}
          {panes.collapsed.quote && (
            <IconButton icon="x" label={t('견적 닫기')} onClick={panes.close} />
          )}
        </>
      }
    />
  );
}

interface NamedLists {
  readonly regions: readonly Named[];
  readonly brands: readonly Named[];
  readonly inflowSources: readonly Named[];
}

function copyText(quote: Quote): string {
  const { quote: found } = quote;
  return found === null
    ? ''
    : `[${found.brandName}] ${found.regionName} ${quote.pyeong}평 · ${found.conditionLabel} · ${found.housingTypeLabel} · 예상 견적 ${formatWon(found.total)}`;
}

function QuoteOutput({
  state,
  lists,
}: {
  readonly state: QuoteState;
  readonly lists: NamedLists;
}): ReactElement {
  const { quotes } = useDeskStores();
  const copy = useCopy();
  const { result } = state;
  if (result.kind === 'failed') {
    return <QuoteFailed />;
  }
  if (result.kind !== 'ready') {
    return <QuoteBlank />;
  }
  const { quote } = result;
  const regionName = quote.quote?.regionName ?? nameOf(lists.regions, quote.regionId) ?? '';
  return (
    <>
      {quote.quote === null ? (
        <QuoteUnavailable
          combination={[
            regionName,
            nameOf(lists.brands, quote.brandId),
            nameOf(lists.inflowSources, quote.inflowSourceId) ?? t('유입 경로 없음'),
          ]
            .filter(Boolean)
            .join(' · ')}
        />
      ) : (
        <QuoteTotal
          quote={quote.quote}
          pyeong={quote.pyeong}
          onCopy={() => {
            copy(copyText(quote), t('견적을 복사했어요'));
          }}
        />
      )}
      <QuoteMatrix quote={quote} regionName={regionName} onPick={quotes.pick} />
    </>
  );
}

// 오른쪽 칸: 견적. 통화 탭을 고르면 그 통화의 지역 · 브랜드 · 유입 경로로 채워지고, 조건은 탭마다 따로 기억한다.
export function QuotePane(): ReactElement {
  const { quotes } = useDeskStores();
  const state = useQuoteState();
  const lookups = useLookupState();
  const { combo, basis } = state;

  // 이 칸이 화면에 있는 동안만 견적을 받아 온다.
  useEffect(() => quotes.watch(), [quotes]);

  const lists: NamedLists = {
    regions: optionsOf(lookups.regions, combo.regionId, basis?.regionName ?? null),
    brands: optionsOf(lookups.brands, combo.brandId, basis?.brandName ?? null),
    inflowSources: optionsOf(
      lookups.inflowSources,
      combo.inflowSourceId,
      basis?.inflowSourceName ?? null,
    ),
  };

  return (
    <>
      <QuoteHead state={state} />
      <div className="pane__scroll">
        <div className="quote__body">
          <div className="quote__grid">
            <Field label={t('지역')}>
              <Select
                value={combo.regionId ?? ''}
                onChange={(event) => {
                  quotes.setRegion(event.target.value);
                }}
              >
                {lists.regions.map((region) => (
                  <option key={region.id} value={region.id}>
                    {region.name}
                  </option>
                ))}
              </Select>
            </Field>
            <Field label={t('브랜드')}>
              <Select
                value={combo.brandId ?? ''}
                onChange={(event) => {
                  quotes.setBrand(Number(event.target.value));
                }}
              >
                {lists.brands.map((brand) => (
                  <option key={brand.id} value={brand.id}>
                    {brand.name}
                  </option>
                ))}
              </Select>
            </Field>
            <Field className="field--wide" label={t('유입 경로')}>
              <Select
                value={combo.inflowSourceId ?? ''}
                onChange={(event) => {
                  quotes.setInflowSource(
                    event.target.value === '' ? null : Number(event.target.value),
                  );
                }}
              >
                <option value="">{t('없음')}</option>
                {lists.inflowSources.map((source) => (
                  <option key={source.id} value={source.id}>
                    {source.name}
                  </option>
                ))}
              </Select>
            </Field>
          </div>
          <Field className="pyeong" label={t('평수')}>
            <NumberBox
              value={state.pyeong}
              onChange={quotes.setPyeong}
              min={QUOTE_MIN_PYEONG}
              max={QUOTE_MAX_PYEONG}
              unit={t('평')}
              size="l"
            />
            <Segmented
              className="presets"
              size="s"
              label={t('자주 쓰는 평수')}
              value={String(state.pyeong)}
              onChange={(value) => {
                quotes.setPyeong(Number(value));
              }}
              options={PRESET_OPTIONS}
            />
          </Field>
          <div className="quote__opt">
            <span className="field__label">{t('상태')}</span>
            <Segmented
              label={t('상태')}
              value={state.condition}
              onChange={quotes.setCondition}
              options={CONDITION_OPTIONS.map((option) => ({ ...option, label: t(option.label) }))}
            />
          </div>
          <div className="quote__opt">
            <span className="field__label">{t('주거 형태')}</span>
            <Segmented
              className="seg--grid"
              label={t('주거 형태')}
              value={state.housingType}
              onChange={quotes.setHousingType}
              options={HOUSING_OPTIONS.map((option) => ({ ...option, label: t(option.label) }))}
            />
          </div>
          <div aria-live="polite">
            <QuoteOutput state={state} lists={lists} />
          </div>
        </div>
      </div>
    </>
  );
}
