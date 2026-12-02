using System;
using System.Runtime.InteropServices;
using KeyphoneHelper.Core;

namespace KeyphoneHelper
{
    // 키폰 부품(OCX)이 이벤트를 보내는 창구. 식별자는 부품 안의 형식 정보에서, 번호와 인자 모양은 업체 샘플의 이벤트 표에서 가져왔다.
    // 글은 모두 참조로 넘어온다(BSTR*).
    [ComImport]
    [Guid("97B495AF-FF42-46BF-9C8A-16D97650701D")]
    [InterfaceType(ComInterfaceType.InterfaceIsIDispatch)]
    public interface IOcxEvents
    {
        [DispId(101)]
        void SendRingEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(102)]
        void SendChannelListEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(103)]
        void SendChannelOutEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(104)]
        void SendNetworkErrorEvent();

        [DispId(105)]
        void SendLoginResultEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(106)]
        void SendCommandResultEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(107)]
        void SendEtcEvent([MarshalAs(UnmanagedType.BStr)] ref string name, [MarshalAs(UnmanagedType.BStr)] ref string value);

        [DispId(108)]
        void SendSMSEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(109)]
        void SendPeerMsgEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(110)]
        void SendDtmfEvent([MarshalAs(UnmanagedType.BStr)] ref string data);

        [DispId(111)]
        void SendCmdErrorEvent([MarshalAs(UnmanagedType.BStr)] ref string name, [MarshalAs(UnmanagedType.BStr)] ref string value);
    }

    // 부품이 부르는 쪽. 받은 것을 종류만 붙여 그대로 넘긴다 — 풀이는 바깥이 한다.
    [ComVisible(true)]
    [ClassInterface(ClassInterfaceType.None)]
    public sealed class OcxEventSink : IOcxEvents
    {
        private readonly Action<KeyphoneEvent> _raise;

        public OcxEventSink(Action<KeyphoneEvent> raise)
        {
            _raise = raise;
        }

        public void SendRingEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.Ring, data));
        }

        public void SendChannelListEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.ChannelList, data));
        }

        public void SendChannelOutEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.ChannelOut, data));
        }

        public void SendNetworkErrorEvent()
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.NetworkError));
        }

        public void SendLoginResultEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.LoginResult, data));
        }

        public void SendCommandResultEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.CommandResult, data));
        }

        public void SendEtcEvent(ref string name, ref string value)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.Etc, value, name));
        }

        public void SendSMSEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.Sms, data));
        }

        public void SendPeerMsgEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.PeerMessage, data));
        }

        public void SendDtmfEvent(ref string data)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.Dtmf, data));
        }

        public void SendCmdErrorEvent(ref string name, ref string value)
        {
            _raise(new KeyphoneEvent(KeyphoneEventKind.CommandError, value, name));
        }
    }
}
