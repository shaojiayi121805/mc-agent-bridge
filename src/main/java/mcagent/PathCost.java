/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 寻路代价模型：纯逻辑，无 Minecraft / Carpet 依赖。
 * 抽出来的目的是让 PathFinder 与离线单测（tools\java\mcagent\PathCostTest.java）
 * 共用**同一套公式**，避免实验台复制一份后与实现漂移。
 */
package mcagent;

final class PathCost {
    /** 下落 1 格的水平代价修正（每格） */
    static final double DOWN_PER_BLOCK = 0.2 * 0.3;
    /** 上爬 1 格相对平走的附加代价 */
    static final double UP_EXTRA_COST = 0.8;
    /** 一步的理论最小代价：正交水平 + 下落 3 格 */
    static final double MIN_STEP_COST = 1.0 - 3 * DOWN_PER_BLOCK;

    private PathCost() {
    }

    /**
     * 单步代价。
     *
     * @param diagonal 对角移动（1.414 而非 1.0）
     * @param dy       垂直位移，+1 上爬、0 平走、负数为下落（最多 -3）
     */
    static double stepCost(boolean diagonal, int dy) {
        double step = diagonal ? 1.414 : 1.0;
        if (dy == 1) {
            step += UP_EXTRA_COST;
        }
        if (dy < 0) {
            step -= DOWN_PER_BLOCK * (-dy);
        }
        return step;
    }

    /**
     * 可采纳启发式：每一步必然伴随一格水平移动，没有原地升降。
     * 水平至少 max(dx,dz) 步，每步代价下界 MIN_STEP_COST；
     * 净上升 dy 至少 dy 次上爬，每次附加 UP_EXTRA_COST（不重复计水平部分）。
     */
    static double heuristic(int dx, int dz, int dy) {
        return Math.max(dx, dz) * MIN_STEP_COST + Math.max(0, dy) * UP_EXTRA_COST;
    }
}
