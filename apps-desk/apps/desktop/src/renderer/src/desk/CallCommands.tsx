import { Button, buttonClassName, Icon, Menu, t, Tooltip } from '@desk/ui';
import { Link, useNavigate } from 'react-router';

import { useAnsweredByChoice, useBrandEntries } from './call-edits';
import { searchPathOf } from './call-format';
import { useDeskStores } from './desk-context';
import { useCopy } from './use-copy';

import type { AnsweredCall } from './call-edits';
import type { CallStatus } from '@desk/api';
import type { MenuEntry, MenuRootSections, MenuStepEntry } from '@desk/ui';
import type { ReactElement } from 'react';

// 명령 줄이 다루는 통화. 울림 카드와 지난 통화의 상세가 모두 이 모양이다.
export interface CommandCall extends AnsweredCall {
  readonly status: CallStatus;
  readonly callerNumber: string | null;
  readonly brandName: string | null;
}

export interface CallCommandsProps {
  readonly call: CommandCall;
  readonly greeting: string | null;
}

// "더 보기" 메뉴. 브랜드를 모를 때만 브랜드 정하기가, 받은 통화에만 받은 사람 고치기가 보인다.
function useMoreSections(call: CommandCall): MenuRootSections {
  const navigate = useNavigate();
  const { tabs } = useDeskStores();
  const brands = useBrandEntries(call.callId);
  const answeredBy = useAnsweredByChoice(call);
  const { callerNumber } = call;

  const edits: (MenuEntry | MenuStepEntry)[] = [];
  if (call.brandName === null) {
    edits.push({
      kind: 'step',
      label: t('브랜드 정하기'),
      icon: 'tag',
      disabled: brands.length === 0,
      sections: [brands],
    });
  }
  if (call.status === 'ANSWERED') {
    edits.push({
      kind: 'step',
      label: t('받은 사람 고치기'),
      icon: 'user',
      disabled: answeredBy === null,
      sections: answeredBy === null ? [] : [[answeredBy]],
    });
  }
  if (callerNumber !== null) {
    edits.push({
      kind: 'item',
      label: t('이 번호 기록 검색'),
      icon: 'search',
      onSelect: () => {
        void navigate(searchPathOf(callerNumber));
      },
    });
  }
  return [
    edits,
    [
      {
        kind: 'item',
        label: t('탭 닫기'),
        icon: 'x',
        hint: 'Ctrl+W',
        onSelect: () => {
          tabs.close(call.callId);
        },
      },
    ],
  ];
}

// 명령 줄 오른쪽: 번호 복사 · 인사말 복사 · 기록 검색 · 더 보기.
export function CallCommands({ call, greeting }: CallCommandsProps): ReactElement {
  const copy = useCopy();
  const { lookups } = useDeskStores();
  const sections = useMoreSections(call);
  const { callerNumber } = call;

  return (
    <div className="cmdbar__actions">
      {callerNumber !== null && (
        <Tooltip label={t('번호 복사')} shortcut="Ctrl+Shift+C">
          <Button
            variant="subtle"
            onClick={() => {
              copy(callerNumber, t('번호를 복사했어요'));
            }}
          >
            <Icon name="copy" size={16} />
            <span className="cmdbar__label">{t('번호 복사')}</span>
          </Button>
        </Tooltip>
      )}
      {greeting !== null && (
        <Tooltip label={t('인사말 복사')}>
          <Button
            variant="subtle"
            onClick={() => {
              copy(greeting, t('인사말을 복사했어요'));
            }}
          >
            <Icon name="message" size={16} />
            <span className="cmdbar__label">{t('인사말 복사')}</span>
          </Button>
        </Tooltip>
      )}
      {callerNumber !== null && (
        <Tooltip label={t('이 번호 기록 검색')}>
          <Link className={buttonClassName({ variant: 'subtle' })} to={searchPathOf(callerNumber)}>
            <Icon name="search" size={16} />
            <span className="cmdbar__label">{t('기록 검색')}</span>
          </Link>
        </Tooltip>
      )}
      <span className="cmdbar__sep" aria-hidden="true" />
      <Menu
        align="end"
        sections={sections}
        onOpen={lookups.refresh}
        trigger={
          <button type="button" className="icon-btn" aria-label={t('더 보기')}>
            <Icon name="more" size={16} />
          </button>
        }
      />
    </div>
  );
}
