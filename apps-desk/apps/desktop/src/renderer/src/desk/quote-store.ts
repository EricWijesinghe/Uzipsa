import {
  basisOf,
  newQuoteForm,
  NO_COMBO,
  QUOTE_FIRST_PYEONG,
  requestOf,
  resultOf,
} from './quote-form';

import type { AuthStore } from '../app/auth-store';
import type { CallTab, CallTabsStore } from './call-tabs-store';
import type { LookupStore } from './lookup-store';
import type { QuoteBasis, QuoteCombo, QuoteForm, QuoteRequest, QuoteResult } from './quote-form';
import type { Api, HousingType, PropertyCondition } from '@desk/api';

export interface QuoteState {
  readonly combo: QuoteCombo;
  readonly basis: QuoteBasis | null;
  // 통화의 조합 그대로인가("통화 기준"). 상담사가 조합을 바꾸면 거짓이 된다.
  readonly fromCall: boolean;
  readonly pyeong: number | null;
  readonly condition: PropertyCondition;
  readonly housingType: HousingType;
  readonly result: QuoteResult;
}

export interface QuoteStore {
  readonly getState: () => QuoteState;
  readonly subscribe: (listener: () => void) => () => void;
  readonly setRegion: (regionId: string) => void;
  readonly setBrand: (brandId: number) => void;
  readonly setInflowSource: (inflowSourceId: number | null) => void;
  // 다른 조합 표에서 칸을 골랐다.
  readonly pick: (brandId: number, inflowSourceId: number | null) => void;
  readonly setPyeong: (pyeong: number | null) => void;
  readonly setCondition: (condition: PropertyCondition) => void;
  readonly setHousingType: (housingType: HousingType) => void;
  // 통화의 조합으로 되돌린다.
  readonly reset: () => void;
  // 견적 칸이 화면에 있는 동안만 견적을 받아 온다. 돌려주는 함수를 부르면 그만 본다.
  readonly watch: () => () => void;
}

export interface QuoteStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly tabs: CallTabsStore;
  readonly lookups: LookupStore;
}

// 평수를 치는 동안에는 받아 오지 않는다. 이만큼 쉬면 받아 온다.
export const QUOTE_TYPING_DELAY_MS = 200;
export const QUOTE_RETRY_MS = 5_000;

