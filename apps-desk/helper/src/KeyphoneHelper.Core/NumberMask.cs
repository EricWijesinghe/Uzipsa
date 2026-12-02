using System.Text.RegularExpressions;

namespace KeyphoneHelper.Core
{
    // 확인 모드의 기록에서 전화번호의 가운데 자리를 가린다. 앞 세 자리와 끝 네 자리는 남겨 같은 번호끼리는 알아볼 수 있게 한다.
    // 내 키폰 번호는 가리지 않는다 — 어느 이벤트가 내 것인지 기록에서 봐야 한다.
    public static class NumberMask
    {
        // 0 으로 시작하는 9 ~ 11자리 수. 앞뒤가 숫자 · 점이면(채널 이름 · UNIQUEID 의 일부) 전화번호가 아니다.
        private static readonly Regex Phone = new Regex(@"(?<![\d.])0\d{8,10}(?![\d.])", RegexOptions.Compiled);

        public static string Mask(string text, string? ownNumber)
        {
            return Phone.Replace(text, match =>
            {
                string number = match.Value;
                if (number == ownNumber)
                {
                    return number;
                }
                return number.Substring(0, 3) + new string('*', number.Length - 7) + number.Substring(number.Length - 4);
            });
        }
    }
}
