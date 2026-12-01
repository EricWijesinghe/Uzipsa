using System;
using System.Collections.Generic;

namespace KeyphoneHelper.Core
{
    // 상담사 프로그램과 키폰 부품 사이. 한 줄짜리 명령을 받아 키폰에 시키고, 키폰의 이벤트를 한 줄짜리 알림으로 바꿔 내보낸다.
    //
    // 받는 것(한 줄에 하나):
    //   {"type":"login","id":"07012340001","password":"…","seed":true}   {"type":"logout"}
    //     seed 는 Seed 암호화를 쓸지. 빼면 쓴다.
    //   {"type":"startRecord"}   {"type":"stopRecord"}
    //   {"type":"recordList","inOut":"0","start":"20261113","end":"20261113","search":"9"}
    //   {"type":"quit"}
    // 내보내는 것:
    //   {"type":"ready","available":true}   부품을 못 쓰면: "available":false,"reason":"notInstalled" | "failed","message":"…"
    //   {"type":"loginSent","seed":true,"result":"True"}   로그인을 시킨 직후. result 는 부품이 바로 돌려준 값
    //   {"type":"login","ok":true,"status":"1","exten":"3321","peer":"101a3321"}   exten 은 내선 번호, peer 는 키폰이 알려 준 그대로
    //     실패: "ok":false,"reason":"notFound" | "wrongPassword" | "inUse" | "failed"
    //     inUse 는 다른 프로그램이 그 번호로 먼저 로그인해 있는 것이다. 그 프로그램이 나가면 된다.
    //   {"type":"ring","callerNumber":"01012345678","uniqueId":"…"}
    //   {"type":"answered","callerNumber":"…","uniqueId":"…","rang":true}
    //   {"type":"ended","uniqueId":"…","answered":true,"cause":"16"}
    //   {"type":"disconnected"}
    //   {"type":"commandResult","data":"CMDRESULT|CMD:MONITOR|ACT:START|RES:OK"}
    //   {"type":"record","action":"start","ok":true}   녹음 시작 · 끝을 시킨 결과(위의 글을 풀어 한 번 더 알린다). action 은 "start" | "stop"
    //   {"type":"commandError","command":"…","data":"…"}
    //   {"type":"other","name":"…","data":"…"}
    //   {"type":"error","reason":"badCommand" | "unavailable" | "keyphone","message":"…"}
    public sealed class HelperSession
    {
        private readonly IKeyphone _keyphone;
        private readonly Action<string> _send;
        private readonly CallTracker _tracker = new CallTracker();

        // 녹음을 시작하라고 시켜 놓고 결과를 기다리는 중인가. 그동안 온 명령 오류는 녹음을 시작하지 못한 것으로 본다.
        private bool _recordStarting;

        // 로그인을 시켜 놓고 됐는지 안 됐는지를 아직 모른다. 그동안 온 로그인 명령 오류는 로그인이 안 된 것이다 —
        // 실제 키폰은 비밀번호가 틀리면 로그인 결과를 보내지 않고 명령 오류로만 알린다.
        private bool _loggingIn;

        // 부품의 로그인 기능을 부르는 중이다. 실제 키폰은 그 안에서 실패를 알려 온다. 그때 알게 된 실패는
        // 부름이 끝난 뒤에 알리고 정리한다 — 부품이 아직 그 일을 하는 중에 끊으라고 다시 시키지 않는다.
        private bool _inLoginCall;
        private LoginFailure? _failedInCall;

        // 키폰에 붙으라고 시켰고 아직 그 연결을 정리하지 않았다. 정리는 한 번만 한다 —
        // 부품은 끊으라고 시킨 것에도 끊김 이벤트를 보낼 수 있어, 그것까지 끊김으로 치면 끝없이 돈다.
        private bool _open;

        public HelperSession(IKeyphone keyphone, Action<string> send)
        {
            _keyphone = keyphone;
            _send = send;
            _keyphone.Event += OnKeyphoneEvent;
        }

        // 그만하라는 명령을 받았다.
        public event Action? Quit;

        public void Start()
        {
            string? unavailable = _keyphone.Unavailable;
            Send(F("type", "ready"), F("available", unavailable == null),
                F("reason", unavailable == null ? null : _keyphone.NotInstalled ? "notInstalled" : "failed"),
                F("message", unavailable));
        }

        // 열어 둔 연결을 정리한다. 로그인이 안 됐을 때 · 끊겼을 때 · 끝날 때 부른다(업체 샘플이 같은 때에 끊는다).
        // 설명서에는 비정상으로 끊기면 부품이 스스로 다시 붙는 기능이 있다. 다시 붙는 것은 상담사 프로그램이
        // 보조 프로그램을 새로 띄워서 하므로 여기서는 끊어 둔다.
        public void Close()
        {
            _loggingIn = false;
            if (!_open)
            {
                return;
            }
            _open = false;
            try
            {
                _keyphone.Logout();
            }
            catch (Exception)
            {
                // 이미 끊긴 연결이다. 정리하지 못해도 보조 프로그램이 끝나면 같이 없어진다.
            }
        }

