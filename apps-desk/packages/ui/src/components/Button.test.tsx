import { render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { Button } from './Button';
import { IconButton } from './IconButton';
import { buttonClassName } from './button-class';

describe('buttonClassName', () => {
  it('종류 · 크기 · 너비를 class 로 바꾼다', () => {
    expect(buttonClassName()).toBe('btn');
    expect(buttonClassName({ variant: 'primary', size: 'l', block: true })).toBe(
      'btn btn--primary btn--l btn--block',
    );
    expect(buttonClassName({ variant: 'accentText', size: 's' }, 'extra')).toBe(
      'btn btn--accent-text btn--s extra',
    );
  });
});

describe('Button', () => {
  it('기본은 폼을 보내지 않는 버튼이다', () => {
    render(<Button>고치기</Button>);

    expect(screen.getByRole('button', { name: '고치기' })).toHaveAttribute('type', 'button');
  });

  it('누르면 onClick 을 부른다', async () => {
    const onClick = vi.fn();
    render(<Button onClick={onClick}>고치기</Button>);

    await userEvent.setup().click(screen.getByRole('button'));

    expect(onClick).toHaveBeenCalledOnce();
  });

  it('기다리는 동안에는 눌러도 반응하지 않고, 바쁘다고 알린다', async () => {
    const onClick = vi.fn();
    const onSubmit = vi.fn((event: { preventDefault: () => void }) => {
      event.preventDefault();
    });
    render(
      <form onSubmit={onSubmit}>
        <Button type="submit" loading onClick={onClick}>
          로그인
        </Button>
      </form>,
    );
    const button = screen.getByRole('button');

    button.focus();
    await userEvent.setup().keyboard('{Enter}');

    expect(button).toHaveAttribute('aria-busy', 'true');
    expect(button).toBeEnabled();
    expect(onClick).not.toHaveBeenCalled();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});

describe('IconButton', () => {
  it('글자가 없어도 이름으로 찾을 수 있다', () => {
    render(<IconButton icon="x" label="닫기" />);

    expect(screen.getByRole('button', { name: '닫기' })).toBeInTheDocument();
  });

  it('켜고 끄는 버튼이면 눌린 상태를 알린다', () => {
    render(<IconButton icon="panel-left" label="오늘 들어온 전화" pressed />);

    expect(screen.getByRole('button', { name: '오늘 들어온 전화' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
  });

  it('마우스를 올리면 이름과 단축키가 말풍선으로 뜬다', async () => {
    render(<IconButton icon="x" label="닫기" shortcut="Esc" />);

    await userEvent.setup().hover(screen.getByRole('button', { name: '닫기' }));

    expect(await screen.findByText('Esc')).toBeInTheDocument();
  });
});
