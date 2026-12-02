using System;
using System.Diagnostics;
using System.Drawing;
using System.Globalization;
using System.Reflection;
using System.Text.RegularExpressions;
using System.Windows.Forms;
using KeyphoneHelper.Core;

namespace KeyphoneHelper
{
    // 확인 모드: 키폰이 있는 PC 에서 사람이 직접 돌려, 키폰 부품이 실제로 무엇을 보내는지 기록으로 남긴다.
    // 듣기만 한다 — 연결 · 녹음 시작 · 녹음 끝 · 녹음 목록 묻기 말고는 키폰에 아무것도 시키지 않는다.
    internal sealed class ProbeForm : Form
    {
        private readonly ProbeLog _log = new ProbeLog();
        private readonly TextBox _number = new TextBox();
        private readonly TextBox _password = new TextBox();
        private readonly Button _connect = new Button();
        private readonly Button _disconnect = new Button();
        private readonly CheckBox _seed = new CheckBox();
        private readonly Label _status = new Label();
        private readonly Button _startRecord = new Button();
        private readonly Button _stopRecord = new Button();
        private readonly TextBox _inOut = new TextBox();
        private readonly TextBox _start = new TextBox();
        private readonly TextBox _end = new TextBox();
        private readonly TextBox _search = new TextBox();
        private readonly Button _recordList = new Button();
        private readonly TextBox _lines = new TextBox();
        private OcxKeyphone? _keyphone;
        private HelperSession? _session;

        public ProbeForm()
        {
            Text = "키폰 연결 확인";
            Font = new Font("Malgun Gothic", 9F);
            StartPosition = FormStartPosition.CenterScreen;
            ClientSize = new Size(820, 600);
            MinimumSize = new Size(700, 480);

            Place(new Label { Text = "키폰 번호 (070)", AutoSize = true }, 16, 18);
            Place(_number, 120, 14, 150);
            Place(new Label { Text = "센트릭스 비밀번호", AutoSize = true }, 286, 18);
            _password.UseSystemPasswordChar = true;
            Place(_password, 400, 14, 150);
            _connect.Text = "연결";
            Place(_connect, 566, 12, 80, 28);
            _disconnect.Text = "끊기";
            Place(_disconnect, 652, 12, 80, 28);
            _status.AutoSize = true;
            _status.Text = "연결 안 됨";
            Place(_status, 16, 52);
            // 상담사 프로그램은 켜고 로그인한다. 끄고도 되는지 볼 때 푼다.
            _seed.Text = "Seed 암호화";
            _seed.Checked = true;
            Place(_seed, 566, 48, 166, 24);

            _startRecord.Text = "녹음 시작";
            Place(_startRecord, 16, 80, 90, 28);
            _stopRecord.Text = "녹음 끝";
            Place(_stopRecord, 112, 80, 90, 28);
            string today = DateTime.Now.ToString("yyyyMMdd", CultureInfo.InvariantCulture);
            Place(new Label { Text = "녹음 목록", AutoSize = true }, 232, 86);
            _inOut.Text = "0";
            Place(_inOut, 296, 82, 30);
            _start.Text = today;
            Place(_start, 332, 82, 130);
            _end.Text = today;
            Place(_end, 468, 82, 130);
            _search.Text = "9";
            Place(_search, 604, 82, 30);
            _recordList.Text = "묻기";
            Place(_recordList, 640, 80, 60, 28);

            _lines.Multiline = true;
            _lines.ReadOnly = true;
            _lines.ScrollBars = ScrollBars.Both;
            _lines.WordWrap = false;
            _lines.Font = new Font("Consolas", 9F);
            _lines.Location = new Point(16, 120);
            _lines.Size = new Size(ClientSize.Width - 32, ClientSize.Height - 168);
            _lines.Anchor = AnchorStyles.Top | AnchorStyles.Bottom | AnchorStyles.Left | AnchorStyles.Right;
            Controls.Add(_lines);

            var file = new Label
            {
                AutoSize = true,
                Text = _log.Path == null ? "기록 파일을 만들지 못했어요" : "기록 파일: " + _log.Path,
                Location = new Point(16, ClientSize.Height - 34),
                Anchor = AnchorStyles.Bottom | AnchorStyles.Left,
            };
            Controls.Add(file);
            var open = new Button
            {
                Text = "폴더 열기",
                Size = new Size(90, 28),
                Location = new Point(ClientSize.Width - 106, ClientSize.Height - 40),
                Anchor = AnchorStyles.Bottom | AnchorStyles.Right,
                Enabled = _log.Path != null,
            };
            open.Click += (sender, args) => Process.Start("explorer.exe", "/select,\"" + _log.Path + "\"");
            Controls.Add(open);

            _log.Written += line => _lines.AppendText(line + Environment.NewLine);
            _connect.Click += (sender, args) => Connect();
            _disconnect.Click += (sender, args) =>
            {
                Command(FlatJson.Write(FlatJson.Field("type", "logout")));
                _status.Text = "연결 안 됨";
            };
            _startRecord.Click += (sender, args) => Command(FlatJson.Write(FlatJson.Field("type", "startRecord")));
            _stopRecord.Click += (sender, args) => Command(FlatJson.Write(FlatJson.Field("type", "stopRecord")));
            _recordList.Click += (sender, args) => Command(FlatJson.Write(FlatJson.Field("type", "recordList"),
                FlatJson.Field("inOut", _inOut.Text.Trim()), FlatJson.Field("start", _start.Text.Trim()),
                FlatJson.Field("end", _end.Text.Trim()), FlatJson.Field("search", _search.Text.Trim())));
            AcceptButton = _connect;
        }