// 견적 칸의 조건과 결과를 쥐고 있는다. 앞에 나온 통화 탭을 따라가며, 계산은 서버가 한다.
export function createQuoteStore(options: QuoteStoreOptions): QuoteStore {
  const { api, auth, tabs, lookups } = options;
  const listeners = new Set<() => void>();
  const forms = new Map<number, QuoteForm>();
  // 보고 있는 통화. 열린 통화가 없으면 0 이다(대기 화면에서도 견적은 낼 수 있다).
  let key = 0;
  // 마지막으로 보인 조합. 지역이나 브랜드가 없는 통화는 이것을 이어 받는다.
  let carried = NO_COMBO;
  let watchers = 0;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let loading: { readonly asked: string; readonly abort: AbortController } | null = null;
  let state: QuoteState;
  let signature = '';
  // 받은 견적이 바뀔 때마다 올린다. 바뀌었는지 가리는 데만 쓴다.
  let version = 0;

  function activeTab(): CallTab | undefined {
    const { tabs: open, activeId } = tabs.getState();
    return open.find((tab) => tab.callId === activeId);
  }

  function comboOf(form: QuoteForm, basis: QuoteBasis | null): QuoteCombo {
    const chosen = form.choice ?? basis ?? carried;
    const { regions, brands } = lookups.getState();
    // 고른 적이 없으면 목록의 첫 지역 · 첫 브랜드에서 시작한다.
    return {
      regionId: chosen.regionId ?? regions[0]?.id ?? null,
      brandId: chosen.brandId ?? brands[0]?.id ?? null,
      inflowSourceId: chosen.inflowSourceId,
    };
  }

  function formOf(basis: QuoteBasis | null): QuoteForm {
    const existing = forms.get(key);
    if (existing !== undefined) {
      return existing;
    }
    // 통화에 조합이 없으면 보던 조합을 이어 받는다.
    const form = newQuoteForm(basis === null ? carried : null);
    forms.set(key, form);
    return form;
  }

  async function load(form: QuoteForm, request: QuoteRequest, asked: string): Promise<void> {
    loading?.abort.abort();
    const mine = { asked, abort: new AbortController() };
    loading = mine;
    const quote = await api.catalog.quote(request, { signal: mine.abort.signal }).catch(() => null);
    // 그 사이 다른 조건으로 다시 받기 시작했거나 견적 칸이 화면에서 사라졌으면 이 답은 버린다.
    if (loading !== mine) {
      return;
    }
    loading = null;
    if (quote === null) {
      form.failed = asked;
    } else {
      form.quote = quote;
      form.loaded = asked;
      form.failed = null;
    }
    version += 1;
    sync();
  }

  // 닫은 탭의 조건은 놓는다.
  function prune(): void {
    const open = new Set(tabs.getState().tabs.map((tab) => tab.callId));
    for (const callId of forms.keys()) {
      if (callId !== 0 && !open.has(callId)) {
        forms.delete(callId);
      }
    }
  }

  function publish(next: QuoteState): void {
    const nextSignature = JSON.stringify([key, { ...next, result: next.result.kind }, version]);
    if (nextSignature === signature) {
      return;
    }
    signature = nextSignature;
    state = next;
    for (const listener of listeners) {
      listener();
    }
  }

  // 받아 와야 하면 받아 온다. 견적 칸이 화면에 없으면 받아 오지 않는다.
  function schedule(form: QuoteForm, request: QuoteRequest | null, delay: number): void {
    clearTimeout(timer);
    if (watchers === 0 || request === null) {
      return;
    }
    const asked = JSON.stringify(request);
    const failed = form.failed === asked;
    if (!failed && (form.loaded === asked || loading?.asked === asked)) {
      return;
    }
    // 받지 못한 조건은 스스로 다시 받아 온다. 조건을 바꾸면 그때 바로 다시 받는다.
    timer = setTimeout(
      () => {
        void load(form, request, asked);
      },
      failed ? QUOTE_RETRY_MS : delay,
    );
  }

  // 조건을 다시 읽어 상태를 맞춘다. delay 는 받아 오기 전에 쉬는 시간이다.
  function sync(delay = 0): void {
    const tab = activeTab();
    key = tab?.callId ?? 0;
    const basis = basisOf(tab);
    const form = formOf(basis);
    if (form.choice !== null && !form.touched && basis !== null) {
      form.choice = null;
    }
    prune();

    const combo = comboOf(form, basis);
    carried = combo;
    const request = requestOf(combo, form);
    publish({
      combo,
      basis,
      fromCall: form.choice === null && basis !== null,
      pyeong: form.pyeong,
      condition: form.condition,
      housingType: form.housingType,
      result: resultOf(form, request === null ? null : JSON.stringify(request)),
    });
    schedule(form, request, delay);
  }

  function change(delay: number, apply: (form: QuoteForm, combo: QuoteCombo) => void): void {
    const basis = basisOf(activeTab());
    const form = formOf(basis);
    apply(form, comboOf(form, basis));
    sync(delay);
  }

  function choose(changes: Partial<QuoteCombo>): void {
    change(0, (form, combo) => {
      form.choice = { ...combo, ...changes };
      form.touched = true;
    });
  }

  tabs.subscribe(() => {
    sync();
  });
  lookups.subscribe(() => {
    sync();
  });
  auth.subscribe(() => {
    // 다음에 로그인하는 사람이 앞사람이 보던 견적 조건을 이어 받지 않게 비운다.
    if (auth.getState().status !== 'signed-in') {
      loading?.abort.abort();
      loading = null;
      forms.clear();
      carried = NO_COMBO;
      sync();
    }
  });
  state = {
    combo: NO_COMBO,
    basis: null,
    fromCall: false,
    pyeong: QUOTE_FIRST_PYEONG,
    condition: 'NEW_BUILD',
    housingType: 'APARTMENT',
    result: { kind: 'empty' },
  };
  sync();

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    setRegion: (regionId) => {
      choose({ regionId });
    },
    setBrand: (brandId) => {
      choose({ brandId });
    },
    setInflowSource: (inflowSourceId) => {
      choose({ inflowSourceId });
    },
    pick: (brandId, inflowSourceId) => {
      choose({ brandId, inflowSourceId });
    },
    setPyeong: (pyeong) => {
      change(QUOTE_TYPING_DELAY_MS, (form) => {
        form.pyeong = pyeong;
      });
    },
    setCondition: (condition) => {
      change(0, (form) => {
        form.condition = condition;
      });
    },
    setHousingType: (housingType) => {
      change(0, (form) => {
        form.housingType = housingType;
      });
    },
    reset: () => {
      change(0, (form) => {
        form.choice = null;
      });
    },
    watch: () => {
      watchers += 1;
      sync();
      return () => {
        watchers -= 1;
        if (watchers === 0) {
          clearTimeout(timer);
          loading?.abort.abort();
          loading = null;
        }
      };
    },
  };
}

export { QUOTE_FIRST_PYEONG, QUOTE_MAX_PYEONG, QUOTE_MIN_PYEONG } from './quote-form';

export type { QuoteBasis, QuoteCombo, QuoteResult } from './quote-form';
