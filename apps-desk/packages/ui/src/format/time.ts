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
  return `${date.getMonth() + 1}월 ${date.getDate()}일`;
}

// 오늘이면 시각만, 어제면 "어제 15:20", 올해면 "11월 3일 15:20", 다른 해면 날짜만 보인다.
export function formatWhen(date: Date, now: Date): string {
  const dayDiff = Math.round((startOfDay(now).getTime() - startOfDay(date).getTime()) / 86_400_000);
  if (dayDiff === 0) {
    return formatTime(date);
  }
  if (dayDiff === 1) {
    return `어제 ${formatTime(date)}`;
  }
  if (date.getFullYear() !== now.getFullYear()) {
    return `${date.getFullYear()}년 ${formatMonthDay(date)}`;
  }
  return `${formatMonthDay(date)} ${formatTime(date)}`;
}

// 통화 시간처럼 길이를 말로 적는다(45초, 6분, 6분 18초).
export function formatDuration(totalSeconds: number): string {
  const seconds = Math.max(0, Math.floor(totalSeconds));
  if (seconds < 60) {
    return `${seconds}초`;
  }
  const minutes = Math.floor(seconds / 60);
  const rest = seconds % 60;
  return rest === 0 ? `${minutes}분` : `${minutes}분 ${rest}초`;
}

// 흐르는 시간을 시계처럼 적는다(00:12, 12:05). 한 시간이 넘어도 분으로 센다.
export function formatClock(totalSeconds: number): string {
  const seconds = Math.max(0, Math.floor(totalSeconds));
  return `${pad(Math.floor(seconds / 60))}:${pad(seconds % 60)}`;
}