        // 부품은 창이 만들어진 뒤에 올린다.
        protected override void OnLoad(EventArgs e)
        {
            base.OnLoad(e);
            Version? version = Assembly.GetExecutingAssembly().GetName().Version;
            _log.Write("#", "키폰 연결 확인 " + version + " · " + Environment.OSVersion.VersionString
                + " · " + (Environment.Is64BitOperatingSystem ? "64비트 Windows" : "32비트 Windows")
                + " · " + (Environment.Is64BitProcess ? "64비트로 실행(부품을 쓸 수 없다)" : "32비트로 실행"));
            _log.Write("#", "키폰 연결 부품: " + (OcxControl.RegisteredFile() ?? "이 PC 에 등록돼 있지 않다"));
            _keyphone = new OcxKeyphone(this);
            _keyphone.Trace += text => _log.Write("→", text);
            _keyphone.Event += keyphoneEvent => _log.Write("←", keyphoneEvent.Kind
                + (keyphoneEvent.Name == null ? string.Empty : " [" + keyphoneEvent.Name + "]") + " " + keyphoneEvent.Data);
            _session = new HelperSession(_keyphone, Told);
            _session.Start();
            if (_keyphone.Unavailable != null)
            {
                _status.Text = _keyphone.Unavailable;
                _connect.Enabled = false;
            }
        }

        protected override void OnFormClosed(FormClosedEventArgs e)
        {
            // 닫는 길이다. 붙어 있던 키폰에서 로그아웃한다.
            _session?.Close();
            _keyphone?.Dispose();
            _log.Dispose();
            base.OnFormClosed(e);
        }

        private void Connect()
        {
            string number = Regex.Replace(_number.Text, @"\D", string.Empty);
            if (number.Length == 0 || _password.Text.Length == 0)
            {
                _status.Text = "키폰 번호와 비밀번호를 넣어 주세요";
                return;
            }
            _log.OwnNumber = number;
            _status.Text = "연결하는 중";
            Command(FlatJson.Write(FlatJson.Field("type", "login"), FlatJson.Field("id", number),
                FlatJson.Field("password", _password.Text), FlatJson.Field("seed", _seed.Checked)));
            // 한 번 켠 암호화는 끌 수 없다. 끄고 해 보려면 프로그램을 다시 띄운다.
            if (_seed.Checked)
            {
                _seed.Enabled = false;
            }
        }

        // 상담사 프로그램이 보낼 명령과 같은 길로 보낸다. 명령 글은 기록하지 않는다(비밀번호가 들어 있을 수 있다).
        private void Command(string line)
        {
            _session?.HandleCommand(line);
        }

        // 상담사 프로그램에 알렸을 줄. 이벤트를 어떻게 풀었는지 기록에서 같이 본다.
        private void Told(string line)
        {
            _log.Write("=", line);
            if (!FlatJson.TryParse(line, out var fields) || !fields.TryGetValue("type", out string? type))
            {
                return;
            }
            if (type == "login")
            {
                fields.TryGetValue("reason", out string? reason);
                fields.TryGetValue("exten", out string? exten);
                _status.Text = fields["ok"] == "true" ? "연결됨 · 내선 " + exten
                    : reason == "notFound" ? "없는 번호예요"
                    : reason == "wrongPassword" ? "비밀번호가 맞지 않아요"
                    : "연결하지 못했어요";
            }
            else if (type == "disconnected")
            {
                _status.Text = "연결이 끊겼어요";
            }
            else if (type == "error")
            {
                fields.TryGetValue("message", out string? message);
                _status.Text = message ?? "문제가 생겼어요";
            }
        }

        private void Place(Control control, int x, int y, int width = 0, int height = 0)
        {
            control.Location = new Point(x, y);
            if (width > 0)
            {
                control.Size = new Size(width, height > 0 ? height : control.Height);
            }
            Controls.Add(control);
        }
    }
}
