using Xunit;

namespace KeyphoneHelper.Core.Tests
{
    public class KeyphonePayloadTests
    {
        [Fact(DisplayName = "맨 앞은 이름이고 나머지는 키와 값이다")]
        public void Parses_name_and_fields()
        {
            KeyphonePayload payload = KeyphonePayload.Parse(
                "RINGEVENT|ISDIAL:0|CHANNEL:SIP/3321-09b2a738|RECHANNEL:SIP/gw2.eicn-09b559d8|INEXTEN:null|AGENT:3321|CALLERID:01012340001|UNIQUEID:1319339116.486");

            Assert.Equal("RINGEVENT", payload.Name);
            Assert.Equal("0", payload.Get("ISDIAL"));
            Assert.Equal("SIP/3321-09b2a738", payload.Get("CHANNEL"));
            Assert.Equal("01012340001", payload.Get("CALLERID"));
            Assert.Equal("1319339116.486", payload.Get("UNIQUEID"));
        }

        [Fact(DisplayName = "빈 값과 null 이라고 적힌 값, 없는 키는 없는 것으로 본다")]
        public void Empty_and_null_are_missing()
        {
            KeyphonePayload payload = KeyphonePayload.Parse("CHANNELLIST|INEXTEN:|CALLER1ID:null|CALLER2ID:3321");

            Assert.Null(payload.Get("INEXTEN"));
            Assert.Null(payload.Get("CALLER1ID"));
            Assert.Null(payload.Get("UNIQUEID1"));
            Assert.Equal("3321", payload.Get("CALLER2ID"));
        }

        [Fact(DisplayName = "값 안의 쌍점은 값의 일부다")]
        public void Colon_in_value()
        {
            KeyphonePayload payload = KeyphonePayload.Parse("CMDRESULT|CMD:GETCALLHISTORY|RES:2011-11-12 20:39:19^3456");

            Assert.Equal("GETCALLHISTORY", payload.Get("CMD"));
            Assert.Equal("2011-11-12 20:39:19^3456", payload.Get("RES"));
        }

        [Fact(DisplayName = "키는 대소문자를 가리지 않는다")]
        public void Keys_ignore_case()
        {
            Assert.Equal("1", KeyphonePayload.Parse("LOGINRESULT|Status:1").Get("STATUS"));
        }

        [Fact(DisplayName = "빈 글이나 없는 글도 읽는다")]
        public void Empty_text()
        {
            Assert.Equal(string.Empty, KeyphonePayload.Parse(null).Name);
            Assert.Equal(string.Empty, KeyphonePayload.Parse("").Raw);
        }
    }
}