        public void HandleCommand(string line)
        {
            if (line.Trim().Length == 0)
            {
                return;
            }
            // 명령에는 비밀번호가 들어 있을 수 있다. 틀린 명령이어도 받은 글을 되돌려 적지 않는다.
            if (!FlatJson.TryParse(line, out Dictionary<string, string?> command)
                || !command.TryGetValue("type", out string? type) || type == null)
            {
                Send(F("type", "error"), F("reason", "badCommand"));
                return;
            }
            if (type == "quit")
            {
                Quit?.Invoke();
                return;
            }
            if (_keyphone.Unavailable != null)
            {
                Send(F("type", "error"), F("reason", "unavailable"), F("message", _keyphone.Unavailable));
                return;
            }
            try
            {
                Run(type, command);
            }
            catch (Exception error)
            {
                Send(F("type", "error"), F("reason", "keyphone"), F("message", error.Message));
                if (type == "startRecord")
                {
                    RecordResult("start", false);
                }
            }
        }

        private void Run(string type, Dictionary<string, string?> command)
        {
            switch (type)
            {
                case "login":
                    string? id = Text(command, "id");
                    string? password = Text(command, "password");
                    if (id == null || password == null)
                    {
                        Send(F("type", "error"), F("reason", "badCommand"));
                        return;
                    }
                    Login(id, password, Text(command, "seed") != "false");
                    break;
                case "logout":
                    // 붙어 있지 않아도 시킨 대로 끊는다. 뒤따라오는 끊김 이벤트는 알리지 않는다.
                    _open = false;
                    _loggingIn = false;
                    _keyphone.Logout();
                    _tracker.Reset();
                    break;
                case "startRecord":
                    _recordStarting = true;
                    _keyphone.StartRecord();
                    break;
                case "stopRecord":
                    _keyphone.StopRecord();
                    break;
                case "recordList":
                    _keyphone.RequestRecordList(Text(command, "inOut") ?? string.Empty, Text(command, "start") ?? string.Empty,
                        Text(command, "end") ?? string.Empty, Text(command, "search") ?? string.Empty);
                    break;
                default:
                    Send(F("type", "error"), F("reason", "badCommand"));
                    break;
            }
        }

        private void Login(string id, string password, bool seed)
        {
            // 부르는 동안에 이벤트가 올 수 있어 먼저 적어 둔다.
            _open = true;
            _loggingIn = true;
            _failedInCall = null;
            _inLoginCall = true;
            string result;
            try
            {
                result = _keyphone.Login(id, password, seed);
            }
            catch (Exception)
            {
                _loggingIn = false;
                throw;
            }
            finally
            {
                _inLoginCall = false;
            }
            Send(F("type", "loginSent"), F("seed", seed), F("result", result));
            if (_failedInCall != null)
            {
                LoginFailed(_failedInCall);
            }
            else if (_loggingIn && string.Equals(result, "False", StringComparison.OrdinalIgnoreCase))
            {
                // 요청부터 받아 주지 않았다. 까닭은 모른다. 로그인 결과는 오지 않으니 기다리지 않는다.
                LoginFailed(new LoginFailure(null, "failed", null));
            }
        }

        private void OnKeyphoneEvent(KeyphoneEvent keyphoneEvent)
        {
            switch (keyphoneEvent.Kind)
            {
                case KeyphoneEventKind.LoginResult:
                    OnLoginResult(KeyphonePayload.Parse(keyphoneEvent.Data));
                    break;
                case KeyphoneEventKind.Ring:
                    Send(_tracker.OnRing(KeyphonePayload.Parse(keyphoneEvent.Data)));
                    break;
                case KeyphoneEventKind.ChannelList:
                    Send(_tracker.OnChannelList(KeyphonePayload.Parse(keyphoneEvent.Data)));
                    break;
                case KeyphoneEventKind.ChannelOut:
                    Send(_tracker.OnChannelOut(KeyphonePayload.Parse(keyphoneEvent.Data)));
                    break;
                case KeyphoneEventKind.NetworkError:
                    // 이미 정리한 연결의 끊김은 우리가 끊어서 온 것이다.
                    if (_open)
                    {
                        _tracker.Reset();
                        Send(F("type", "disconnected"));
                        Close();
                    }
                    break;
                case KeyphoneEventKind.CommandResult:
                    Send(F("type", "commandResult"), F("data", keyphoneEvent.Data));
                    OnCommandResult(KeyphonePayload.Parse(keyphoneEvent.Data));
                    break;
                case KeyphoneEventKind.CommandError:
                    Send(F("type", "commandError"), F("command", keyphoneEvent.Name), F("data", keyphoneEvent.Data));
                    if (_recordStarting)
                    {
                        RecordResult("start", false);
                    }
                    OnLoginCommandError(keyphoneEvent);
                    break;
                default:
                    Send(F("type", "other"), F("name", keyphoneEvent.Name ?? keyphoneEvent.Kind.ToString()),
                        F("data", keyphoneEvent.Data));
                    break;
            }
        }

