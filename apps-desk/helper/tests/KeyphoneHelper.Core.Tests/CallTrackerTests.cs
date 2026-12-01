using Xunit;

namespace KeyphoneHelper.Core.Tests
{
    // 이벤트의 글은 업체 매뉴얼의 "주요 기능별 이벤트 예시"에서 가져왔다(번호만 가짜로 바꿈).
    public class CallTrackerTests
    {
        private const string Ring = "RINGEVENT|ISDIAL:0|CHANNEL:SIP/3321-09b2a738|RECHANNEL:SIP/gw2.eicn-09b559d8|INEXTEN:null|AGENT:3321|CALLERID:01012340001|UNIQUEID:1319339116.486";
        private const string Connected = "CHANNELLIST|CHANNEL1:SIP/gw2.eicn-09b559d8|CHANNEL2:SIP/3321-09b25a90|CALLER1ID:01012340001|CALLER2ID:3321|INEXTEN:07012340001|UNIQUEID1:1319339116.486|UNIQUEID2:1319339122.488";
        private const string Out = "CHANNELOUT|CHANNEL:SIP/3321-09b25a90|RECHANNEL:SIP/gw2.eicn-09b559d8|UNIQUEID:1319339122.488|SRCUNIQUEID:1319339116.486|HCAUSE:16";

        private static CallTracker LoggedIn()
        {
            var tracker = new CallTracker();
            tracker.LoggedIn("3321");
            return tracker;
        }

        private static KeyphonePayload P(string raw)
        {
            return KeyphonePayload.Parse(raw);
        }

        [Fact(DisplayName = "걸려 온 전화: 벨 → 받음(내 벨이 울리다 받음) → 끝(받았던 통화)")]
        public void Inbound_call()
        {
            CallTracker tracker = LoggedIn();

            CallSignal? ring = tracker.OnRing(P(Ring));
            CallSignal? answered = tracker.OnChannelList(P(Connected));
            CallSignal? ended = tracker.OnChannelOut(P(Out));

            Assert.NotNull(ring);
            Assert.Equal(CallSignalKind.Ring, ring.Kind);
            Assert.Equal("01012340001", ring.CallerNumber);
            Assert.Equal("1319339116.486", ring.UniqueId);
            Assert.NotNull(answered);
            Assert.Equal(CallSignalKind.Answered, answered.Kind);
            Assert.Equal("01012340001", answered.CallerNumber);
            Assert.Equal("1319339116.486", answered.UniqueId);
            Assert.True(answered.Flag);
            Assert.NotNull(ended);
            Assert.Equal(CallSignalKind.Ended, ended.Kind);
            Assert.Equal("1319339116.486", ended.UniqueId);
            Assert.True(ended.Flag);
            Assert.Equal("16", ended.Cause);
        }

        [Fact(DisplayName = "내가 건 전화는 벨도 연결도 종료도 알리지 않는다")]
        public void Outbound_call_is_silent()
        {
            CallTracker tracker = LoggedIn();

            Assert.Null(tracker.OnRing(P("RINGEVENT|ISDIAL:1|CHANNEL:SIP/gw2.eicn-09b25a90|RECHANNEL:SIP/3321-09b559d8|INEXTEN:null|AGENT:3321|CALLERID:01012340002|UNIQUEID:1319339029.484")));
            Assert.Null(tracker.OnChannelList(P("CHANNELLIST|CHANNEL1:SIP/3321-09b559d8|CHANNEL2:SIP/gw2.eicn-09b25a90|CALLER1ID:07012340001|CALLER2ID:01012340002|INEXTEN:null|UNIQUEID1:1319339029.484|UNIQUEID2:1319339029.485")));
            Assert.Null(tracker.OnChannelOut(P("CHANNELOUT|CHANNEL:SIP/3321-09b559d8|RECHANNEL:SIP/3321-09b559d8|UNIQUEID:1319339029.484|SRCUNIQUEID:1319339029.484|HCAUSE:16")));
        }

