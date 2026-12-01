namespace KeyphoneHelper.Core
{
    public static class Extension
    {
        // 실제 키폰은 로그인 결과의 내선 칸에 앞머리를 붙여 보낸다(101a3321). 채널 이름도 그 모양이다(SIP/101a3321-…).
        // 내선 번호는 뒤쪽의 숫자다(3321) — 녹음 파일의 이름이 그것으로 시작한다.
        // 끝이 숫자가 아니면 어디가 내선인지 알 수 없다. 받은 대로 돌려준다.
        public static string? Number(string? raw)
        {
            if (raw == null)
            {
                return null;
            }
            int start = raw.Length;
            while (start > 0 && raw[start - 1] >= '0' && raw[start - 1] <= '9')
            {
                start--;
            }
            return start == raw.Length ? raw : raw.Substring(start);
        }
    }
}
