using System;
using System.Collections.Generic;
using Xunit;

namespace KeyphoneHelper.Core.Tests
{
    public class HelperSessionTests
    {
        private sealed class FakeKeyphone : IKeyphone
        {
            public readonly List<string> Calls = new List<string>();

            public string? Unavailable { get; set; }

            public bool NotInstalled { get; set; }

            public Exception? Failure { get; set; }

            // 로그인 요청에 부품이 바로 돌려주는 값.
            public string LoginReturns { get; set; } = "True";

            // 로그인 기능을 부르는 동안 부품이 알려 오는 것. 실제 키폰은 비밀번호가 틀린 것을 이때 알린다.
            public Action? DuringLogin { get; set; }

            public event Action<KeyphoneEvent>? Event;

            public string Login(string id, string password, bool seedEncryption)
            {
                Record("Login " + id + " " + password + (seedEncryption ? " seed" : " plain"));
                DuringLogin?.Invoke();
                return LoginReturns;
            }

            public void Logout()
            {
                Record("Logout");
            }

            public void StartRecord()
            {
                Record("StartRecord");
            }

            public void StopRecord()
            {
                Record("StopRecord");
            }

            public void RequestRecordList(string inOut, string start, string end, string search)
            {
                Record("RecordList " + inOut + " " + start + " " + end + " " + search);
            }

            public void Raise(KeyphoneEventKind kind, string? data = null, string? name = null)
            {
                Event?.Invoke(new KeyphoneEvent(kind, data, name));
            }

            private void Record(string call)
            {
                if (Failure != null)
                {
                    throw Failure;
                }
                Calls.Add(call);
            }
        }

        private readonly FakeKeyphone _keyphone = new FakeKeyphone();
        private readonly List<string> _sent = new List<string>();

        private HelperSession Session()
        {
            return new HelperSession(_keyphone, _sent.Add);
        }

        [Fact(DisplayName = "시작하면 키폰 부품을 쓸 수 있는지부터 알린다")]
        public void Ready()
        {
            Session().Start();

            Assert.Equal(new[] { "{\"type\":\"ready\",\"available\":true,\"reason\":null,\"message\":null}" }, _sent);
        }

        [Fact(DisplayName = "부품을 만들지 못했으면 까닭을 알리고, 명령은 받지 않는다")]
        public void Unavailable()
        {
            _keyphone.Unavailable = "키폰 부품이 등록돼 있지 않다";
            HelperSession session = Session();

            session.Start();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");

            Assert.Equal("{\"type\":\"ready\",\"available\":false,\"reason\":\"failed\",\"message\":\"키폰 부품이 등록돼 있지 않다\"}", _sent[0]);
            Assert.Equal("{\"type\":\"error\",\"reason\":\"unavailable\",\"message\":\"키폰 부품이 등록돼 있지 않다\"}", _sent[1]);
            Assert.Empty(_keyphone.Calls);
        }

        [Fact(DisplayName = "부품이 이 PC 에 등록돼 있지 않은 것은 그 밖의 까닭과 갈라 알린다")]
        public void Not_installed()
        {
            _keyphone.Unavailable = "키폰 부품이 등록돼 있지 않다";
            _keyphone.NotInstalled = true;

            Session().Start();

            Assert.Equal(new[] { "{\"type\":\"ready\",\"available\":false,\"reason\":\"notInstalled\",\"message\":\"키폰 부품이 등록돼 있지 않다\"}" }, _sent);
        }

        [Fact(DisplayName = "로그인 명령은 번호와 비밀번호를 키폰에 넘긴다. 내보내는 줄에는 비밀번호가 없다")]
        public void Login_command()
        {
            Session().HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");

            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 seed" }, _keyphone.Calls);
            Assert.Equal(new[] { "{\"type\":\"loginSent\",\"seed\":true,\"result\":\"True\"}" }, _sent);
            Assert.DoesNotContain(_sent, line => line.Contains("centrex-pass1"));
        }

        [Theory(DisplayName = "Seed 암호화는 끄라고 할 때만 끈다")]
        [InlineData("\"seed\":false", "plain")]
        [InlineData("\"seed\":true", "seed")]
        [InlineData("\"seed\":null", "seed")]
        public void Login_seed(string field, string expected)
        {
            Session().HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"," + field + "}");

            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 " + expected }, _keyphone.Calls);
        }

