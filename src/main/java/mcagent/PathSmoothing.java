/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * 保守路径拉直（string pulling）：只在直连段逐格经 StepSafe 校验通过时才删中间点。
 * 纯逻辑、无 Minecraft 依赖，供 PathFinder 与离线单测共用。
 * 借鉴 my-bot-mod（MIT）的宽度感知平滑思路，但不引入其版本绑定。
 */
package mcagent;

import net.minecraft.core.BlockPos;
import java.util.ArrayList;
import java.util.List;

final class PathSmoothing {
    /** 用纯坐标的函数式接口（避免依赖 Minecraft 类型，便于离线单测） */
    @FunctionalInterface
    interface LineSafe {
        boolean canStep(int x0, int y0, int z0, int x1, int y1, int z1);
    }

    private PathSmoothing() {
    }

    /**
     * 拉直路径；返回原路径的子序列（起终点不变，顺序不变）。
     *
     * @param maxLookahead 最多向前尝试跨越多少个中间点，控制开销
     */
    static List<BlockPos> smooth(List<BlockPos> path, LineSafe safe, int maxLookahead) {
        if (path == null || path.size() <= 2 || maxLookahead <= 0) return path;
        List<BlockPos> out = new ArrayList<>();
        out.add(path.get(0));
        int i = 0;
        while (i < path.size() - 1) {
            int best = i + 1;
            int limit = Math.min(path.size() - 1, i + maxLookahead);
            for (int j = limit; j > i + 1; j--) {
                if (segmentSafe(path.get(i), path.get(j), safe)) {
                    best = j;
                    break;
                }
            }
            out.add(path.get(best));
            i = best;
        }
        return out;
    }

    /**
     * 逐水平格采样直连段；只允许每水平格升降不超过 1，保证 Army 的每 tick 跟随能跳/落。
     * 任何一格不安全就整段否决，绝不产出穿过障碍的捷径。
     */
    private static boolean segmentSafe(BlockPos a, BlockPos b, LineSafe safe) {
        int dx = b.getX() - a.getX();
        int dz = b.getZ() - a.getZ();
        int dy = b.getY() - a.getY();
        int n = Math.max(Math.abs(dx), Math.abs(dz));
        if (n == 0) return false;
        int px = a.getX(), py = a.getY(), pz = a.getZ();
        for (int s = 1; s <= n; s++) {
            int nx = a.getX() + (int) Math.round(dx * (double) s / n);
            int nz = a.getZ() + (int) Math.round(dz * (double) s / n);
            int ny = a.getY() + (int) Math.round(dy * (double) s / n);
            if (Math.abs(ny - py) > 1) return false;
            if (nx == px && nz == pz) continue;
            if (!safe.canStep(px, py, pz, nx, ny, nz)) return false;
            px = nx; py = ny; pz = nz;
        }
        return px == b.getX() && py == b.getY() && pz == b.getZ();
    }
}
