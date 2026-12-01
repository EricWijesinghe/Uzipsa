using System;
using System.Collections.Generic;

namespace KeyphoneHelper.Core
{
    // 키폰 부품의 이벤트(벨 · 통화 연결 · 채널 종료)를 "걸려 온 전화의 벨 · 받음 · 끝"으로 바꾼다.
    // 거는 전화는 알리지 않는다 — 서버는 받는 전화만 다룬다.
    // 이벤트를 잇는 열쇠는 건 쪽 채널의 UNIQUEID 다: 벨의 UNIQUEID = 연결의 UNIQUEID1 = 종료의 SRCUNIQUEID(매뉴얼의 예).
    // 매뉴얼이 "PBX 사용 유형에 따라 정보가 조금 다를 수 있다"고 적어서, 한 칸이 비어도 다른 칸으로 맞춰 보게 느슨하게 짰다.
    public sealed class CallTracker
    {
        // 건 쪽 UNIQUEID → 벨. 내 벨이 울리는 동안만 쥔다.
        private readonly Dictionary<string, Ringing> _ringing = new Dictionary<string, Ringing>(StringComparer.Ordinal);
        // 내가 건 전화의 UNIQUEID. 그 전화의 연결 · 종료를 받는 전화로 잘못 알리지 않으려고 쥔다.
        private readonly HashSet<string> _outgoing = new HashSet<string>(StringComparer.Ordinal);
        private Talking? _talking;

        // 로그인 결과가 알려 준 내 내선(받은 그대로). 연결 이벤트에서 어느 쪽이 나인지 가린다.
        public string? Exten { get; private set; }

        // 앞머리를 뗀 내선 번호. 번호 칸 · 채널 이름이 어느 모양으로 올지 몰라 둘 다로 맞춰 본다.
        private string? _number;

        public void LoggedIn(string? exten)
        {
            Exten = exten;
            _number = Extension.Number(exten);
            Reset();
        }

        // 연결이 끊기면 그 사이의 이벤트를 놓쳤을 수 있다. 쥐고 있던 것을 버린다.
        public void Reset()
        {
            _ringing.Clear();
            _outgoing.Clear();
            _talking = null;
        }

        public CallSignal? OnRing(KeyphonePayload payload)
        {
            string? uniqueId = payload.Get("UNIQUEID");
            if (payload.Get("ISDIAL") == "1")
            {
                if (uniqueId != null)
                {
                    _outgoing.Add(uniqueId);
                }
                return null;
            }
            string? caller = payload.Get("CALLERID");
            if (uniqueId != null)
            {
                _ringing[uniqueId] = new Ringing(caller, payload.Get("CHANNEL"));
            }
            return CallSignal.Ring(caller, uniqueId);
        }

        public CallSignal? OnChannelList(KeyphonePayload payload)
        {
            string? sourceId = payload.Get("UNIQUEID1");
            bool iAmCallee = IsMe(payload.Get("CALLER2ID"), payload.Get("CHANNEL2"));
            bool iAmCaller = (sourceId != null && _outgoing.Contains(sourceId))
                || IsMe(payload.Get("CALLER1ID"), payload.Get("CHANNEL1"));
            // 내가 건 쪽이 분명할 때만 거는 전화로 본다. 애매하면 받은 것으로 알린다 —
            // 당겨받은 통화가 어떤 모양으로 오는지 아직 모르고, 잘못 알린 것은 서버가 맞는 전화가 없다며 버린다.
            if (iAmCaller && !iAmCallee)
            {
                if (sourceId != null)
                {
                    _outgoing.Add(sourceId);
                }
                return null;
            }
            bool rang = false;
            string? caller = payload.Get("CALLER1ID");
            if (sourceId != null && _ringing.TryGetValue(sourceId, out Ringing? ring))
            {
                rang = true;
                caller = caller ?? ring.Caller;
                _ringing.Remove(sourceId);
            }
            _talking = new Talking(sourceId, payload.Get("UNIQUEID2"), payload.Get("CHANNEL2"));
            return CallSignal.Answered(caller, sourceId, rang);
        }