        [Fact(DisplayName = "내선끼리의 통화: 받은 쪽은 받음을 알리고, 건 쪽은 알리지 않는다")]
        public void Internal_call_both_sides()
        {
            const string ring = "RINGEVENT|ISDIAL:{0}|CHANNEL:SIP/3321-09b4afc0|RECHANNEL:SIP/3322-09b2d358|INEXTEN:null|AGENT:{1}|CALLERID:{2}|UNIQUEID:1319339499.489";
            const string connected = "CHANNELLIST|CHANNEL1:SIP/3322-09b2d358|CHANNEL2:SIP/3321-09b559d8|CALLER1ID:3322|CALLER2ID:3321|INEXTEN:null|UNIQUEID1:1319339499.489|UNIQUEID2:1319339504.491";
            CallTracker callee = LoggedIn();
            var caller = new CallTracker();
            caller.LoggedIn("3322");

            Assert.NotNull(callee.OnRing(P(string.Format(ring, "0", "3321", "3322"))));
            CallSignal? answered = callee.OnChannelList(P(connected));
            CallSignal? ended = callee.OnChannelOut(P("CHANNELOUT|CHANNEL:SIP/3321-09b559d8|RECHANNEL:SIP/3322-09b2d358|UNIQUEID:1319339504.491|SRCUNIQUEID:1319339499.489|HCAUSE:16"));

            Assert.NotNull(answered);
            Assert.Equal("3322", answered.CallerNumber);
            Assert.NotNull(ended);
            Assert.True(ended.Flag);
            Assert.Null(caller.OnRing(P(string.Format(ring, "1", "3322", "3321"))));
            Assert.Null(caller.OnChannelList(P(connected)));
            Assert.Null(caller.OnChannelOut(P("CHANNELOUT|CHANNEL:SIP/3322-09b2d358|RECHANNEL:SIP/3322-09b2d358|UNIQUEID:1319339499.489|SRCUNIQUEID:1319339499.489|HCAUSE:16")));
        }

        [Fact(DisplayName = "내선에 앞머리가 붙어 와도, 번호 칸 · 채널 이름이 어느 모양이든 내가 건 쪽인지 알아본다")]
        public void Prefixed_exten()
        {
            var tracker = new CallTracker();
            tracker.LoggedIn("101a3322");

            Assert.Null(tracker.OnChannelList(P("CHANNELLIST|CHANNEL1:SIP/101a3322-09b2d358|CHANNEL2:SIP/gw2.eicn-09b25a90|CALLER1ID:07012340002|CALLER2ID:01012340002|UNIQUEID1:9.1|UNIQUEID2:9.2")));
            Assert.Null(tracker.OnChannelList(P("CHANNELLIST|CHANNEL1:SIP/3322-09b2d358|CHANNEL2:SIP/gw2.eicn-09b25a90|CALLER1ID:07012340002|CALLER2ID:01012340002|UNIQUEID1:9.3|UNIQUEID2:9.4")));
            Assert.Null(tracker.OnChannelList(P("CHANNELLIST|CHANNEL1:SIP/peer-09b2d358|CHANNEL2:SIP/gw2.eicn-09b25a90|CALLER1ID:3322|CALLER2ID:01012340002|UNIQUEID1:9.5|UNIQUEID2:9.6")));
            Assert.NotNull(tracker.OnChannelList(P("CHANNELLIST|CHANNEL1:SIP/gw2.eicn-09b25a90|CHANNEL2:SIP/101a3322-09b2d358|CALLER1ID:01012340002|CALLER2ID:3322|UNIQUEID1:9.7|UNIQUEID2:9.8")));
        }

        [Fact(DisplayName = "벨만 울리다 끝나면 받지 않은 채 끝났다고 알린다")]
        public void Ring_without_answer()
        {
            CallTracker tracker = LoggedIn();
            tracker.OnRing(P(Ring));

            CallSignal? ended = tracker.OnChannelOut(P("CHANNELOUT|CHANNEL:SIP/3321-09b2a738|UNIQUEID:1319339117.487|HCAUSE:19"));

            Assert.NotNull(ended);
            Assert.Equal(CallSignalKind.Ended, ended.Kind);
            Assert.False(ended.Flag);
            Assert.Equal("1319339116.486", ended.UniqueId);
            Assert.Equal("19", ended.Cause);
        }

