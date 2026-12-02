using System;
using System.ComponentModel;
using System.Drawing;
using System.Globalization;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using KeyphoneHelper.Core;
using Microsoft.Win32;

namespace KeyphoneHelper
{
    // 키폰 부품을 창 안에 품는다. 이 부품은 창에 놓여야 돌아가는 옛 방식(ActiveX)이라 보이지 않는 창에라도 올려야 한다.
    internal sealed class OcxControl : AxHost
    {
        // 업체 부품의 식별자(샘플 소스와 부품 안의 형식 정보가 같다).
        private const string ClassId = "86019f2f-2899-4c4c-a6fe-24cff7cd6d4c";

        private readonly OcxEventSink _sink;
        private ConnectionPointCookie? _cookie;

        public OcxControl(OcxEventSink sink) : base(ClassId)
        {
            _sink = sink;
        }

        public object? Instance => GetOcx();

        // 이 PC 에 등록된 부품 파일의 자리. 등록돼 있지 않으면 null. 32비트 쪽 등록 정보를 본다(부품이 32비트다).
        public static string? RegisteredFile()
        {
            try
            {
                using (RegistryKey root = RegistryKey.OpenBaseKey(RegistryHive.ClassesRoot, RegistryView.Registry32))
                using (RegistryKey? key = root.OpenSubKey("CLSID\\{" + ClassId + "}\\InprocServer32"))
                {
                    return key?.GetValue(null) as string;
                }
            }
            catch (Exception)
            {
                return null;
            }
        }

        // 이벤트 창구가 붙지 않았으면 까닭. 붙었으면 null.
        public string? SinkFailure { get; private set; }

        protected override void CreateSink()
        {
            try
            {
                _cookie = new ConnectionPointCookie(GetOcx(), _sink, typeof(IOcxEvents));
            }
            catch (Exception error)
            {
                // 여기서 던지면 부품 자체가 만들어지지 않는다. 명령은 보낼 수 있게 두고 까닭만 남긴다.
                SinkFailure = error.Message;
            }
        }

        protected override void DetachSink()
        {
            try
            {
                _cookie?.Disconnect();
            }
            catch (Exception)
            {
                // 끝나는 길이라 할 수 있는 것이 없다.
            }
            _cookie = null;
        }
    }

    // 진짜 키폰 부품. 기능은 이름으로 부른다(이름과 인자는 업체 샘플의 호출부에서 가져왔다) —
    // 부품에서 만들어 낸 껍데기 코드를 저장소에 두지 않아도 되고, 부품 파일 없이도 빌드된다.
    internal sealed class OcxKeyphone : IKeyphone, IDisposable
    {
        private const int ClassNotRegistered = unchecked((int)0x80040154);

        private readonly OcxControl? _control;
        private readonly object? _ocx;

        // parent 의 창이 이미 만들어져 있어야 한다.
        public OcxKeyphone(Control parent)
        {
            try
            {
                var control = new OcxControl(new OcxEventSink(Raise));
                ((ISupportInitialize)control).BeginInit();
                control.Size = new Size(1, 1);
                control.TabStop = false;
                parent.Controls.Add(control);
                ((ISupportInitialize)control).EndInit();
                // 창을 달라고 해야 부품이 실제로 만들어진다.
                _ = control.Handle;
                _control = control;
                _ocx = control.Instance;
                if (_ocx == null)
                {
                    Unavailable = "키폰 연결 부품을 만들지 못했어요";
                }
                else if (control.SinkFailure != null)
                {
                    Unavailable = "키폰 연결 부품이 알림을 보내 주지 않아요 (" + control.SinkFailure + ")";
                }
            }
            catch (Exception error)
            {
                int code = error is COMException com ? com.ErrorCode : error.HResult;
                NotInstalled = code == ClassNotRegistered;
                Unavailable = Describe(code, error.Message);
            }
        }

        public string? Unavailable { get; }

        public bool NotInstalled { get; }

        public event Action<KeyphoneEvent>? Event;

        // 부품에 시킨 것과 돌아온 값을 글로 알린다. 확인 모드가 기록에 적는다. 비밀번호는 넣지 않는다.
        public event Action<string>? Trace;

        public string Login(string id, string password, bool seedEncryption)
        {
            if (seedEncryption)
            {
                // 업체 샘플 둘 다 로그인 전에 부른다(설명서는 "사용권장"). 인자가 없어 한 번 켜면 끌 수 없다 —
                // 끄고 해 보려면 프로그램을 새로 띄운다.
                Invoke("SetSeedEncryption");
                Trace?.Invoke("SetSeedEncryption()");
            }
            // 고급형 센트릭스는 서버 주소를 비워 보낸다(업체 매뉴얼).
            string result = Text(Invoke("LoginServer", id, password, string.Empty));
            Trace?.Invoke("LoginServer(" + id + ", ***, \"\") = " + result);
            return result;
        }

        public void Logout()
        {
            Invoke("DisconnectServer");
            Trace?.Invoke("DisconnectServer()");
        }

        public void StartRecord()
        {
            Invoke("StartRecord");
            Trace?.Invoke("StartRecord()");
        }

        public void StopRecord()
        {
            Invoke("StopRecord");
            Trace?.Invoke("StopRecord()");
        }

        public void RequestRecordList(string inOut, string start, string end, string search)
        {
            Invoke("GetRecordList", inOut, start, end, search);
            Trace?.Invoke("GetRecordList(" + inOut + ", " + start + ", " + end + ", " + search + ")");
        }

        public void Dispose()
        {
            _control?.Dispose();
        }

        private void Raise(KeyphoneEvent keyphoneEvent)
        {
            Event?.Invoke(keyphoneEvent);
        }

        private object? Invoke(string method, params object[] arguments)
        {
            if (_ocx == null)
            {
                throw new InvalidOperationException(Unavailable ?? "키폰 연결 부품이 없어요");
            }
            try
            {
                return _ocx.GetType().InvokeMember(method, BindingFlags.InvokeMethod, null, _ocx, arguments,
                    CultureInfo.InvariantCulture);
            }
            catch (TargetInvocationException error) when (error.InnerException != null)
            {
                throw new InvalidOperationException(method + ": " + error.InnerException.Message, error.InnerException);
            }
        }

        private static string Text(object? value)
        {
            return value == null ? "(없음)" : Convert.ToString(value, CultureInfo.InvariantCulture) ?? string.Empty;
        }

        private static string Describe(int code, string message)
        {
            string hex = "0x" + code.ToString("X8", CultureInfo.InvariantCulture);
            return code == ClassNotRegistered
                ? "키폰 연결 부품이 이 PC 에 설치돼 있지 않아요 (" + hex + ")"
                : "키폰 연결 부품을 시작하지 못했어요 (" + hex + " " + message + ")";
        }
    }
}
