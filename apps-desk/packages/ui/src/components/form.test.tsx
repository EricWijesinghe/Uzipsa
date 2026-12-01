import { render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { Checkbox } from './Checkbox';
import { Field } from './Field';
import { Input, Select, Textarea } from './Input';
import { NumberBox } from './NumberBox';
import { SearchInput } from './SearchInput';
import { Segmented } from './Segmented';
import { Switch } from './Switch';
import { Toggle } from './Toggle';

describe('Field', () => {
  it('라벨과 안내를 입력칸에 잇는다', () => {
    render(
      <Field label="아이디" hint="4 ~ 20자">
        <Input />
      </Field>,
    );
    const input = screen.getByLabelText('아이디');

    expect(input).toHaveAccessibleDescription('4 ~ 20자');
    expect(input).not.toHaveAttribute('aria-invalid');
  });

  it('오류가 있으면 안내 대신 오류를 보이고 입력칸을 잘못된 상태로 표시한다', () => {
    render(
      <Field label="아이디" hint="4 ~ 20자" error="이미 쓰는 아이디예요">
        <Input />
      </Field>,
    );
    const input = screen.getByLabelText('아이디');

    expect(input).toBeInvalid();
    expect(input).toHaveAccessibleDescription('이미 쓰는 아이디예요');
    expect(screen.queryByText('4 ~ 20자')).not.toBeInTheDocument();
  });

  it('여러 줄 입력과 선택 상자도 라벨로 찾는다', () => {
    render(
      <>
        <Field label="메모">
          <Textarea />
        </Field>
        <Field label="지역">
          <Select>
            <option>목포시</option>
          </Select>
        </Field>
      </>,
    );

    expect(screen.getByLabelText('메모')).toBeInstanceOf(HTMLTextAreaElement);
    expect(screen.getByLabelText('지역')).toBeInstanceOf(HTMLSelectElement);
  });

  it('입력칸에 직접 준 id 가 Field 가 만든 것보다 앞선다', () => {
    render(
      <Field label="아이디">
        <Input id="login-id" />
      </Field>,
    );

    expect(screen.getByRole('textbox')).toHaveAttribute('id', 'login-id');
  });
});

describe('SearchInput', () => {
  it('보이는 라벨 없이도 이름으로 찾고, 단축키를 보여 준다', () => {
    render(<SearchInput label="번호나 메모로 검색" shortcutKeys={['Ctrl', 'K']} />);

    expect(screen.getByRole('searchbox', { name: '번호나 메모로 검색' })).toBeInTheDocument();
    expect(screen.getByText('Ctrl')).toBeInTheDocument();
    expect(screen.getByText('K')).toBeInTheDocument();
  });
});

describe('NumberBox', () => {
  it('늘리기 · 줄이기 단추로 한 칸씩 바꾼다', async () => {
    const onChange = vi.fn();
    render(<NumberBox aria-label="평수" value={32} onChange={onChange} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole('button', { name: '늘리기' }));
    await user.click(screen.getByRole('button', { name: '줄이기' }));

    expect(onChange.mock.calls).toStrictEqual([[33], [31]]);
  });

  it('위아래 화살표 키로도 바꾼다', async () => {
    const onChange = vi.fn();
    render(<NumberBox aria-label="평수" value={32} onChange={onChange} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole('textbox', { name: '평수' }));
    await user.keyboard('{ArrowUp}');

    expect(onChange).toHaveBeenLastCalledWith(33);
  });

  it('한도에 닿으면 그쪽 단추가 꺼진다', () => {
    render(<NumberBox aria-label="평수" value={1} onChange={vi.fn()} min={1} max={10000} />);

    expect(screen.getByRole('button', { name: '줄이기' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '늘리기' })).toBeEnabled();
  });

  it('Field 의 라벨로 찾을 수 있다', () => {
    render(
      <Field label="평수">
        <NumberBox value={32} onChange={vi.fn()} />
      </Field>,
    );

    expect(screen.getByLabelText('평수')).toHaveValue('32');
  });

  it('칸에 들어오면 숫자 전체를 골라 둔다', async () => {
    render(<NumberBox aria-label="평수" value={32} onChange={vi.fn()} />);
    const input = screen.getByRole<HTMLInputElement>('textbox', { name: '평수' });

    await userEvent.setup().click(input);

    expect([input.selectionStart, input.selectionEnd]).toStrictEqual([0, 2]);
  });

  it('단위를 숫자 옆에 보인다', () => {
    render(<NumberBox aria-label="평수" value={32} onChange={vi.fn()} unit="평" />);

    expect(screen.getByText('평')).toBeInTheDocument();
  });
});

describe('Segmented', () => {
  const options = [
    { value: 'all', label: '전체' },
    { value: 'mine', label: '내가 받은 전화' },
  ] as const;

  it('고른 것을 표시하고, 다른 것을 누르면 그 값을 알린다', async () => {
    const onChange = vi.fn();
    render(<Segmented label="목록 거르기" value="all" options={options} onChange={onChange} />);

    expect(screen.getByRole('radiogroup', { name: '목록 거르기' })).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: '전체' })).toBeChecked();
    await userEvent.setup().click(screen.getByRole('radio', { name: '내가 받은 전화' }));

    expect(onChange).toHaveBeenCalledExactlyOnceWith('mine');
  });

  it('이미 고른 것을 다시 눌러도 풀리지 않는다', async () => {
    const onChange = vi.fn();
    render(<Segmented label="목록 거르기" value="all" options={options} onChange={onChange} />);

    await userEvent.setup().click(screen.getByRole('radio', { name: '전체' }));

    expect(onChange).not.toHaveBeenCalled();
  });
});

