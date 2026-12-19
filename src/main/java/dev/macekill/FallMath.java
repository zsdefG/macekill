package dev.macekill;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure arithmetic behind {@link FallSpoof}'s movement budget: no Minecraft types, so the ladder
 * planner can be unit-tested on the JVM without starting a client or a server.
 */
final class FallMath {

    static final int BUDGET_PER_PACKET = 100;
    static final int GLIDE_BUDGET_PER_PACKET = 300;
    static final int PACKET_BUDGET_CAP = 5;
    static final int SAFETY_MARGIN = 12;
    static final double STEP_MAX = 9.5;
    static final double GLIDE_STEP_MAX = 17.0;

    private FallMath() {
    }

    /** The {@code q} the server uses for packet number {@code index}; past five it wraps to one. */
    static int budgetFor(int index) {
        return index > PACKET_BUDGET_CAP ? 1 : Math.max(1, index);
    }

    static int isqrt(int value) {
        if (value <= 0) {
            return 0;
        }
        int root = (int) Math.sqrt(value);
        while (root * root > value) {
            root--;
        }
        while ((root + 1) * (root + 1) <= value) {
            root++;
        }
        return root;
    }

    /**
     * Plans the hop heights for one burst.
     *
     * @param budgetBase packets this ladder may not count as preceding it in the current tick
     * @param target     desired height
     * @param maxSteps   hops available (the five-packet cap minus the client's own packet)
     * @param horizontal horizontal offset of an escape step; its square is charged to every hop
     * @param glide      budget the hops as if the player were flying
     */
    static List<Double> climb(int budgetBase, int target, int maxSteps, double horizontal, boolean glide) {
        List<Double> steps = new ArrayList<>();
        double offset = horizontal * horizontal;
        double current = 0.0;
        while (current < target - 1.0E-6 && steps.size() < maxSteps) {
            int index = budgetBase + steps.size() + 1;
            int budgetQ = budgetFor(index);
            boolean flying = glide && index >= 2;
            int perPacket = flying ? GLIDE_BUDGET_PER_PACKET : BUDGET_PER_PACKET;
            double stepMax = flying ? GLIDE_STEP_MAX : STEP_MAX;
            int maxAbs = isqrt((int) (perPacket * budgetQ - SAFETY_MARGIN - offset));
            double next = Math.min(target, Math.min(maxAbs, current + stepMax));
            if (next <= current + 1.0E-6) {
                break;
            }
            steps.add(next);
            current = next;
        }
        return steps;
    }
}
