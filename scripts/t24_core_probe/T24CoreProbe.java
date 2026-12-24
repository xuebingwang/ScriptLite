import android.graphics.Rect;

import com.scriptlite.image.ColorMatchAlgorithm;
import com.scriptlite.image.ColorMatchConfig;
import com.scriptlite.image.ColorMatcher;
import com.scriptlite.image.ColorOffset;
import com.scriptlite.image.MatchPoint;
import com.scriptlite.image.MultiColorMatcher;
import com.scriptlite.image.MultiColorSearchStats;
import com.scriptlite.image.PixelBuffer;
import com.scriptlite.image.RegionLimitConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * T24 core-image 真机探针（不新增自检页、不安装额外 APK）：
 * 通过 app_process 直接加载 core-image 类，在真机 Android 运行时验证
 * MultiColorMatcher 的命中/未命中/偏移点上限/区域越界/已释放 buffer/RegionConstraints/
 * 三种阈值算法与 T23 ColorMatcher 语义一致/stride padding 等路径。
 */
public class T24CoreProbe {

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

    private static PixelBuffer buffer(int w, int h, int fill) {
        int[] pixels = new int[w * h];
        Arrays.fill(pixels, fill);
        return PixelBuffer.Companion.fromPixels(w, h, pixels, w);
    }

    private static PixelBuffer withPixels(int w, int h, int[][] points, int fill) {
        int[] pixels = new int[w * h];
        Arrays.fill(pixels, fill);
        for (int[] p : points) {
            pixels[p[1] * w + p[0]] = p[2];
        }
        return PixelBuffer.Companion.fromPixels(w, h, pixels, w);
    }

