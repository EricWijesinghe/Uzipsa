using System.Collections.Generic;
using Xunit;

namespace KeyphoneHelper.Core.Tests
{
    public class FlatJsonTests
    {
        private static Dictionary<string, string?> Parse(string line)
        {
            Assert.True(FlatJson.TryParse(line, out Dictionary<string, string?> fields));
            return fields;
        }

        [Fact(DisplayName = "글자 · 수 · 참거짓 · null 값을 읽는다")]
        public void Reads_flat_values()
        {
            Dictionary<string, string?> fields = Parse(" { \"type\" : \"login\", \"n\": 12, \"ok\":true, \"none\":null } ");

            Assert.Equal("login", fields["type"]);
            Assert.Equal("12", fields["n"]);
            Assert.Equal("true", fields["ok"]);
            Assert.Null(fields["none"]);
        }

        [Fact(DisplayName = "빈 객체도 읽는다")]
        public void Reads_empty_object()
        {
            Assert.Empty(Parse("{}"));
        }

        [Fact(DisplayName = "따옴표 · 역슬래시 · 줄바꿈 · 유니코드로 적힌 글자를 되돌린다")]
        public void Reads_escapes()
        {
            Dictionary<string, string?> fields = Parse("{\"password\":\"a\\\"b\\\\c\\/d\\n\\t\\u0041\\uac00\"}");

            Assert.Equal("a\"b\\c/d\n\tA가", fields["password"]);
        }

        [Theory(DisplayName = "모양이 맞지 않으면 읽지 않는다")]
        [InlineData("")]
        [InlineData("login")]
        [InlineData("{\"type\":\"login\"")]
        [InlineData("{\"type\":\"login\"} 뒤에 더")]
        [InlineData("{\"type\":{\"a\":1}}")]
        [InlineData("{\"type\":[1,2]}")]
        [InlineData("{\"type\":login}")]
        [InlineData("{type:\"login\"}")]
        [InlineData("{\"a\":\"b\" \"c\":\"d\"}")]
        [InlineData("{\"a\":\"\\x\"}")]
        [InlineData("{\"a\":\"\\u12\"}")]
        public void Rejects_malformed(string line)
        {
            Assert.False(FlatJson.TryParse(line, out _));
        }

        [Fact(DisplayName = "적은 순서대로 한 줄로 쓴다")]
        public void Writes_in_order()
        {
            string line = FlatJson.Write(FlatJson.Field("type", "answered"), FlatJson.Field("callerNumber", null),
                FlatJson.Field("rang", true), FlatJson.Field("count", 3));

            Assert.Equal("{\"type\":\"answered\",\"callerNumber\":null,\"rang\":true,\"count\":3}", line);
        }

        [Fact(DisplayName = "줄바꿈과 제어 글자는 풀어 적어 한 줄을 지킨다. 한글은 그대로 쓴다")]
        public void Writes_escapes()
        {
            string line = FlatJson.Write(FlatJson.Field("message", "가\"나\\다\n라\u0001마\u2028바"));

            Assert.Equal("{\"message\":\"가\\\"나\\\\다\\n라\\u0001마\\u2028바\"}", line);
            Assert.DoesNotContain('\n', line);
        }

        [Fact(DisplayName = "쓴 것을 다시 읽으면 같은 글자다")]
        public void Round_trips()
        {
            string password = "p\"a\\s/s\twörd 가나 \u2028 끝";

            Dictionary<string, string?> fields = Parse(FlatJson.Write(FlatJson.Field("password", password)));

            Assert.Equal(password, fields["password"]);
        }
    }
}
