import { render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';

import { createTestApp, resizeWindow } from '../test-app';

function desk(): HTMLElement {
  const element = document.querySelector<HTMLElement>('.desk');
  if (element === null) {
    throw new Error('상담 화면의 칸이 그려지지 않았다');
  }
  return element;
}

async function renderDesk(width: number): Promise<void> {
  window.innerWidth = width;
  const app = createTestApp();
  render(app.element);
  await app.start();
}

describe('상담 화면의 세 칸', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('넓은 창에서는 세 칸이 다 보이고 여는 단추가 없다', async () => {
    await renderDesk(1440);

    expect(screen.getByRole('region', { name: '오늘 들어온 전화' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: '통화' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: '견적' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /오늘/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '견적' })).not.toBeInTheDocument();
  });

  it('칸 너비를 스타일 변수로 넘긴다', async () => {
    window.localStorage.setItem('counselor.desk.today-width', '320');
    await renderDesk(1440);

    expect(desk().style.getPropertyValue('--today-w')).toBe('320px');
    expect(desk().style.getPropertyValue('--quote-w')).toBe('336px');
  });

  it('조금 좁아지면 목록 칸만 접히고 "오늘" 단추로 연다', async () => {
    const user = userEvent.setup();
    await renderDesk(1100);
    const today = screen.getByRole('button', { name: /오늘/ });

    expect(today).toHaveAttribute('aria-pressed', 'false');
    expect(screen.queryByRole('button', { name: '견적' })).not.toBeInTheDocument();

    await user.click(today);
    expect(desk()).toHaveAttribute('data-open', 'today');
    expect(today).toHaveAttribute('aria-pressed', 'true');

    await user.click(today);
    expect(desk()).toHaveAttribute('data-open', '');
  });

  it('더 좁아지면 견적 칸도 접힌다. 한 번에 하나만 떠 있다', async () => {
    const user = userEvent.setup();
    await renderDesk(800);

    await user.click(screen.getByRole('button', { name: /오늘/ }));
    await user.click(screen.getByRole('button', { name: '견적' }));

    expect(desk()).toHaveAttribute('data-open', 'quote');
    expect(screen.getByRole('button', { name: /오늘/ })).toHaveAttribute('aria-pressed', 'false');
  });

  it('떠 있는 칸은 Esc 로 닫는다', async () => {
    const user = userEvent.setup();
    await renderDesk(800);

    await user.click(screen.getByRole('button', { name: '견적' }));
    await user.keyboard('{Escape}');

    expect(desk()).toHaveAttribute('data-open', '');
  });

  it('떠 있는 칸의 바깥을 누르면 닫히고, 칸 안을 누르면 그대로다', async () => {
    const user = userEvent.setup();
    await renderDesk(800);

    await user.click(screen.getByRole('button', { name: /오늘/ }));
    await user.click(screen.getByRole('region', { name: '오늘 들어온 전화' }));
    expect(desk()).toHaveAttribute('data-open', 'today');

    await user.click(screen.getByRole('region', { name: '통화' }));
    expect(desk()).toHaveAttribute('data-open', '');
  });

  it('창 폭의 단계가 바뀌면 떠 있던 칸은 닫힌다. 다시 좁혀도 저절로 열리지 않는다', async () => {
    const user = userEvent.setup();
    await renderDesk(1100);

    await user.click(screen.getByRole('button', { name: /오늘/ }));
    resizeWindow(1440);
    expect(desk()).toHaveAttribute('data-open', '');

    resizeWindow(1100);
    expect(desk()).toHaveAttribute('data-open', '');

    await user.click(screen.getByRole('button', { name: /오늘/ }));
    resizeWindow(800);
    expect(desk()).toHaveAttribute('data-open', '');
  });
});