    private static List<ColorOffset> offsets(ColorOffset... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    private static RegionLimitConfig defaultLimits() {
        return new RegionLimitConfig(1, 1, 1_000_000L);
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
        final int RED = 0xFFFF0000;
        final int GREEN = 0xFF00FF00;
        final int BLUE = 0xFF0000FF;
        final int BLACK = 0xFF000000;

        // 1) 基准 + 2 个偏移点命中：返回基准点绝对坐标、score=1、stats 可观测
        PixelBuffer b1 = withPixels(8, 8, new int[][]{
                {2, 2, RED}, {3, 2, GREEN}, {2, 3, BLUE},
        }, BLACK);
        MultiColorSearchStats s1 = new MultiColorSearchStats();
        MatchPoint hit1 = MultiColorMatcher.INSTANCE.findMultiColor(
                b1, RED,
                offsets(new ColorOffset(1, 0, GREEN), new ColorOffset(0, 1, BLUE)),
                new Rect(0, 0, 8, 8), 10, s1, defaultLimits());
        check("基准+2偏移点命中返回基准坐标 (2,2)", hit1 != null && hit1.getX() == 2 && hit1.getY() == 2);
        check("命中 score=1.0", hit1 != null && Math.abs(hit1.getScore() - 1.0f) < 1e-6f);
        check("stats hitCount=1", s1.getHitCount() == 1);
        check("stats scannedPixels=19（行优先首命中提前结束）", s1.getScannedPixels() == 19L);
        check("stats baseCandidates=1", s1.getBaseCandidates() == 1L);
        check("stats offsetChecks=2", s1.getOffsetChecks() == 2L);
        check("stats offsetCount=2", s1.getOffsetCount() == 2);
        check("stats searchedRegion=(0,0,8,8)", s1.getSearchedRegion() != null
                && s1.getSearchedRegion().left == 0 && s1.getSearchedRegion().top == 0
                && s1.getSearchedRegion().right == 8 && s1.getSearchedRegion().bottom == 8);
        check("stats algorithm=CHANNEL_TOLERANCE threshold=10", s1.getAlgorithm() == ColorMatchAlgorithm.CHANNEL_TOLERANCE
                && Math.abs(s1.getThreshold() - 10.0) < 1e-9);
        check("stats parameterError=null rejected=false", s1.getParameterError() == null && !s1.getRejected());
        check("stats elapsedMs >= 0", s1.getElapsedMs() >= 0.0);

        // 2) 区域偏移：返回源图绝对坐标（不是相对 region 的 0,0）
        MultiColorSearchStats s2 = new MultiColorSearchStats();
        MatchPoint hit2 = MultiColorMatcher.INSTANCE.findMultiColor(
                b1, RED,
                offsets(new ColorOffset(1, 0, GREEN), new ColorOffset(0, 1, BLUE)),
                new Rect(2, 2, 8, 8), 10, s2, defaultLimits());
        check("region 偏移时返回源图绝对坐标 (2,2)", hit2 != null && hit2.getX() == 2 && hit2.getY() == 2);
        check("region 偏移时 scannedPixels=1", s2.getScannedPixels() == 1L);
        check("region 偏移时 searchedRegion=(2,2,8,8)", s2.getSearchedRegion() != null
                && s2.getSearchedRegion().left == 2 && s2.getSearchedRegion().top == 2);

        // 3) 未命中返回 null，stats 可观测
        MultiColorSearchStats s3 = new MultiColorSearchStats();
        MatchPoint miss3 = MultiColorMatcher.INSTANCE.findMultiColor(
                b1, RED,
                offsets(new ColorOffset(1, 0, 0xFFFFFFFF)),
                new Rect(2, 2, 3, 3), 10, s3, defaultLimits());
        check("偏移点颜色不符未命中返回 null", miss3 == null);
        check("未命中 stats hitCount=0 scannedPixels=1 baseCandidates=1 offsetChecks=1",
                s3.getHitCount() == 0 && s3.getScannedPixels() == 1L
                        && s3.getBaseCandidates() == 1L && s3.getOffsetChecks() == 1L);
        check("未命中 stats parameterError=null", s3.getParameterError() == null);

        // 4) 偏移点越界：仅该候选失败，不崩溃
        PixelBuffer b4 = withPixels(8, 8, new int[][]{{7, 7, RED}}, BLACK);
        MultiColorSearchStats s4 = new MultiColorSearchStats();
        MatchPoint miss4 = MultiColorMatcher.INSTANCE.findMultiColor(
                b4, RED, offsets(new ColorOffset(1, 0, RED)),
                new Rect(7, 7, 8, 8), 10, s4, defaultLimits());
        check("偏移点越界不崩溃且不命中", miss4 == null && s4.getOffsetChecks() == 1L && s4.getParameterError() == null);

        // 5) 偏移点数量边界：8 个允许，9 个抛 IllegalArgumentException 且 stats 记录原因
        List<ColorOffset> eight = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            eight.add(new ColorOffset(0, 0, RED));
        }
        MultiColorSearchStats s5ok = new MultiColorSearchStats();
        MatchPoint hit5 = MultiColorMatcher.INSTANCE.findMultiColor(
                b1, RED, eight, new Rect(2, 2, 3, 3), 10, s5ok, defaultLimits());
        check("8 个偏移点允许并命中", hit5 != null && hit5.getX() == 2 && s5ok.getOffsetChecks() == 8L);

        List<ColorOffset> nine = new ArrayList<>(eight);
        nine.add(new ColorOffset(0, 0, RED));
        MultiColorSearchStats s5bad = new MultiColorSearchStats();
        expect("9 个偏移点抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        b1, RED, nine, new Rect(2, 2, 3, 3), 10, s5bad, defaultLimits()));
        check("偏移点超 8 stats.parameterError 含 8 且 offsetCount=9",
                s5bad.getParameterError() != null && s5bad.getParameterError().contains("8")
                        && s5bad.getOffsetCount() == 9 && s5bad.getHitCount() == 0);

        // 6) region 越界 / 空 region：抛 IllegalArgumentException 且 stats.parameterError 记录
        MultiColorSearchStats s6a = new MultiColorSearchStats();
        expect("region 完全越界抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        b1, RED, offsets(), new Rect(100, 100, 120, 120), 10, s6a, defaultLimits()));
        check("region 越界 stats.parameterError 非空且 searchedRegion=null",
                s6a.getParameterError() != null && s6a.getSearchedRegion() == null);

        MultiColorSearchStats s6b = new MultiColorSearchStats();
        expect("空 region 抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        b1, RED, offsets(), new Rect(2, 2, 2, 4), 10, s6b, defaultLimits()));
        check("空 region stats.parameterError 非空", s6b.getParameterError() != null);

        // 7) 已释放 buffer：抛 IllegalStateException 且 stats.parameterError 记录
        PixelBuffer released = withPixels(8, 8, new int[][]{{2, 2, RED}}, BLACK);
        released.release();
        MultiColorSearchStats s7 = new MultiColorSearchStats();
        expect("已释放 buffer 抛 IllegalStateException", IllegalStateException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        released, RED, offsets(), new Rect(0, 0, 8, 8), 10, s7, defaultLimits()));
        check("已释放 buffer stats.parameterError 含 已释放",
                s7.getParameterError() != null && s7.getParameterError().contains("已释放"));

        // 8) RegionConstraints 复用：单次扫描上限 / 最小区域 / 非法 limits
        MultiColorSearchStats s8a = new MultiColorSearchStats();
        expect("超过单次扫描上限抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        b1, RED, offsets(), new Rect(0, 0, 8, 8), 10, s8a,
                        new RegionLimitConfig(1, 1, 16L)));
        check("超扫描上限 stats.rejected=true 且 parameterError 含 上限",
                s8a.getRejected() && s8a.getParameterError() != null && s8a.getParameterError().contains("上限"));

        MultiColorSearchStats s8b = new MultiColorSearchStats();
        expect("小于最小区域抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        b1, RED, offsets(), new Rect(2, 2, 3, 3), 10, s8b,
                        new RegionLimitConfig(2, 2, 1_000_000L)));
        check("小于最小区域 stats.rejected=true", s8b.getRejected() && s8b.getParameterError() != null);

        MultiColorSearchStats s8c = new MultiColorSearchStats();
        expect("非法 limits 抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        b1, RED, offsets(), new Rect(0, 0, 8, 8), 10, s8c,
                        new RegionLimitConfig(1, 1, 0L)));
        check("非法 limits stats.parameterError 非空", s8c.getParameterError() != null);

