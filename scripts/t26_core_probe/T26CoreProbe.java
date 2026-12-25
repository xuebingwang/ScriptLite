import com.scriptlite.image.WaitEngine;
import com.scriptlite.image.WaitPoll;
import com.scriptlite.image.WaitStats;

import java.util.concurrent.atomic.AtomicInteger;

import kotlin.jvm.functions.Function0;

/**
 * T26 core-image 真机探针（不新增自检页、不安装额外 APK）：
 * 通过 app_process 直接加载 core-image 的 WaitEngine / WaitStats，在真机 Android 运行时验证
 * 轮询命中、超时 null、pollMs 间隔生效、失败记录 lastError 后继续、stop 快速打断、
 * 参数校验抛 IllegalArgumentException、异常路径 stats 更新与 stats 复用重置。
 */
public class T26CoreProbe {

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static int passed = 0;

    private static void check(String name, boolean condition) {
        if (!condition) {
            throw new AssertionError("FAIL: " + name);
        }
        passed++;
        System.out.println("PASS: " + name);
    }

    private static void expect(String name, Class<? extends Throwable> type, ThrowingRunnable body) {
        try {
            body.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                passed++;
                System.out.println("PASS: " + name + " -> " + t.getClass().getSimpleName() + ": " + t.getMessage());
                return;
            }
            throw new AssertionError("FAIL: " + name + " 期望 " + type.getSimpleName() + "，实际 " + t, t);
        }
        throw new AssertionError("FAIL: " + name + " 未抛出 " + type.getSimpleName());
    }

    private static Function0<Boolean> flag(final boolean[] value) {
        return new Function0<Boolean>() {
            @Override
            public Boolean invoke() {
                return value[0];
            }
        };
    }

    private static Function0<Boolean> neverStop() {
        final boolean[] value = new boolean[] { false };
        return flag(value);
    }

    private static <T> WaitPoll<T> poll(Function0<WaitPoll<T>> body) {
        return body.invoke();
    }

    @SuppressWarnings("unchecked")
    private static <T> T waitFor(
            long timeoutMs,
            long pollMs,
            Function0<Boolean> stopRequested,
            final WaitStats stats,
            Function0<WaitPoll<T>> poll) {
        return WaitEngine.INSTANCE.waitFor(timeoutMs, pollMs, stopRequested, stats, poll);
    }

    public static void main(String[] args) {
        try {
            run();
            System.out.println("CORE RESULT: ALL PASS (" + passed + " checks)");
        } catch (Throwable t) {
            t.printStackTrace(System.out);
            System.out.println("CORE RESULT: FAIL");
            System.exit(1);
        }
    }

    private static void run() {
        check("默认 timeoutMs=5000", WaitEngine.DEFAULT_TIMEOUT_MS == 5000L);
        check("默认 pollMs=200", WaitEngine.DEFAULT_POLL_MS == 200L);
        check("stop 检查切片=50ms", WaitEngine.STOP_CHECK_SLICE_MS == 50L);

        // 1) 首轮命中原样返回，stats 记录轮询次数/耗时/结束原因
        final AtomicInteger polls1 = new AtomicInteger();
        WaitStats s1 = new WaitStats();
        String hit = waitFor(100L, 10L, neverStop(), s1, () -> {
            polls1.incrementAndGet();
            return new WaitPoll.Hit<>("hit-value");
        });
        check("命中返回值", "hit-value".equals(hit));
        check("命中 stats.hit=true/timedOut=false/stopped=false",
                s1.getHit() && !s1.getTimedOut() && !s1.getStopped());
        check("命中 pollCount=1", s1.getPollCount() == 1 && polls1.get() == 1);
        check("命中 stats.timeoutMs/pollMs 记录", s1.getTimeoutMs() == 100L && s1.getPollMs() == 10L);
        check("命中 elapsedMs>=0", s1.getElapsedMs() >= 0.0 && s1.getElapsedNanos() >= 0L);
        check("命中 lastError=null", s1.getLastError() == null);

        // 2) 超时返回 null，轮询按 pollMs 推进
        WaitStats s2 = new WaitStats();
        String miss = waitFor(250L, 80L, neverStop(), s2, new Function0<WaitPoll<String>>() {
            @Override
            public WaitPoll<String> invoke() {
                return WaitPoll.Miss.INSTANCE;
            }
        });
        check("超时返回 null", miss == null);
        check("超时 stats.timedOut=true/hit=false/stopped=false",
                s2.getTimedOut() && !s2.getHit() && !s2.getStopped());
        check("超时 pollCount>=2 且未超过预期上限", s2.getPollCount() >= 2 && s2.getPollCount() <= 5);
        check("超时 elapsedMs 覆盖 timeoutMs", s2.getElapsedMs() >= 240.0);
        check("超时 lastError=null", s2.getLastError() == null);

        // 3) pollMs 间隔生效：短间隔多轮、长间隔首轮后等到超时不再轮询
        WaitStats s3Short = new WaitStats();
        waitFor(320L, 100L, neverStop(), s3Short, () -> WaitPoll.Miss.INSTANCE);
        WaitStats s3Long = new WaitStats();
        long taskStart = System.nanoTime();
        String longResult = T26CoreProbe.<String>waitFor(320L, 1000L, neverStop(), s3Long, () -> WaitPoll.Miss.INSTANCE);
        long longElapsedMs = (System.nanoTime() - taskStart) / 1_000_000L;
        check("长 pollMs 超时返回 null", longResult == null);
        check("长 pollMs pollCount=1", s3Long.getPollCount() == 1);
        check("短 pollMs pollCount>=3", s3Short.getPollCount() >= 3);
        check("短 pollMs 轮询次数多于长 pollMs", s3Short.getPollCount() > s3Long.getPollCount());
        check("长 pollMs 实际等待约 timeoutMs", longElapsedMs >= 300L && longElapsedMs < 900L);

        // 4) 单轮失败记录 lastError 后继续等待，随后命中
        final AtomicInteger polls4 = new AtomicInteger();
        WaitStats s4 = new WaitStats();
        String hitAfterFail = waitFor(200L, 10L, neverStop(), s4, () -> {
            if (polls4.incrementAndGet() == 1) {
                return new WaitPoll.Failed("SCREENSHOT_TIMEOUT", "首轮截图超时");
            }
            return new WaitPoll.Hit<>("ok");
        });
        check("失败后命中返回值", "ok".equals(hitAfterFail));
        check("失败后命中 pollCount=2", s4.getPollCount() == 2);
        check("lastError 记录失败错误码与消息",
                "SCREENSHOT_TIMEOUT: 首轮截图超时".equals(s4.getLastError()));
        check("失败后命中 stats.hit=true", s4.getHit() && !s4.getTimedOut() && !s4.getStopped());

        // 5) 持续失败直到超时：返回 null 且保留最后错误
        WaitStats s5 = new WaitStats();
        String failTimeout = T26CoreProbe.<String>waitFor(130L, 40L, neverStop(), s5, () -> new WaitPoll.Failed("X", "m"));
        check("持续失败超时返回 null", failTimeout == null);
        check("持续失败 stats.timedOut=true", s5.getTimedOut() && !s5.getHit());
        check("持续失败保留 lastError", "X: m".equals(s5.getLastError()));
        check("持续失败 pollCount>=2", s5.getPollCount() >= 2);

        // 6) 开始前已 stop：不探测，直接 null 且 stopped=true
        final boolean[] stoppedBefore = new boolean[] { true };
        final AtomicInteger polls6 = new AtomicInteger();
        WaitStats s6 = new WaitStats();
        String preStop = waitFor(5000L, 100L, flag(stoppedBefore), s6, () -> {
            polls6.incrementAndGet();
            return new WaitPoll.Hit<>("never");
        });
        check("开始前 stop 返回 null", preStop == null);
        check("开始前 stop 不探测", polls6.get() == 0 && s6.getPollCount() == 0);
        check("开始前 stop stats.stopped=true/timedOut=false", s6.getStopped() && !s6.getTimedOut() && !s6.getHit());
        check("开始前 stop elapsedMs 很小", s6.getElapsedMs() < 100.0);

        // 7) 等待期间 stop：50ms 切片内快速返回，不卡满 timeout
        final long[] stopAt = new long[] { System.nanoTime() + 160_000_000L };
        Function0<Boolean> stopLater = new Function0<Boolean>() {
            @Override
            public Boolean invoke() {
                return System.nanoTime() >= stopAt[0];
            }
        };
        WaitStats s7 = new WaitStats();
        long start7 = System.nanoTime();
        String stopped = T26CoreProbe.<String>waitFor(3000L, 100L, stopLater, s7, () -> WaitPoll.Miss.INSTANCE);
        long elapsed7 = (System.nanoTime() - start7) / 1_000_000L;
        check("等待期间 stop 返回 null", stopped == null);
        check("等待期间 stop stats.stopped=true/timedOut=false",
                s7.getStopped() && !s7.getTimedOut() && !s7.getHit());
        check("等待期间 stop 快速返回（<900ms，远小于 3000ms）", elapsed7 < 900L && s7.getElapsedMs() < 900.0);
        check("等待期间 stop 后未继续轮询", s7.getPollCount() <= 3);

        // 8) 参数校验：timeoutMs<0 / pollMs<=0 抛 IllegalArgumentException
        final Function0<Boolean> nope = neverStop();
        final Function0<WaitPoll<String>> poll = () -> WaitPoll.Miss.INSTANCE;
        expect("timeoutMs=-1 抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                WaitEngine.INSTANCE.waitFor(-1L, 100L, nope, new WaitStats(), poll));
        expect("pollMs=0 抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                WaitEngine.INSTANCE.waitFor(100L, 0L, nope, new WaitStats(), poll));
        expect("pollMs=-5 抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                WaitEngine.INSTANCE.waitFor(100L, -5L, nope, new WaitStats(), poll));

        // 9) 探测抛异常：异常向上传播且 finally 更新 elapsed，不误标 hit/timedOut/stopped
        WaitStats s9 = new WaitStats();
        expect("poll 异常向上传播", IllegalStateException.class, () ->
                WaitEngine.INSTANCE.waitFor(100L, 10L, nope, s9, new Function0<WaitPoll<String>>() {
                    @Override
                    public WaitPoll<String> invoke() {
                        throw new IllegalStateException("boom");
                    }
                }));
        check("poll 异常后 pollCount=1", s9.getPollCount() == 1);
        check("poll 异常后 elapsedNanos>=0", s9.getElapsedNanos() >= 0L);
        check("poll 异常后结束标记均为 false",
                !s9.getHit() && !s9.getTimedOut() && !s9.getStopped());

        // 10) timeoutMs=0 只探测一次；stats 复用重置上一轮状态
        WaitStats shared = new WaitStats();
        shared.setLastError("old");
        shared.setHit(true);
        String zeroHit = waitFor(0L, 100L, neverStop(), shared, () -> new WaitPoll.Hit<>("zero"));
        check("timeoutMs=0 仍探测一次并命中", "zero".equals(zeroHit) && shared.getPollCount() == 1);
        check("stats 复用重置 lastError/hit", shared.getLastError() == null && shared.getHit());
        String zeroMiss = T26CoreProbe.<String>waitFor(0L, 100L, neverStop(), shared, () -> WaitPoll.Miss.INSTANCE);
        check("timeoutMs=0 未命中返回 null 且 timedOut=true",
                zeroMiss == null && shared.getPollCount() == 1 && shared.getTimedOut() && !shared.getHit());
        check("stats 复用轮询计数重置", shared.getTimeoutMs() == 0L && shared.getPollMs() == 100L);
    }
}