        [Fact(DisplayName = "내 벨이 울린 적 없는 전화를 받으면(당겨받음) 벨 없이 받았다고 알린다")]
        public void Answered_without_ring()
        {
            CallTracker tracker = LoggedIn();

            CallSignal? answered = tracker.OnChannelList(P(Connected));

            Assert.NotNull(answered);
            Assert.False(answered.Flag);
            Assert.Equal("01012340001", answered.CallerNumber);
        }

        [Fact(DisplayName = "어느 쪽이 나인지 알 수 없는 연결은 받은 것으로 알린다")]
        public void Ambiguous_connection_counts_as_answered()
        {
            CallTracker tracker = LoggedIn();

            CallSignal? answered = tracker.OnChannelList(P("CHANNELLIST|CHANNEL1:SIP/gw2.eicn-0a|CHANNEL2:SIP/101a3321-0b|CALLER1ID:01012340001|CALLER2ID:07012340001|UNIQUEID1:1.1|UNIQUEID2:1.2"));

            Assert.NotNull(answered);
            Assert.Equal(CallSignalKind.Answered, answered.Kind);
        }

        [Fact(DisplayName = "번호를 숨긴 전화는 번호 없이 알린다")]
        public void Hidden_caller()
        {
            CallTracker tracker = LoggedIn();

            CallSignal? ring = tracker.OnRing(P("RINGEVENT|ISDIAL:0|CHANNEL:SIP/3321-01|CALLERID:|UNIQUEID:2.1"));
            CallSignal? answered = tracker.OnChannelList(P("CHANNELLIST|CHANNEL2:SIP/3321-02|CALLER2ID:3321|UNIQUEID1:2.1|UNIQUEID2:2.2"));

            Assert.NotNull(ring);
            Assert.Null(ring.CallerNumber);
            Assert.NotNull(answered);
            Assert.Null(answered.CallerNumber);
            Assert.True(answered.Flag);
        }

        [Fact(DisplayName = "종료 이벤트에 건 쪽 열쇠가 없어도 내 채널이 끝났으면 통화가 끝난 것이다")]
        public void Ended_by_my_channel()
        {
            CallTracker tracker = LoggedIn();
            tracker.OnRing(P(Ring));
            tracker.OnChannelList(P(Connected));

            CallSignal? ended = tracker.OnChannelOut(P("CHANNELOUT|CHANNEL:SIP/3321-09b25a90|HCAUSE:16"));

            Assert.NotNull(ended);
            Assert.True(ended.Flag);
        }

        [Fact(DisplayName = "상관없는 채널의 종료는 알리지 않는다")]
        public void Unrelated_channel_out()
        {
            CallTracker tracker = LoggedIn();
            tracker.OnRing(P(Ring));

            Assert.Null(tracker.OnChannelOut(P("CHANNELOUT|CHANNEL:SIP/9999-01|UNIQUEID:9.9|SRCUNIQUEID:9.8|HCAUSE:16")));
        }

        [Fact(DisplayName = "같은 종료가 두 번 와도 한 번만 알린다")]
        public void Ended_once()
        {
            CallTracker tracker = LoggedIn();
            tracker.OnRing(P(Ring));
            tracker.OnChannelList(P(Connected));

            Assert.NotNull(tracker.OnChannelOut(P(Out)));
            Assert.Null(tracker.OnChannelOut(P(Out)));
        }

        [Fact(DisplayName = "쥐고 있던 것을 버리면 그 뒤의 종료는 알리지 않는다")]
        public void Reset_forgets_calls()
        {
            CallTracker tracker = LoggedIn();
            tracker.OnRing(P(Ring));
            tracker.OnChannelList(P(Connected));

            tracker.Reset();

            Assert.Null(tracker.OnChannelOut(P(Out)));
        }
    }
}
