// 숫자만 남기고 국내 번호 모양으로 끊는다. 모양을 모르는 번호는 숫자만 돌려준다.
// 050 은 11자리(0502-123-4567)와 12자리(0507-1234-5678)가 있어서 앞 네 자리를 한 묶음으로 본다.
export function formatPhone(raw: string): string {
  const digits = raw.replace(/\D/g, '');
  if (/^050\d{9}$/.test(digits)) {
    return `${digits.slice(0, 4)}-${digits.slice(4, 8)}-${digits.slice(8)}`;
  }
  if (/^050\d{8}$/.test(digits)) {
    return `${digits.slice(0, 4)}-${digits.slice(4, 7)}-${digits.slice(7)}`;
  }
  if (/^02\d{7,8}$/.test(digits)) {
    return `02-${digits.slice(2, -4)}-${digits.slice(-4)}`;
  }
  if (/^0\d{10}$/.test(digits)) {
    return `${digits.slice(0, 3)}-${digits.slice(3, 7)}-${digits.slice(7)}`;
  }
  if (/^0\d{9}$/.test(digits)) {
    return `${digits.slice(0, 3)}-${digits.slice(3, 6)}-${digits.slice(6)}`;
  }
  return digits;
}
