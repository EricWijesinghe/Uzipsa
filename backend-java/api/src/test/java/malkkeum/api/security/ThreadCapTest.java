package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/**
 * A request waiting in a lockout delay or for an Argon2 slot holds a Tomcat thread (100 in all). Unauthenticated sign-in
 * attempts on a locked staff email, or a sign-in flood, must not be able to pin them all: past the cap the request is
 * refused at once with 429 instead of waiting.
 */
class ThreadCapTest {
    private static final long FAST_MS = 1_000;

    /** Starts {@code n} threads that each run {@code hold} until {@code release} opens; returns once all are inside. */
    private static List<Thread> fill(int n, Runnable hold) throws InterruptedException {
        CountDownLatch inside = new CountDownLatch(n);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Thread t = Thread.ofPlatform().start(() -> {
                inside.countDown();
                hold.run();
            });
            threads.add(t);
        }
        assertTrue(inside.await(10, TimeUnit.SECONDS));
        return threads;
    }

    @Test
    void lockoutDelayPastTheCapIsRefusedAtOnce() throws Exception {
        List<Thread> sleepers = fill(Lockout.MAX_DELAYED, () -> Lockout.hold(Duration.ofSeconds(3)));
        Thread.sleep(200); // let every sleeper take its permit
        long start = System.nanoTime();
        ApiError e = assertThrows(ApiError.class, () -> Lockout.hold(Duration.ofSeconds(3)));
        assertEquals(429, e.status());
        assertEquals("rate_limited", e.code());
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < FAST_MS, "refused without sleeping");
        for (Thread t : sleepers) t.join();
        // Permits come back: a later delay sleeps again.
        start = System.nanoTime();
        Lockout.hold(Duration.ofMillis(50));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 50);
    }

    @Test
    void passwordQueuePastTheCapIsRefusedAtOnce() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        List<Thread> holders = fill(Passwords.MAX_PENDING, () -> Passwords.capped(() -> {
            try {
                return release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                throw new IllegalStateException(ex);
            }
        }));
        Thread.sleep(200); // every holder is running or queued for an Argon2 slot
        long start = System.nanoTime();
        ApiError e = assertThrows(ApiError.class, () -> Passwords.verifyPasswordBlocking("correct horse battery", Passwords.DUMMY_HASH));
        assertEquals(429, e.status());
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < FAST_MS, "refused without queueing");
        release.countDown();
        for (Thread t : holders) t.join();
        assertEquals(false, Passwords.verifyPasswordBlocking("correct horse battery", Passwords.DUMMY_HASH));
    }
}
