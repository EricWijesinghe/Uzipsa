using System;
using System.Collections.Generic;

namespace KeyphoneHelper.Core
{
    // 키폰 부품이 이벤트에 실어 보내는 글: "이름|키:값|키:값".
    // 예: RINGEVENT|ISDIAL:0|CHANNEL:SIP/3321-09b2a738|CALLERID:01012345678|UNIQUEID:1319339116.486
    public sealed class KeyphonePayload
    {
        private readonly Dictionary<string, string> _fields;

        private KeyphonePayload(string name, Dictionary<string, string> fields, string raw)
        {
            Name = name;
            _fields = fields;
            Raw = raw;
        }

        // 맨 앞의 이름(RINGEVENT · CHANNELLIST · CHANNELOUT · LOGINRESULT · CMDRESULT …). 없으면 빈 글자.
        public string Name { get; }

        public string Raw { get; }

        public static KeyphonePayload Parse(string? raw)
        {
            string text = raw ?? string.Empty;
            var fields = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            string name = string.Empty;
            string[] parts = text.Split('|');
            for (int i = 0; i < parts.Length; i++)
            {
                // 값에도 ':' 가 들어갈 수 있다(시각 등). 첫 ':' 에서만 가른다.
                int colon = parts[i].IndexOf(':');
                if (colon < 0)
                {
                    if (i == 0)
                    {
                        name = parts[i].Trim();
                    }
                    continue;
                }
                fields[parts[i].Substring(0, colon).Trim()] = parts[i].Substring(colon + 1).Trim();
            }
            return new KeyphonePayload(name, fields, text);
        }

        // 값이 없거나 비었거나 "null" 이라는 글자면 null. 매뉴얼의 예에 INEXTEN:null 처럼 글자로 오는 것이 있다.
        public string? Get(string key)
        {
            if (!_fields.TryGetValue(key, out string? value) || value.Length == 0
                || string.Equals(value, "null", StringComparison.OrdinalIgnoreCase))
            {
                return null;
            }
            return value;
        }
    }
}