        // 9) 阈值/相似度语义对齐 T23 ColorMatcher（基准点与偏移点）
        verifyAlgorithmAlignment("CHANNEL_TOLERANCE", ColorMatchAlgorithm.CHANNEL_TOLERANCE,
                0xFF808080, 0xFF8A8080, 10.0, 9.0, 0xFF8A8080, 0xFF8B8080);
        verifyAlgorithmAlignment("EUCLIDEAN_DISTANCE", ColorMatchAlgorithm.EUCLIDEAN_DISTANCE,
                0xFF808080, 0xFF868880, 10.0, 9.99, 0xFF868880, 0xFF878880);
        verifyAlgorithmAlignment("SIMILARITY_PERCENT", ColorMatchAlgorithm.SIMILARITY_PERCENT,
                0xFF808080, 0xFF868880, 97.7, 97.8, 0xFF868880, 0xFF878880);

        // 10) alpha 忽略：半透明像素与不透明目标色仍匹配
        PixelBuffer alphaBuf = withPixels(2, 1, new int[][]{{0, 0, 0x00808080}}, 0x00000000);
        MultiColorSearchStats s10 = new MultiColorSearchStats();
        MatchPoint hit10 = MultiColorMatcher.INSTANCE.findMultiColor(
                alphaBuf, 0xFF808080, offsets(), new Rect(0, 0, 1, 1), 10, s10, defaultLimits());
        check("alpha 忽略（半透明像素匹配不透明目标色）", hit10 != null && hit10.getX() == 0);

        // 11) 负偏移与“偏移点在 region 外但仍在源图内”均可命中
        PixelBuffer b11 = withPixels(8, 8, new int[][]{
                {4, 4, RED}, {3, 4, GREEN}, {4, 3, BLUE},
        }, BLACK);
        MultiColorSearchStats s11a = new MultiColorSearchStats();
        MatchPoint hit11a = MultiColorMatcher.INSTANCE.findMultiColor(
                b11, RED,
                offsets(new ColorOffset(-1, 0, GREEN), new ColorOffset(0, -1, BLUE)),
                new Rect(4, 4, 5, 5), 10, s11a, defaultLimits());
        check("负偏移命中且返回基准坐标 (4,4)", hit11a != null && hit11a.getX() == 4 && hit11a.getY() == 4);
        check("负偏移 offsetChecks=2", s11a.getOffsetChecks() == 2L);

        // 12) 非法 threshold 配置：抛 IllegalArgumentException 且 stats.parameterError 记录
        MultiColorSearchStats s12 = new MultiColorSearchStats();
        expect("CHANNEL_TOLERANCE threshold=300 抛 IllegalArgumentException", IllegalArgumentException.class, () ->
                MultiColorMatcher.INSTANCE.findMultiColor(
                        b1, RED, offsets(), new Rect(0, 0, 8, 8),
                        new ColorMatchConfig(ColorMatchAlgorithm.CHANNEL_TOLERANCE, 300.0),
                        s12, defaultLimits()));
        check("非法 threshold stats.parameterError 含 threshold",
                s12.getParameterError() != null && s12.getParameterError().contains("threshold"));

        // 13) stats 复用：每次调用开始时重置
        MultiColorSearchStats reused = new MultiColorSearchStats();
        MultiColorMatcher.INSTANCE.findMultiColor(
                b1, RED, offsets(new ColorOffset(1, 0, GREEN)), new Rect(2, 2, 3, 3),
                10, reused, defaultLimits());
        check("stats 首次命中 hitCount=1 offsetChecks=1",
                reused.getHitCount() == 1 && reused.getOffsetChecks() == 1L);
        MultiColorMatcher.INSTANCE.findMultiColor(
                b1, 0xFF123456, offsets(), new Rect(0, 0, 8, 8), 10, reused, defaultLimits());
        check("stats 复用后重置 hitCount=0 offsetChecks=0 parameterError=null",
                reused.getHitCount() == 0 && reused.getOffsetChecks() == 0L
                        && reused.getParameterError() == null && reused.getScannedPixels() == 64L);

