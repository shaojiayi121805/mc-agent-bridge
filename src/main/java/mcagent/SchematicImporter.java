/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 一个不愿透露的初中生
 *
 * Sponge Schematic（.schem）读取器。
 * 只做“读 + 展开成方块下标”，不在这里改世界；世界写入由 WorldTools 统一做撤销栈。
 *
 * 兼容两种布局：
 *   1) 根 compound 直接有 Width/Height/Length/Palette/BlockData（Sponge v1/v2）
 *   2) 根 -> Schematic -> Blocks{Palette,Data}（Sponge v3）
 *
 * 不支持：BlockEntities 里的容器内容、实体、生物群系调色板；这些不冒充“已导入”。
 */
package mcagent;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

final class SchematicImporter {

    private SchematicImporter() {
    }

    static final long MAX_FILE_BYTES = 64L * 1024L * 1024L;
    static final long MAX_NBT_BYTES = 64L * 1024L * 1024L;
    static final int MAX_VOXELS = 2_000_000;

    static final class Imported {
        int width, height, length;
        int offX, offY, offZ;
        String[] palette;
        int[] indices;
        long total;

        int indexAt(int x, int y, int z) {
            /* Sponge 顺序：y -> z -> x */
            long i = ((long) y * length + z) * width + x;
            return i < 0 || i >= indices.length ? 0 : indices[(int) i];
        }
    }

    static Imported read(File file) throws Exception {
        if (file == null || !file.isFile()) throw new IOException("投影文件不存在");
        if (file.length() > MAX_FILE_BYTES) {
            throw new IOException("投影文件超过 64 MiB 上限: " + file.length());
        }
        CompoundTag root = NbtIo.readCompressed(file.toPath(), NbtAccounter.create(MAX_NBT_BYTES));
        CompoundTag sch = root.getCompound("Schematic").orElse(root);

        Imported out = new Imported();
        out.width = unsignedShort(sch, "Width");
        out.height = unsignedShort(sch, "Height");
        out.length = unsignedShort(sch, "Length");
        if (out.width <= 0 || out.height <= 0 || out.length <= 0) {
            throw new IOException("缺少有效的 Width/Height/Length");
        }
        out.total = (long) out.width * out.height * out.length;
        if (out.total > MAX_VOXELS) {
            throw new IOException("投影体积 " + out.total + " 超过 " + MAX_VOXELS + " 格上限");
        }

        CompoundTag blocks = sch.getCompoundOrEmpty("Blocks");
        CompoundTag paletteTag = blocks.getCompoundOrEmpty("Palette");
        if (paletteTag.keySet().isEmpty()) paletteTag = sch.getCompoundOrEmpty("Palette");
        if (paletteTag.keySet().isEmpty()) throw new IOException("缺少 Palette");

        Map<Integer, String> byIndex = new LinkedHashMap<>();
        int max = 0;
        for (String key : paletteTag.keySet()) {
            int idx = paletteTag.getInt(key).orElse(-1);
            if (idx < 0 || idx > 1_000_000) continue;
            byIndex.put(idx, key);
            max = Math.max(max, idx);
        }
        if (byIndex.isEmpty()) throw new IOException("Palette 为空");
        out.palette = new String[max + 1];
        java.util.Arrays.fill(out.palette, "minecraft:air");
        for (Map.Entry<Integer, String> e : byIndex.entrySet()) out.palette[e.getKey()] = e.getValue();

        byte[] data = blocks.getByteArray("Data").orElse(new byte[0]);
        if (data.length == 0) data = sch.getByteArray("BlockData").orElse(new byte[0]);
        if (data.length == 0) throw new IOException("缺少 Blocks.Data / BlockData");

        out.indices = new int[(int) out.total];
        int p = 0, value = 0, shift = 0;
        for (byte b : data) {
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                if (p < out.indices.length) out.indices[p++] = value;
                value = 0;
                shift = 0;
            } else {
                shift += 7;
                if (shift > 35) throw new IOException("BlockData varint 过长");
            }
            if (p >= out.indices.length) break;
        }

        /* Offset 是投影原点偏移，不是必填 */
        int[] off = sch.getIntArray("Offset").orElse(new int[]{0, 0, 0});
        if (off.length >= 3) {
            out.offX = off[0];
            out.offY = off[1];
            out.offZ = off[2];
        }
        return out;
    }

    private static int unsignedShort(CompoundTag t, String key) {
        return t.getShort(key).map(v -> v & 0xFFFF).orElse(0);
    }
}
