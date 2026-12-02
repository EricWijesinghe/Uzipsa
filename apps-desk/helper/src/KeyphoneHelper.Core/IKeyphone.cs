using System;

namespace KeyphoneHelper.Core
{
    // 키폰 부품이 내는 이벤트의 종류. 이름은 부품의 이벤트 이름을 따른다.
    public enum KeyphoneEventKind
    {
        Ring,
        ChannelList,
        ChannelOut,
        LoginResult,
        NetworkError,
        CommandResult,
        Etc,
        Sms,
        PeerMessage,
        Dtmf,
        CommandError,
    }

    public sealed class KeyphoneEvent
    {
        public KeyphoneEvent(KeyphoneEventKind kind, string? data = null, string? name = null)
        {
            Kind = kind;
            Data = data ?? string.Empty;
            Name = name;
        }

        public KeyphoneEventKind Kind { get; }

        // 이벤트에 실려 온 글 그대로.
        public string Data { get; }

        // Etc · CommandError 에만 있다(이벤트 이름 · 실패한 명령).
        public string? Name { get; }
    }

    // 키폰 부품을 감싼 얇은 껍데기. 진짜는 Windows 에서만 돌고, 테스트는 가짜를 쓴다.
    // 부품의 동작 가운데 문서에 없는 것은 여기 안쪽이 아니라 바깥(추적기)에서 다뤄, 실제와 다르면 한 곳만 고치게 한다.
    public interface IKeyphone
    {
        // 부품을 만들지 못했으면(등록돼 있지 않음 등) 까닭. 쓸 수 있으면 null.
        string? Unavailable { get; }

        // 그 까닭이 "이 PC 에 부품이 등록돼 있지 않다"인가. 등록하면 풀리는 것과 그 밖을 가른다.
        bool NotInstalled { get; }

        event Action<KeyphoneEvent>? Event;

        // seedEncryption 이 참이면 주고받는 글을 Seed 로 암호화하게 한 뒤 로그인한다.
        // 돌려주는 것은 부품이 로그인 요청에 바로 답한 값(글자로). 로그인이 됐는지는 이벤트로 온다.
        string Login(string id, string password, bool seedEncryption);

        void Logout();

        void StartRecord();

        void StopRecord();

        // 답은 이벤트로 온다. 인자의 뜻과 답의 모양은 문서에 없어 실제 키폰에서 확인한다.
        void RequestRecordList(string inOut, string start, string end, string search);
    }
}