        [Fact(DisplayName = "로그인이 안 되면 열어 둔 연결을 정리한다. 그 뒤에 오는 끊김은 알리지 않는다")]
        public void Login_failure_closes()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:-2|MSG:PasswdErr");
            _keyphone.Raise(KeyphoneEventKind.NetworkError);

            Assert.Equal(new[] { "{\"type\":\"login\",\"ok\":false,\"status\":\"-2\",\"reason\":\"wrongPassword\",\"message\":\"PasswdErr\"}" }, _sent);
            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 seed", "Logout" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "끝날 때 붙어 있던 키폰에서 로그아웃한다. 한 번만, 붙은 적이 없으면 하지 않는다")]
        public void Close_logs_out()
        {
            HelperSession session = Session();

            session.Close();
            Assert.Empty(_keyphone.Calls);

            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            session.Close();
            session.Close();

            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 seed", "Logout" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "정리하다 문제가 나도 넘어간다")]
        public void Close_failure()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            _keyphone.Failure = new InvalidOperationException("연결돼 있지 않다");
            _sent.Clear();

            session.Close();

            Assert.Empty(_sent);
        }

        [Theory(DisplayName = "틀린 명령은 받은 글을 되돌려 적지 않고 틀렸다고만 알린다")]
        [InlineData("login 07012340001 centrex-pass1")]
        [InlineData("{\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}")]
        [InlineData("{\"type\":\"login\",\"id\":\"07012340001\"}")]
        [InlineData("{\"type\":\"nope\",\"password\":\"centrex-pass1\"}")]
        public void Bad_command(string line)
        {
            Session().HandleCommand(line);

            Assert.Equal(new[] { "{\"type\":\"error\",\"reason\":\"badCommand\"}" }, _sent);
            Assert.Empty(_keyphone.Calls);
        }

        [Fact(DisplayName = "빈 줄은 넘어간다")]
        public void Blank_line()
        {
            Session().HandleCommand("  ");

            Assert.Empty(_sent);
        }

        [Fact(DisplayName = "녹음 시작 · 끝 · 목록 · 로그아웃을 키폰에 시킨다")]
        public void Other_commands()
        {
            HelperSession session = Session();

            session.HandleCommand("{\"type\":\"startRecord\"}");
            session.HandleCommand("{\"type\":\"stopRecord\"}");
            session.HandleCommand("{\"type\":\"recordList\",\"inOut\":\"0\",\"start\":\"20261113\",\"end\":\"20261113\",\"search\":\"9\"}");
            session.HandleCommand("{\"type\":\"logout\"}");

            Assert.Equal(new[] { "StartRecord", "StopRecord", "RecordList 0 20261113 20261113 9", "Logout" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "키폰이 명령을 하다 실패하면 까닭을 알린다")]
        public void Keyphone_failure()
        {
            _keyphone.Failure = new InvalidOperationException("연결돼 있지 않다");

            Session().HandleCommand("{\"type\":\"startRecord\"}");

            Assert.Equal(new[]
            {
                "{\"type\":\"error\",\"reason\":\"keyphone\",\"message\":\"연결돼 있지 않다\"}",
                "{\"type\":\"record\",\"action\":\"start\",\"ok\":false}",
            }, _sent);
        }

        [Fact(DisplayName = "녹음을 시작하라고 시킨 결과를 풀어서 알린다. 받은 글도 그대로 넘긴다")]
        public void Record_started()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"startRecord\"}");

            _keyphone.Raise(KeyphoneEventKind.CommandResult, "CMDRESULT|CMD:MONITOR|ACT:START|RES:OK");