        public CallSignal? OnChannelOut(KeyphonePayload payload)
        {
            string? uniqueId = payload.Get("UNIQUEID");
            string? sourceId = payload.Get("SRCUNIQUEID");
            string? channel = payload.Get("CHANNEL");
            string? cause = payload.Get("HCAUSE");

            if (_talking != null && _talking.Matches(uniqueId, sourceId, channel))
            {
                string? id = _talking.SourceId;
                _talking = null;
                return CallSignal.Ended(id, true, cause);
            }
            string? ringKey = FindRinging(uniqueId, sourceId, channel);
            if (ringKey != null)
            {
                _ringing.Remove(ringKey);
                return CallSignal.Ended(ringKey, false, cause);
            }
            if (uniqueId != null)
            {
                _outgoing.Remove(uniqueId);
            }
            if (sourceId != null)
            {
                _outgoing.Remove(sourceId);
            }
            return null;
        }

        private string? FindRinging(string? uniqueId, string? sourceId, string? channel)
        {
            if (sourceId != null && _ringing.ContainsKey(sourceId))
            {
                return sourceId;
            }
            if (uniqueId != null && _ringing.ContainsKey(uniqueId))
            {
                return uniqueId;
            }
            if (channel != null)
            {
                foreach (KeyValuePair<string, Ringing> each in _ringing)
                {
                    if (each.Value.Channel == channel)
                    {
                        return each.Key;
                    }
                }
            }
            return null;
        }

        // 번호 칸이 내 내선이거나, 채널 이름이 "SIP/내선-…" 이면 나다.
        private bool IsMe(string? callerId, string? channel)
        {
            return IsMe(Exten, callerId, channel) || IsMe(_number, callerId, channel);
        }

        private static bool IsMe(string? exten, string? callerId, string? channel)
        {
            if (exten == null)
            {
                return false;
            }
            if (callerId == exten)
            {
                return true;
            }
            return channel != null && channel.StartsWith("SIP/" + exten + "-", StringComparison.OrdinalIgnoreCase);
        }

        private sealed class Ringing
        {
            public Ringing(string? caller, string? channel)
            {
                Caller = caller;
                Channel = channel;
            }

            public string? Caller { get; }

            public string? Channel { get; }
        }

        private sealed class Talking
        {
            private readonly string? _myId;
            private readonly string? _myChannel;

            public Talking(string? sourceId, string? myId, string? myChannel)
            {
                SourceId = sourceId;
                _myId = myId;
                _myChannel = myChannel;
            }

            public string? SourceId { get; }

            public bool Matches(string? uniqueId, string? sourceId, string? channel)
            {
                if (SourceId != null && (sourceId == SourceId || uniqueId == SourceId))
                {
                    return true;
                }
                if (_myId != null && uniqueId == _myId)
                {
                    return true;
                }
                // 열쇠가 하나도 안 맞아도, 통화 중에 내 채널이 끝났으면 그 통화가 끝난 것이다(키폰은 한 번에 한 통화만 한다).
                return _myChannel != null && channel == _myChannel;
            }
        }
    }

    public enum CallSignalKind
    {
        Ring,
        Answered,
        Ended,
    }

    // 상담사 프로그램에 알릴 것 한 건.
    public sealed class CallSignal
    {
        private CallSignal(CallSignalKind kind, string? callerNumber, string? uniqueId, bool flag, string? cause)
        {
            Kind = kind;
            CallerNumber = callerNumber;
            UniqueId = uniqueId;
            Flag = flag;
            Cause = cause;
        }

        public CallSignalKind Kind { get; }

        // 키폰이 알려 준 상대 번호 그대로. 모르면 null.
        public string? CallerNumber { get; }

        public string? UniqueId { get; }

        // Answered: 내 벨이 울리다 받았는가(아니면 당겨받은 것일 수 있다). Ended: 받았던 통화가 끝났는가(아니면 벨만 울리다 끝났다).
        public bool Flag { get; }

        // 끝난 이유(HCAUSE). 키폰이 준 값 그대로.
        public string? Cause { get; }

        public static CallSignal Ring(string? callerNumber, string? uniqueId)
        {
            return new CallSignal(CallSignalKind.Ring, callerNumber, uniqueId, false, null);
        }

        public static CallSignal Answered(string? callerNumber, string? uniqueId, bool rang)
        {
            return new CallSignal(CallSignalKind.Answered, callerNumber, uniqueId, rang, null);
        }

        public static CallSignal Ended(string? uniqueId, bool answered, string? cause)
        {
            return new CallSignal(CallSignalKind.Ended, null, uniqueId, answered, cause);
        }
    }
}
