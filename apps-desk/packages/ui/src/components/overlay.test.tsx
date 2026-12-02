import { render, screen, waitFor } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { UiProvider } from '../UiProvider';

import { Button } from './Button';
import { Dialog } from './Dialog';
import { Tooltip } from './Tooltip';
import { useToast } from './use-toast';

import type { ToastOptions } from './use-toast';
import type { ReactElement } from 'react';

describe('Dialog', () => {
  it('제목으로 이름이 붙은 대화상자가 열리고, 안으로 초점이 들어간다', async () => {
    render(
      <Dialog
        open
        title="목포시를 삭제할까요?"
        actions={<Button>삭제</Button>}
        onOpenChange={vi.fn()}
      >
        가격 행 9개도 함께 지워져요.
      </Dialog>,
    );
    const dialog = await screen.findByRole('dialog', { name: '목포시를 삭제할까요?' });

    expect(dialog).toHaveTextContent('가격 행 9개도 함께 지워져요.');
    await waitFor(() => {
      expect(dialog).toContainElement(
        document.activeElement instanceof HTMLElement ? document.activeElement : null,
      );
    });
  });

  it('Esc 를 누르면 닫아 달라고 알린다', async () => {
    const onOpenChange = vi.fn();
    render(
      <Dialog
        open
        title="비밀번호 바꾸기"
        actions={<Button>취소</Button>}
        onOpenChange={onOpenChange}
      />,
    );
    await screen.findByRole('dialog');

    await userEvent.setup().keyboard('{Escape}');

    expect(onOpenChange).toHaveBeenCalledExactlyOnceWith(false);
  });

  it('닫혀 있으면 그리지 않는다', () => {
    render(<Dialog open={false} title="비밀번호 바꾸기" actions={null} onOpenChange={vi.fn()} />);

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });
});

describe('Tooltip', () => {
  it('마우스를 올리면 뜬다', async () => {
    render(
      <UiProvider>
        <Tooltip label="이 번호 기록 검색">
          <Button>기록 검색</Button>
        </Tooltip>
      </UiProvider>,
    );

    await userEvent.setup().hover(screen.getByRole('button', { name: '기록 검색' }));

    expect(await screen.findByText('이 번호 기록 검색')).toBeInTheDocument();
  });

  it('hoverOnly 면 초점만으로는 뜨지 않는다', async () => {
    render(
      <Tooltip label="통화 12건" hoverOnly>
        <Button>10</Button>
      </Tooltip>,
    );

    await userEvent.setup().tab();

    expect(screen.getByRole('button', { name: '10' })).toHaveFocus();
    expect(screen.queryByText('통화 12건')).not.toBeInTheDocument();
  });
});

function ToastButton({
  message,
  options,
}: {
  readonly message: string;
  readonly options?: ToastOptions;
}): ReactElement {
  const toast = useToast();
  return (
    <Button
      onClick={() => {
        toast(message, options);
      }}
    >
      띄우기
    </Button>
  );
}

describe('useToast', () => {
  it('알림을 띄운다', async () => {
    render(
      <UiProvider>
        <ToastButton message="번호를 복사했어요" />
      </UiProvider>,
    );

    await userEvent.setup().click(screen.getByRole('button', { name: '띄우기' }));

    expect(await screen.findByText('번호를 복사했어요')).toBeInTheDocument();
  });

  it('버튼이 있으면 눌렀을 때 그 일을 한다', async () => {
    const onSelect = vi.fn();
    render(
      <UiProvider>
        <ToastButton
          message="탭을 닫았어요"
          options={{ action: { label: '되돌리기', onSelect } }}
        />
      </UiProvider>,
    );
    const user = userEvent.setup();

    await user.click(screen.getByRole('button', { name: '띄우기' }));
    await user.click(await screen.findByRole('button', { name: '되돌리기' }));

    expect(onSelect).toHaveBeenCalledOnce();
  });
});
