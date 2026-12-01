using Xunit;

namespace KeyphoneHelper.Core.Tests
{
    public class NumberMaskTests
    {
        private const string Own = "07012340001";

        [Fact(DisplayName = "고객 번호는 앞 세 자리와 끝 네 자리만 남긴다")]
        public void Masks_customer_numbers()
        {
            Assert.Equal("CALLERID:010****0001|X", NumberMask.Mask("CALLERID:01012340001|X", Own));
            Assert.Equal("CALLER1ID:021**5678", NumberMask.Mask("CALLER1ID:021235678", Own));
            Assert.Equal("070****0002", NumberMask.Mask("07012340002", Own));
        }

        [Fact(DisplayName = "내 키폰 번호는 가리지 않는다")]
        public void Keeps_own_number()
        {
            Assert.Equal("INEXTEN:07012340001|CALLERID:010****0001",
                NumberMask.Mask("INEXTEN:07012340001|CALLERID:01012340001", Own));
        }

        [Fact(DisplayName = "채널 이름과 UNIQUEID 의 숫자는 건드리지 않는다")]
        public void Leaves_other_digits()
        {
            const string text = "CHANNEL:SIP/10013458-46b4|UNIQUEID:1315457785.80|SRCUNIQUEID:0315457785.11238|AGENT:3321";

            Assert.Equal(text, NumberMask.Mask(text, Own));
        }

        [Fact(DisplayName = "내 번호를 모를 때는 전화번호 모양이면 모두 가린다")]
        public void Without_own_number()
        {
            Assert.Equal("070****0001", NumberMask.Mask("07012340001", null));
        }
    }
}
