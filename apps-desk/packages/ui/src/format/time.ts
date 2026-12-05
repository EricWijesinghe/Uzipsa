import { t } from '../i18n/i18n';

function pad(value: number): string {
  return String(value).padStart(2, '0');
}

function startOfDay(date: Date): Date {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate());
}

export function formatTime(date: Date): string {
  return `${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function formatMonthDay(date: Date): string {
  return t('{0}월 {1}일', date.getMonth() + 1, date.getDate());
}

// 오늘이면 시각만, 어제면 "어제 15:20", 올해면 "11월 3일 15:20", 다른 해면 날짜만 보인다.
export function formatWhen(date: Date, now: Date): string {
  const dayDiff = Math.round((startOfDay(now).getTime() - startOfDay(date).getTime()) / 86_400_000);
  if (dayDiff === 0) {
    return formatTime(date);
  }
  if (dayDiff === 1) {
    return t('어제 {0}', formatTime(date));
  }
  if (date.getFullYear() !== now.getFullYear()) {
    return t('{0}년 {1}', date.getFullYear(), formatMonthDay(date));
  }
  return `${formatMonthDay(date)} ${formatTime(date)}`;
}

// 통화 시간처럼 길이를 말로 적는다(45초, 6분, 6분 18초).
export function formatDuration(totalSeconds: number): string {
  const seconds = Math.max(0, Math.floor(totalSeconds));
  if (seconds < 60) {
    return t('{0}초', seconds);
  }
  const minutes = Math.floor(seconds / 60);
  const rest = seconds % 60;
  return rest === 0 ? t('{0}분', minutes) : t('{0}분 {1}초', minutes, rest);
}

// 흐르는 시간을 시계처럼 적는다(00:12, 12:05). 한 시간이 넘어도 분으로 센다.
export function formatClock(totalSeconds: number): string {
  const seconds = Math.max(0, Math.floor(totalSeconds));
  return `${pad(Math.floor(seconds / 60))}:${pad(seconds % 60)}`;
}