        // 매뉴얼의 예: CMDRESULT|CMD:MONITOR|ACT:START|RES:OK. 녹음(MONITOR)의 결과만 풀어서 한 번 더 알린다.
        private void OnCommandResult(KeyphonePayload payload)
        {
            if (!string.Equals(payload.Get("CMD"), "MONITOR", StringComparison.OrdinalIgnoreCase))
            {
                return;
            }
            bool stop = string.Equals(payload.Get("ACT"), "STOP", StringComparison.OrdinalIgnoreCase);
            RecordResult(stop ? "stop" : "start", string.Equals(payload.Get("RES"), "OK", StringComparison.OrdinalIgnoreCase));
        }

        private void RecordResult(string action, bool ok)
        {
            if (action == "start")
            {
                _recordStarting = false;
            }
            Send(F("type", "record"), F("action", action), F("ok", ok));
        }

        // 매뉴얼: STATUS 가 0 보다 크면 정상, -1 은 없는 번호, -2 는 비밀번호 틀림.
        // 실제 키폰은 다른 프로그램이 그 번호로 로그인해 있을 때도 -1 을 보낸다. 그때는 MSG 가 ANOTHER_LOGINED 다.
        private void OnLoginResult(KeyphonePayload payload)
        {
            string? status = payload.Get("STATUS");
            bool ok = int.TryParse(status, out int code) && code > 0;
            if (ok)
            {
                _open = true;
                _loggingIn = false;
                string? peer = payload.Get("EXTEN");
                _tracker.LoggedIn(peer);
                Send(F("type", "login"), F("ok", true), F("status", status), F("exten", Extension.Number(peer)), F("peer", peer));
                return;
            }
            string? message = payload.Get("MSG");
            string reason = "failed";
            if (Mentions(message, "ANOTHER_LOGIN"))
            {
                reason = "inUse";
            }
            else if (status == "-1")
            {
                reason = "notFound";
            }
            else if (status == "-2")
            {
                reason = "wrongPassword";
            }
            LoginFailed(new LoginFailure(status, reason, message));
        }

        // 실제 키폰이 보낸 것: 명령 "Login", 글 "Password Incorrect!". 부품 안의 글은 "passwd incorrect" 다.
        // 틀린 비밀번호는 되풀이해 넣으면 안 되므로, 비밀번호를 말하는 글이면 명령 이름이 달라도 그렇게 본다.
        private void OnLoginCommandError(KeyphoneEvent keyphoneEvent)
        {
            if (!_loggingIn)
            {
                return;
            }
            bool wrongPassword = Mentions(keyphoneEvent.Data, "incorrect")
                && (Mentions(keyphoneEvent.Data, "password") || Mentions(keyphoneEvent.Data, "passwd"));
            if (!wrongPassword && !Mentions(keyphoneEvent.Name, "Login"))
            {
                return;
            }
            LoginFailed(new LoginFailure(null, wrongPassword ? "wrongPassword" : "failed", keyphoneEvent.Data));
        }

        private void LoginFailed(LoginFailure failure)
        {
            _loggingIn = false;
            if (_inLoginCall)
            {
                // 까닭을 아는 실패를 모르는 실패로 덮지 않는다.
                if (_failedInCall == null || failure.Reason != "failed")
                {
                    _failedInCall = failure;
                }
                return;
            }
            Send(F("type", "login"), F("ok", false), F("status", failure.Status), F("reason", failure.Reason),
                F("message", failure.Message));
            Close();
        }

        private static bool Mentions(string? text, string word)
        {
            return text != null && text.IndexOf(word, StringComparison.OrdinalIgnoreCase) >= 0;
        }

        private sealed class LoginFailure
        {
            public LoginFailure(string? status, string reason, string? message)
            {
                Status = status;
                Reason = reason;
                Message = message;
            }

            public string? Status { get; }

            public string Reason { get; }

            public string? Message { get; }
        }

        private void Send(CallSignal? signal)
        {
            if (signal == null)
            {
                return;
            }
            switch (signal.Kind)
            {
                case CallSignalKind.Ring:
                    Send(F("type", "ring"), F("callerNumber", signal.CallerNumber), F("uniqueId", signal.UniqueId));
                    break;
                case CallSignalKind.Answered:
                    Send(F("type", "answered"), F("callerNumber", signal.CallerNumber), F("uniqueId", signal.UniqueId),
                        F("rang", signal.Flag));
                    break;
                default:
                    Send(F("type", "ended"), F("uniqueId", signal.UniqueId), F("answered", signal.Flag), F("cause", signal.Cause));
                    break;
            }
        }

        private void Send(params KeyValuePair<string, object?>[] fields)
        {
            _send(FlatJson.Write(fields));
        }

        private static KeyValuePair<string, object?> F(string key, object? value)
        {
            return FlatJson.Field(key, value);
        }

        private static string? Text(Dictionary<string, string?> command, string key)
        {
            return command.TryGetValue(key, out string? value) ? value : null;
        }
    }
}
