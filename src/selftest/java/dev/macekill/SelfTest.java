package dev.macekill;

import java.util.List;

/**
 * Plain-JVM self test for the pure budget arithmetic. Run with
 * {@code ./gradlew selfTest --console=plain --offline} (no Minecraft required).
 */
public final class SelfTest {

    private static int passed;

    public static void main(String[] args) {
        budgetForWrapsPastFive();
        isqrtMatchesSquares();
        plainLadderReachesNineteenInFourHops();
        glideLadderReachesThirtyFourInFourHops();
        twoHopClimbStopsAtThirteen();
        escapeOffsetShrinksVerticalRoom();
        horizontalOffsetThatExceedsBudgetYieldsNoHops();
        System.out.println("SELFTEST PASS (" + passed + " checks)");
        ConfigEngineSelfTest.run();
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("FAIL: " + message);
        }
        passed++;
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        if (!expected.equals(actual)) {
            throw new AssertionError("FAIL: " + message + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void budgetForWrapsPastFive() {
        checkEquals(1, FallMath.budgetFor(1), "q(1)");
        checkEquals(1, FallMath.budgetFor(0), "q(0) clamps to 1");
        checkEquals(5, FallMath.budgetFor(5), "q(5)");
        checkEquals(1, FallMath.budgetFor(6), "q(6) wraps to 1");
        checkEquals(1, FallMath.budgetFor(99), "q(99) wraps to 1");
    }

    private static void isqrtMatchesSquares() {
        for (int n = 0; n <= 2000; n++) {
            int root = FallMath.isqrt(n);
            check(root * root <= n && (root + 1) * (root + 1) > n, "isqrt(" + n + ")=" + root);
        }
        checkEquals(9, FallMath.isqrt(92), "isqrt(92)");
        checkEquals(16, FallMath.isqrt(288), "isqrt(288)");
        checkEquals(19, FallMath.isqrt(388), "isqrt(388)");
        checkEquals(17, FallMath.isqrt(292), "isqrt(292)");
        checkEquals(34, FallMath.isqrt(1192), "isqrt(1192)");
        checkEquals(0, FallMath.isqrt(-5), "isqrt(negative)");
    }

    private static void plainLadderReachesNineteenInFourHops() {
        List<Double> ladder = FallMath.climb(0, 19, 4, 0.0, false);
        checkEquals(List.of(9.0, 13.0, 16.0, 19.0), ladder, "plain ladder");
        checkEquals(19.0, ladder.get(ladder.size() - 1), "plain ladder height");
    }

    private static void glideLadderReachesThirtyFourInFourHops() {
        List<Double> ladder = FallMath.climb(0, 34, 4, 0.0, true);
        checkEquals(List.of(9.0, 24.0, 29.0, 34.0), ladder, "glide ladder");
        checkEquals(34.0, ladder.get(ladder.size() - 1), "glide ladder height");
    }

    private static void twoHopClimbStopsAtThirteen() {
        List<Double> ladder = FallMath.climb(0, 17, 2, 0.0, false);
        checkEquals(List.of(9.0, 13.0), ladder, "two hop ladder is budget-limited");
    }

    private static void escapeOffsetShrinksVerticalRoom() {
        List<Double> withEscape = FallMath.climb(0, 19, 4, 9.0, false);
        List<Double> without = FallMath.climb(0, 19, 4, 0.0, false);
        check(!withEscape.isEmpty() && withEscape.get(0) < without.get(0),
                "escape offset lowers the first hop");
        checkEquals(2.0, withEscape.get(0), "first hop with 9 block horizontal offset");
    }

    private static void horizontalOffsetThatExceedsBudgetYieldsNoHops() {
        check(FallMath.climb(0, 19, 4, 30.0, false).isEmpty(),
                "horizontal offset squared above budget leaves no room to climb");
    }
}
