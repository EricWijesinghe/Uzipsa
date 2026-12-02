using System;
using System.Drawing;
using System.IO;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using KeyphoneHelper.Core;

namespace KeyphoneHelper
{
    // 상담사 프로그램이 띄워 쓰는 방식. 창은 보이지 않고, 표준 입력으로 명령을 받고 표준 출력으로 알린다(한 줄에 하나, UTF-8).
    // 주소나 포트를 열지 않아서 방화벽 창이 뜨지 않고, 상담사 프로그램이 닫히면 입력이 끝나 같이 끝난다.
    internal static class StdioHost
    {
        public static void Run()
        {
            var output = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false)) { AutoFlush = true, NewLine = "\n" };
            Action<string> send = line =>
            {
                lock (output)
                {
                    output.WriteLine(line);
                }
            };

            // 부품을 올려 둘 창. 화면 밖에 두고 보이지 않는다.
            using (var form = new Form())
            {
                form.ShowInTaskbar = false;
                form.FormBorderStyle = FormBorderStyle.None;
                form.StartPosition = FormStartPosition.Manual;
                form.Location = new Point(-32000, -32000);
                form.Size = new Size(1, 1);
                _ = form.Handle;

                using (var keyphone = new OcxKeyphone(form))
                {
                    var session = new HelperSession(keyphone, send);
                    session.Quit += Application.ExitThread;
                    Application.ThreadException += (sender, args) =>
                        send(FlatJson.Write(FlatJson.Field("type", "error"), FlatJson.Field("reason", "keyphone"),
                            FlatJson.Field("message", args.Exception.Message)));
                    session.Start();

                    var reader = new Thread(() => ReadCommands(form, session)) { IsBackground = true, Name = "stdin" };
                    reader.Start();

                    Application.Run();

                    // 끝나는 길이다. 붙어 있던 키폰에서 로그아웃한다.
                    session.Close();
                }
            }
        }

        // 명령은 부품이 사는 창의 스레드에서 처리해야 한다(ActiveX 는 만든 스레드에서만 부른다).
        private static void ReadCommands(Form form, HelperSession session)
        {
            using (var input = new StreamReader(Console.OpenStandardInput(), new UTF8Encoding(false)))
            {
                while (true)
                {
                    string? line = input.ReadLine();
                    if (line == null)
                    {
                        break;
                    }
                    string command = line;
                    Post(form, () => session.HandleCommand(command));
                }
            }
            // 입력이 끝났다 = 상담사 프로그램이 닫혔다. 같이 끝낸다.
            Post(form, Application.ExitThread);
        }

        private static void Post(Form form, Action action)
        {
            try
            {
                form.BeginInvoke(action);
            }
            catch (InvalidOperationException)
            {
                // 이미 끝나는 중이라 창이 없다.
            }
        }
    }
}