        // 14) stride 行尾 padding 不参与扫描
        int w = 4, h = 3, stride = 6;
        int[] padded = new int[stride * h];
        Arrays.fill(padded, BLACK);
        // 行尾 padding 放一个“基准+偏移”完整图案，若误扫 padding 会提前命中
        padded[1 * stride + 4] = RED;
        padded[1 * stride + 5] = GREEN;
        // 真实像素区 (2,1) 放基准，(3,1) 放偏移
        padded[1 * stride + 2] = RED;
        padded[1 * stride + 3] = GREEN;
        PixelBuffer strideBuf = PixelBuffer.Companion.fromPixels(w, h, padded, stride);
        MultiColorSearchStats s11 = new MultiColorSearchStats();
        MatchPoint hit11 = MultiColorMatcher.INSTANCE.findMultiColor(
                strideBuf, RED, offsets(new ColorOffset(1, 0, GREEN)),
                new Rect(0, 0, w, h), 10, s11, defaultLimits());
        check("stride padding 不扫描：命中真实像素 (2,1)", hit11 != null && hit11.getX() == 2 && hit11.getY() == 1);
        check("stride padding 不扫描：scannedPixels=7", s11.getScannedPixels() == 7L);
    }

    private static void verifyAlgorithmAlignment(
            String label,
            ColorMatchAlgorithm algorithm,
            int target,
            int pixel,
            double passThreshold,
            double failThreshold,
            int offsetPassPixel,
            int offsetFailPixel) {
        ColorMatchConfig passCfg = new ColorMatchConfig(algorithm, passThreshold);
        ColorMatchConfig failCfg = new ColorMatchConfig(algorithm, failThreshold);
        Rect one = new Rect(0, 0, 1, 1);

        // 基准点：ColorMatcher.findColor 与 MultiColorMatcher（空 offsets）逐项一致
        PixelBuffer baseBuf = withPixels(1, 1, new int[][]{{0, 0, pixel}}, 0xFF000000);
        MatchPoint colorPass = ColorMatcher.INSTANCE.findColor(
                baseBuf, target, one, passCfg, null, defaultLimits());
        MultiColorSearchStats multiPassStats = new MultiColorSearchStats();
        MatchPoint multiPass = MultiColorMatcher.INSTANCE.findMultiColor(
                baseBuf, target, Collections.emptyList(), one, passCfg, multiPassStats, defaultLimits());
        check(label + " 基准点通过阈值：findColor 与 findMultiColor 均命中且坐标/score 一致",
                colorPass != null && multiPass != null
                        && colorPass.getX() == multiPass.getX() && colorPass.getY() == multiPass.getY()
                        && Math.abs(colorPass.getScore() - multiPass.getScore()) < 1e-6f);

        MatchPoint colorFail = ColorMatcher.INSTANCE.findColor(
                baseBuf, target, one, failCfg, null, defaultLimits());
        MultiColorSearchStats multiFailStats = new MultiColorSearchStats();
        MatchPoint multiFail = MultiColorMatcher.INSTANCE.findMultiColor(
                baseBuf, target, Collections.emptyList(), one, failCfg, multiFailStats, defaultLimits());
        check(label + " 基准点未过阈值：findColor 与 findMultiColor 均返回 null",
                colorFail == null && multiFail == null);

        // 偏移点：同一阈值语义（基准精确匹配，偏移点像素按 pass/fail 阈值判定）
        PixelBuffer offsetPassBuf = withPixels(2, 1, new int[][]{{0, 0, target}, {1, 0, offsetPassPixel}}, 0xFF000000);
        MultiColorSearchStats offsetPassStats = new MultiColorSearchStats();
        MatchPoint offsetPass = MultiColorMatcher.INSTANCE.findMultiColor(
                offsetPassBuf, target, offsets(new ColorOffset(1, 0, target)),
                new Rect(0, 0, 1, 1), passCfg, offsetPassStats, defaultLimits());
        check(label + " 偏移点通过阈值命中", offsetPass != null && offsetPass.getX() == 0
                && offsetPassStats.getOffsetChecks() == 1L);

        PixelBuffer offsetFailBuf = withPixels(2, 1, new int[][]{{0, 0, target}, {1, 0, offsetFailPixel}}, 0xFF000000);
        MultiColorSearchStats offsetFailStats = new MultiColorSearchStats();
        MatchPoint offsetFail = MultiColorMatcher.INSTANCE.findMultiColor(
                offsetFailBuf, target, offsets(new ColorOffset(1, 0, target)),
                new Rect(0, 0, 1, 1), failCfg, offsetFailStats, defaultLimits());
        check(label + " 偏移点未过阈值返回 null", offsetFail == null && offsetFailStats.getOffsetChecks() == 1L);
    }
}
