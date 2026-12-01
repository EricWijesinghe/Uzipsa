using System;
using System.Collections.Generic;
using System.Globalization;
using System.Text;

namespace KeyphoneHelper.Core
{
    // 상담사 프로그램과 한 줄씩 주고받는 JSON. 값은 글자 · 수 · 참거짓 · null 뿐이고 안에 또 객체 · 배열을 넣지 않는다.
    // 바깥 라이브러리를 쓰지 않는 까닭: 보조 프로그램은 실행 파일 하나로 끝나야 설치와 갱신이 쉽다.
    public static class FlatJson
    {
        // 한 줄을 읽는다. 모양이 맞지 않으면 false. 수는 글자로 돌려준다(이 약속에서 수를 계산에 쓰는 일이 없다).
        public static bool TryParse(string line, out Dictionary<string, string?> fields)
        {
            fields = new Dictionary<string, string?>(StringComparer.Ordinal);
            var reader = new Reader(line);
            try
            {
                reader.SkipSpace();
                reader.Expect('{');
                reader.SkipSpace();
                if (reader.Peek() == '}')
                {
                    reader.Next();
                }
                else
                {
                    while (true)
                    {
                        reader.SkipSpace();
                        string key = reader.ReadString();
                        reader.SkipSpace();
                        reader.Expect(':');
                        reader.SkipSpace();
                        fields[key] = reader.ReadValue();
                        reader.SkipSpace();
                        char next = reader.Next();
                        if (next == '}')
                        {
                            break;
                        }
                        if (next != ',')
                        {
                            return false;
                        }
                    }
                }
                reader.SkipSpace();
                return reader.AtEnd;
            }
            catch (FormatException)
            {
                return false;
            }
        }

        // 적은 순서대로 한 줄로 쓴다. 값은 string · bool · 정수 · null 만 받는다.
        public static string Write(params KeyValuePair<string, object?>[] fields)
        {
            var text = new StringBuilder("{");
            for (int i = 0; i < fields.Length; i++)
            {
                if (i > 0)
                {
                    text.Append(',');
                }
                AppendString(text, fields[i].Key);
                text.Append(':');
                AppendValue(text, fields[i].Value);
            }
            return text.Append('}').ToString();
        }

        public static KeyValuePair<string, object?> Field(string key, object? value)
        {
            return new KeyValuePair<string, object?>(key, value);
        }

        private static void AppendValue(StringBuilder text, object? value)
        {
            switch (value)
            {
                case null:
                    text.Append("null");
                    break;
                case string s:
                    AppendString(text, s);
                    break;
                case bool b:
                    text.Append(b ? "true" : "false");
                    break;
                case int n:
                    text.Append(n.ToString(CultureInfo.InvariantCulture));
                    break;
                case long n:
                    text.Append(n.ToString(CultureInfo.InvariantCulture));
                    break;
                default:
                    throw new ArgumentException("쓸 수 없는 값: " + value.GetType().Name);
            }
        }

        private static void AppendString(StringBuilder text, string value)
        {
            text.Append('"');
            foreach (char c in value)
            {
                switch (c)
                {
                    case '"': text.Append("\\\""); break;
                    case '\\': text.Append("\\\\"); break;
                    case '\n': text.Append("\\n"); break;
                    case '\r': text.Append("\\r"); break;
                    case '\t': text.Append("\\t"); break;
                    default:
                        // 줄바꿈 같은 제어 글자가 그대로 나가면 "한 줄에 한 건"이 깨진다.
                        if (c < 0x20 || c == '\u2028' || c == '\u2029')
                        {
                            text.Append("\\u").Append(((int)c).ToString("x4", CultureInfo.InvariantCulture));
                        }
                        else
                        {
                            text.Append(c);
                        }
                        break;
                }
            }
            text.Append('"');
        }

        private sealed class Reader
        {
            private readonly string _text;
            private int _at;

            public Reader(string text)
            {
                _text = text;
            }

            public bool AtEnd => _at >= _text.Length;

            public char Peek()
            {
                return AtEnd ? throw new FormatException() : _text[_at];
            }

            public char Next()
            {
                char c = Peek();
                _at++;
                return c;
            }

            public void Expect(char wanted)
            {
                if (Next() != wanted)
                {
                    throw new FormatException();
                }
            }

            public void SkipSpace()
            {
                while (!AtEnd && (_text[_at] == ' ' || _text[_at] == '\t' || _text[_at] == '\r' || _text[_at] == '\n'))
                {
                    _at++;
                }
            }

            public string? ReadValue()
            {
                char c = Peek();
                if (c == '"')
                {
                    return ReadString();
                }
                int start = _at;
                while (!AtEnd && _text[_at] != ',' && _text[_at] != '}' && _text[_at] != ' ')
                {
                    _at++;
                }
                string word = _text.Substring(start, _at - start);
                if (word == "null")
                {
                    return null;
                }
                if (word == "true" || word == "false")
                {
                    return word;
                }
                // 객체 · 배열 같은 것은 여기서 걸린다.
                if (!double.TryParse(word, NumberStyles.Float, CultureInfo.InvariantCulture, out _))
                {
                    throw new FormatException();
                }
                return word;
            }

            public string ReadString()
            {
                Expect('"');
                var value = new StringBuilder();
                while (true)
                {
                    char c = Next();
                    if (c == '"')
                    {
                        return value.ToString();
                    }
                    if (c < 0x20)
                    {
                        throw new FormatException();
                    }
                    if (c != '\\')
                    {
                        value.Append(c);
                        continue;
                    }
                    char escaped = Next();
                    switch (escaped)
                    {
                        case '"': value.Append('"'); break;
                        case '\\': value.Append('\\'); break;
                        case '/': value.Append('/'); break;
                        case 'b': value.Append('\b'); break;
                        case 'f': value.Append('\f'); break;
                        case 'n': value.Append('\n'); break;
                        case 'r': value.Append('\r'); break;
                        case 't': value.Append('\t'); break;
                        case 'u': value.Append(ReadHex()); break;
                        default: throw new FormatException();
                    }
                }
            }

            private char ReadHex()
            {
                if (_at + 4 > _text.Length)
                {
                    throw new FormatException();
                }
                string hex = _text.Substring(_at, 4);
                _at += 4;
                if (!ushort.TryParse(hex, NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out ushort code))
                {
                    throw new FormatException();
                }
                return (char)code;
            }
        }
    }
}
