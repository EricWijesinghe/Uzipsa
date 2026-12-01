using Xunit;

namespace KeyphoneHelper.Core.Tests
{
    public class ExtensionTests
    {
        [Theory(DisplayName = "내선 칸에서 뒤쪽의 숫자만 내선 번호로 추린다. 끝이 숫자가 아니면 받은 대로 둔다")]
        [InlineData("101a3321", "3321")]
        [InlineData("3321", "3321")]
        [InlineData("SIP/101a3321", "3321")]
        [InlineData("3321a", "3321a")]
        [InlineData("abc", "abc")]
        [InlineData(null, null)]
        public void Number(string? raw, string? expected)
        {
            Assert.Equal(expected, Extension.Number(raw));
        }
    }
}
