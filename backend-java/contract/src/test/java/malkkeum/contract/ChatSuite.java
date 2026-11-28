package malkkeum.contract;

import org.junit.jupiter.api.BeforeEach;

/** {@link AuthSuite} plus the chat, upload and device tables these suites write, emptied before each test. */
abstract class ChatSuite extends AuthSuite {
    @BeforeEach
    void freshChat() {
        Common.exec("DELETE FROM chat_messages");
        Common.exec("DELETE FROM chat_threads");
        Common.exec("DELETE FROM uploads");
        Common.exec("DELETE FROM push_tokens");
        Common.exec("DELETE FROM settings WHERE key = 'reg.max_threads_per_day'");
    }
}
