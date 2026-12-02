import { addDays, addMonths } from './dates';

// 같은 날짜가 없는 달(31일 → 2월)로 가면 그 달의 마지막 날에 선다.
function sameDayOfMonth(date: Date, monthOffset: number): Date {
  const target = addMonths(date, monthOffset);
  const lastDay = new Date(target.getFullYear(), target.getMonth() + 1, 0).getDate();
  return new Date(target.getFullYear(), target.getMonth(), Math.min(date.getDate(), lastDay));
}

// 달력 안에서 누른 키가 가리키는 다음 날짜. 날짜를 옮기는 키가 아니면 null.
export function dateForKey(key: string, from: Date): Date | null {
  switch (key) {
    case 'ArrowLeft':
      return addDays(from, -1);
    case 'ArrowRight':
      return addDays(from, 1);
    case 'ArrowUp':
      return addDays(from, -7);
    case 'ArrowDown':
      return addDays(from, 7);
    case 'PageUp':
      return sameDayOfMonth(from, -1);
    case 'PageDown':
      return sameDayOfMonth(from, 1);
    default:
      return null;
  }
}
