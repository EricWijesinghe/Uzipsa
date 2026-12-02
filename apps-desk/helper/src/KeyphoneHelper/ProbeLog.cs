using System;
using System.Globalization;
using System.IO;
using System.Text;
using KeyphoneHelper.Core;

namespace KeyphoneHelper
{
    // 확인 모드의 기록. 받은 것을 그대로 적되 전화번호의 가운데 자리는 가린다. 비밀번호는 여기까지 오지 않는다.
    internal sealed class ProbeLog : IDisposable
    {
        private readonly StreamWriter? _file;

        public ProbeLog()
        {
            string name = "keyphone-" + DateTime.Now.ToString("yyyyMMdd-HHmmss", CultureInfo.InvariantCulture) + ".log";
            // 실행 파일 옆에 둔다. 쓸 수 없는 자리면 바탕 화면에 둔다.
            foreach (string folder in new[] { AppDomain.CurrentDomain.BaseDirectory, Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory) })
            {
                try
                {
                    string path = System.IO.Path.Combine(folder, name);
                    _file = new StreamWriter(path, false, new UTF8Encoding(true)) { AutoFlush = true };
                    Path = path;
                    break;
                }
                catch (Exception)
                {
                    // 다음 자리를 써 본다.
                }
            }
        }

        // 기록 파일의 자리. 어디에도 못 썼으면 null(창에는 계속 보인다).
        public string? Path { get; }

        // 내 키폰 번호. 이 번호는 가리지 않는다.
        public string? OwnNumber { get; set; }

        public event Action<string>? Written;

        public void Write(string mark, string text)
        {
            string line = DateTime.Now.ToString("HH:mm:ss.fff", CultureInfo.InvariantCulture) + " " + mark + " "
                + NumberMask.Mask(text, OwnNumber);
            _file?.WriteLine(line);
            Written?.Invoke(line);
        }

        public void Dispose()
        {
            _file?.Dispose();
        }
    }
}