describe('Segmented 의 수와 잠금', () => {
  const options = [
    { value: 'all', label: '전체', count: 10 },
    { value: 'pending', label: '승인 대기', count: 0 },
  ] as const;

  it('이름 옆에 수를 붙인다. 0 도 적는다', () => {
    render(<Segmented label="상태" value="all" options={options} onChange={vi.fn()} />);

    expect(screen.getByRole('radio', { name: '전체 10' })).toBeChecked();
    expect(screen.getByRole('radio', { name: '승인 대기 0' })).toBeInTheDocument();
  });

  it('잠그면 눌러도 값을 알리지 않는다', async () => {
    const onChange = vi.fn();
    render(<Segmented label="상태" value="all" options={options} disabled onChange={onChange} />);

    await userEvent.setup().click(screen.getByRole('radio', { name: '승인 대기 0' }));

    expect(onChange).not.toHaveBeenCalled();
  });
});

describe('Switch · Checkbox · Toggle', () => {
  it('스위치는 누를 때마다 반대 값을 알린다', async () => {
    const onChange = vi.fn();
    render(<Switch label="Windows 시작 때 실행" checked={false} onChange={onChange} />);
    const control = screen.getByRole('switch', { name: 'Windows 시작 때 실행' });

    await userEvent.setup().click(control);

    expect(control).not.toBeChecked();
    expect(onChange).toHaveBeenCalledExactlyOnceWith(true);
  });

  it('체크 상자는 옆 글자를 눌러도 바뀐다', async () => {
    const onChange = vi.fn();
    render(
      <Checkbox checked onChange={onChange}>
        아이디 기억
      </Checkbox>,
    );

    await userEvent.setup().click(screen.getByText('아이디 기억'));

    expect(screen.getByRole('checkbox', { name: '아이디 기억' })).toBeChecked();
    expect(onChange).toHaveBeenCalledExactlyOnceWith(false);
  });

  it('토글은 눌린 상태를 알린다', async () => {
    const onPressedChange = vi.fn();
    render(
      <Toggle pressed onPressedChange={onPressedChange}>
        내가 받은 전화
      </Toggle>,
    );
    const button = screen.getByRole('button', { name: '내가 받은 전화' });

    await userEvent.setup().click(button);

    expect(button).toHaveAttribute('aria-pressed', 'true');
    expect(onPressedChange).toHaveBeenCalledExactlyOnceWith(false);
  });
});
