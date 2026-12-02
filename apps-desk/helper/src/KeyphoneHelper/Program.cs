using System;
using System.Windows.Forms;

namespace KeyphoneHelper
{
    internal static class Program
    {
        // 그냥 실행하면 확인 모드(창이 뜬다), 상담사 프로그램이 --stdio 로 띄우면 창 없이 돈다.
        [STAThread]
        private static void Main(string[] arguments)
        {
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            if (Array.IndexOf(arguments, "--stdio") >= 0)
            {
                StdioHost.Run();
                return;
            }
            Application.Run(new ProbeForm());
        }
    }
}