            Assert.Equal(new[]
            {
                "{\"type\":\"commandResult\",\"data\":\"CMDRESULT|CMD:MONITOR|ACT:START|RES:OK\"}",
                "{\"type\":\"record\",\"action\":\"start\",\"ok\":true}",
            }, _sent);
        }

        [Theory(DisplayName = "녹음의 결과가 OK 가 아니면 못 한 것이다. 끝낸 결과는 stop 으로 알린다")]
        [InlineData("CMDRESULT|CMD:MONITOR|ACT:START|RES:FAIL", "start", false)]
        [InlineData("CMDRESULT|CMD:MONITOR|ACT:START", "start", false)]
        [InlineData("CMDRESULT|CMD:MONITOR|ACT:STOP|RES:OK", "stop", true)]
        [InlineData("CMDRESULT|CMD:monitor|ACT:stop|RES:ok", "stop", true)]
        public void Record_results(string data, string action, bool ok)
        {
            Session();

            _keyphone.Raise(KeyphoneEventKind.CommandResult, data);

            Assert.Equal("{\"type\":\"record\",\"action\":\"" + action + "\",\"ok\":" + (ok ? "true" : "false") + "}", _sent[_sent.Count - 1]);
        }

        [Fact(DisplayName = "녹음을 시작하라고 시킨 뒤 온 명령 오류는 녹음을 시작하지 못한 것으로 알린다. 한 번만")]
        public void Record_start_error()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"startRecord\"}");

            _keyphone.Raise(KeyphoneEventKind.CommandError, "not in call", "MONITOR");
            _keyphone.Raise(KeyphoneEventKind.CommandError, "not in call", "MONITOR");

            Assert.Equal(new[]
            {
                "{\"type\":\"commandError\",\"command\":\"MONITOR\",\"data\":\"not in call\"}",
                "{\"type\":\"record\",\"action\":\"start\",\"ok\":false}",
                "{\"type\":\"commandError\",\"command\":\"MONITOR\",\"data\":\"not in call\"}",
            }, _sent);
        }

        [Fact(DisplayName = "녹음이 아닌 명령의 결과는 받은 글만 넘긴다")]
        public void Other_command_result()
        {
            Session();

            _keyphone.Raise(KeyphoneEventKind.CommandResult, "CMDRESULT|CMD:PICKUP|RES:OK");

            Assert.Equal(new[] { "{\"type\":\"commandResult\",\"data\":\"CMDRESULT|CMD:PICKUP|RES:OK\"}" }, _sent);
        }

        [Fact(DisplayName = "그만하라는 명령은 바깥에 알린다")]
        public void Quit_command()
        {
            HelperSession session = Session();
            bool quit = false;
            session.Quit += () => quit = true;

            session.HandleCommand("{\"type\":\"quit\"}");

            Assert.True(quit);
        }

        [Fact(DisplayName = "로그인 결과: 됐으면 내선을, 안 됐으면 까닭을 알린다")]
        public void Login_results()
        {
            Session();

            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:1|EXTEN:3321|CALLERID:07012340001|MSG:3321,07012340001");
            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:-1|MSG:NotFound");
            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:-2|MSG:PasswdErr");
            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:0");

            Assert.Equal(new[]
            {
                "{\"type\":\"login\",\"ok\":true,\"status\":\"1\",\"exten\":\"3321\",\"peer\":\"3321\"}",
                "{\"type\":\"login\",\"ok\":false,\"status\":\"-1\",\"reason\":\"notFound\",\"message\":\"NotFound\"}",
                "{\"type\":\"login\",\"ok\":false,\"status\":\"-2\",\"reason\":\"wrongPassword\",\"message\":\"PasswdErr\"}",
                "{\"type\":\"login\",\"ok\":false,\"status\":\"0\",\"reason\":\"failed\",\"message\":null}",
            }, _sent);
        }

        [Fact(DisplayName = "실제 키폰의 내선 칸에는 앞머리가 붙어 온다. 내선 번호만 추려 알리고 받은 것도 같이 알린다")]
        public void Login_exten_with_prefix()
        {
            Session();

            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:1|EXTEN:101a3321");

            Assert.Equal(new[] { "{\"type\":\"login\",\"ok\":true,\"status\":\"1\",\"exten\":\"3321\",\"peer\":\"101a3321\"}" }, _sent);
        }

        [Fact(DisplayName = "다른 프로그램이 그 번호로 로그인해 있으면 없는 번호가 아니라 그렇다고 알린다")]
        public void Login_in_use()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:-1|MSG:ANOTHER_LOGINED");

            Assert.Equal(new[] { "{\"type\":\"login\",\"ok\":false,\"status\":\"-1\",\"reason\":\"inUse\",\"message\":\"ANOTHER_LOGINED\"}" }, _sent);
            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 seed", "Logout" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "실제 키폰은 비밀번호가 틀리면 로그인 결과 없이 명령 오류로 알린다. 로그인을 부르는 동안 온 것은 부름이 끝난 뒤에 알리고 정리한다")]
        public void Login_wrong_password_in_call()
        {
            HelperSession session = Session();
            _keyphone.LoginReturns = "False";
            _keyphone.DuringLogin = () => _keyphone.Raise(KeyphoneEventKind.CommandError, "Password Incorrect!", "Login");

            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");

            Assert.Equal(new[]
            {
                "{\"type\":\"commandError\",\"command\":\"Login\",\"data\":\"Password Incorrect!\"}",
                "{\"type\":\"loginSent\",\"seed\":true,\"result\":\"False\"}",
                "{\"type\":\"login\",\"ok\":false,\"status\":null,\"reason\":\"wrongPassword\",\"message\":\"Password Incorrect!\"}",
            }, _sent);
            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 seed", "Logout" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "비밀번호가 틀렸다는 명령 오류가 로그인을 부른 뒤에 와도 로그인이 안 된 것으로 알린다. 한 번만")]
        public void Login_wrong_password_after_call()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.CommandError, "passwd incorrect", "LOGIN");
            _keyphone.Raise(KeyphoneEventKind.CommandError, "passwd incorrect", "LOGIN");

            Assert.Equal(new[]
            {
                "{\"type\":\"commandError\",\"command\":\"LOGIN\",\"data\":\"passwd incorrect\"}",
                "{\"type\":\"login\",\"ok\":false,\"status\":null,\"reason\":\"wrongPassword\",\"message\":\"passwd incorrect\"}",
                "{\"type\":\"commandError\",\"command\":\"LOGIN\",\"data\":\"passwd incorrect\"}",
            }, _sent);
        }

        [Fact(DisplayName = "로그인 요청을 부품이 바로 물리면 까닭을 몰라도 로그인이 안 된 것으로 알린다")]
        public void Login_refused()
        {
            HelperSession session = Session();
            _keyphone.LoginReturns = "False";

            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");

            Assert.Equal(new[]
            {
                "{\"type\":\"loginSent\",\"seed\":true,\"result\":\"False\"}",
                "{\"type\":\"login\",\"ok\":false,\"status\":null,\"reason\":\"failed\",\"message\":null}",
            }, _sent);
            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 seed", "Logout" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "로그인의 그 밖의 명령 오류는 까닭 모를 실패다. 로그인과 관계없는 명령 오류는 로그인 실패가 아니다")]
        public void Login_other_command_errors()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.CommandError, "not in call", "MONITOR");
            _keyphone.Raise(KeyphoneEventKind.CommandError, "Network Connect Err", "Login");

            Assert.Equal(new[]
            {
                "{\"type\":\"commandError\",\"command\":\"MONITOR\",\"data\":\"not in call\"}",
                "{\"type\":\"commandError\",\"command\":\"Login\",\"data\":\"Network Connect Err\"}",
                "{\"type\":\"login\",\"ok\":false,\"status\":null,\"reason\":\"failed\",\"message\":\"Network Connect Err\"}",
            }, _sent);
        }

        [Fact(DisplayName = "로그인된 뒤의 명령 오류는 로그인 실패가 아니다")]
        public void Command_error_after_login()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:1|EXTEN:101a3321");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.CommandError, "Password Incorrect!", "Login");

            Assert.Equal(new[] { "{\"type\":\"commandError\",\"command\":\"Login\",\"data\":\"Password Incorrect!\"}" }, _sent);
            Assert.Equal(new[] { "Login 07012340001 centrex-pass1 seed" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "걸려 온 전화의 벨 · 받음 · 끝을 차례로 알린다")]
        public void Inbound_flow()
        {
            Session();
            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:1|EXTEN:3321");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.Ring, "RINGEVENT|ISDIAL:0|CHANNEL:SIP/3321-01|CALLERID:01012340001|UNIQUEID:5.1");
            _keyphone.Raise(KeyphoneEventKind.ChannelList, "CHANNELLIST|CHANNEL1:SIP/gw-02|CHANNEL2:SIP/3321-03|CALLER1ID:01012340001|CALLER2ID:3321|UNIQUEID1:5.1|UNIQUEID2:5.2");
            _keyphone.Raise(KeyphoneEventKind.ChannelOut, "CHANNELOUT|CHANNEL:SIP/3321-03|UNIQUEID:5.2|SRCUNIQUEID:5.1|HCAUSE:16");

            Assert.Equal(new[]
            {
                "{\"type\":\"ring\",\"callerNumber\":\"01012340001\",\"uniqueId\":\"5.1\"}",
                "{\"type\":\"answered\",\"callerNumber\":\"01012340001\",\"uniqueId\":\"5.1\",\"rang\":true}",
                "{\"type\":\"ended\",\"uniqueId\":\"5.1\",\"answered\":true,\"cause\":\"16\"}",
            }, _sent);
        }

        [Fact(DisplayName = "연결이 끊기면 알리고, 쥐고 있던 통화는 버린다")]
        public void Disconnected()
        {
            Session();
            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:1|EXTEN:3321");
            _keyphone.Raise(KeyphoneEventKind.Ring, "RINGEVENT|ISDIAL:0|CHANNEL:SIP/3321-01|CALLERID:01012340001|UNIQUEID:5.1");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.NetworkError);
            _keyphone.Raise(KeyphoneEventKind.ChannelOut, "CHANNELOUT|CHANNEL:SIP/3321-01|UNIQUEID:5.1|HCAUSE:16");

            Assert.Equal(new[] { "{\"type\":\"disconnected\"}" }, _sent);
        }

        [Fact(DisplayName = "끊기면 연결을 정리한다. 정리해서 온 끊김은 다시 알리지 않는다")]
        public void Disconnected_closes_once()
        {
            Session();
            _keyphone.Raise(KeyphoneEventKind.LoginResult, "LOGINRESULT|STATUS:1|EXTEN:3321");
            _sent.Clear();

            _keyphone.Raise(KeyphoneEventKind.NetworkError);
            _keyphone.Raise(KeyphoneEventKind.NetworkError);

            Assert.Equal(new[] { "{\"type\":\"disconnected\"}" }, _sent);
            Assert.Equal(new[] { "Logout" }, _keyphone.Calls);
        }

        [Fact(DisplayName = "로그아웃하라고 시켜서 온 끊김은 알리지 않는다")]
        public void Logout_is_quiet()
        {
            HelperSession session = Session();
            session.HandleCommand("{\"type\":\"login\",\"id\":\"07012340001\",\"password\":\"centrex-pass1\"}");
            _sent.Clear();

            session.HandleCommand("{\"type\":\"logout\"}");
            _keyphone.Raise(KeyphoneEventKind.NetworkError);

            Assert.Empty(_sent);
        }

        [Fact(DisplayName = "명령의 결과와 그 밖의 이벤트는 받은 글 그대로 넘긴다")]
        public void Passes_through()
        {
            Session();

            _keyphone.Raise(KeyphoneEventKind.CommandResult, "CMDRESULT|CMD:MONITOR|ACT:START|RES:OK");
            _keyphone.Raise(KeyphoneEventKind.CommandError, "not in call", "MONITOR");
            _keyphone.Raise(KeyphoneEventKind.Etc, "CDREVENT|CHANNEL:SIP/3321-01", "CDREVENT");
            _keyphone.Raise(KeyphoneEventKind.Sms, "RECVSMS|FROM:01012340001");

            Assert.Equal(new[]
            {
                "{\"type\":\"commandResult\",\"data\":\"CMDRESULT|CMD:MONITOR|ACT:START|RES:OK\"}",
                "{\"type\":\"record\",\"action\":\"start\",\"ok\":true}",
                "{\"type\":\"commandError\",\"command\":\"MONITOR\",\"data\":\"not in call\"}",
                "{\"type\":\"other\",\"name\":\"CDREVENT\",\"data\":\"CDREVENT|CHANNEL:SIP/3321-01\"}",
                "{\"type\":\"other\",\"name\":\"Sms\",\"data\":\"RECVSMS|FROM:01012340001\"}",
            }, _sent);
        }
    }
}
