package mcagent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 按 UUID 记忆的敌人上下文：环形缓冲 + 指数滑动平均 + Beta 倾向估计。
 *
 * <p>现有 {@code CombatData.EnemyProfile} 只有全局累加（kills / avgDealt / encounters），
 * 分不清"上一秒还在贴脸"和"三分钟前远远放过一箭"。这个类补的是<b>时间局部性</b>：
 * 最近 16 次观测进环形缓冲，行为倾向用 Beta(α,β) 估，久不见就衰减。
 *
 * <p>不持久化到 NBT，落盘用一个扁平 TSV（<code>model/enemy_context.tsv</code>），
 * 原因是 NBT 里塞不定长数组容易把存档搞坏；文件损坏时整份丢弃、重新学，不影响开服。
 *
 * <p><b>未验证</b>：编写环境无 javac，未编译、未实机跑过。
 */
public final class EnemyContext {

    /** 每敌人保留的观测数，够算局部均值，又不至于把内存吃满。 */
    private static final int RING = 16;

    /** 最多记多少个敌人，超出按"最久没见"淘汰（对应第六条：存储不得写满）。 */
    private static final int MAX_ENTRIES = 256;

    /** 超过这么多 tick 没再见到，就当作新敌人重新学。 */
    private static final long STALE_TICKS = 20L * 60 * 10; // 10 分钟

    /** 观测结构：一条就够，别塞大对象。 */
    public record Observation(long tick, double hpRatio, double distance,
                              boolean holdingShield, boolean holdingRanged,
                              double damageDealtToMe, boolean attackedFirst) {
    }

    /** 对外快照，调用方只读。 */
    public record Snapshot(UUID id, int samples, double hpRatio, double distance,
                           double shieldRate, double rangedRate, double aggression,
                           double avgDealtRecent, int encounters, long lastSeenTick,
                           double threatScore) {
    }

    private static final class Entry {
        final UUID id;
        final double[] hp = new double[RING];
        final double[] dist = new double[RING];
        final boolean[] shield = new boolean[RING];
        final boolean[] ranged = new boolean[RING];
        final double[] dealt = new double[RING];
        int head;
        int size;

        // Beta(α,β) 的累加量，用它估"主动开打"的倾向
        double alpha = 1.0;
        double beta = 1.0;

        double emaDealt = 0.0;
        double emaHp = 1.0;
        double emaDist = 8.0;
        int encounters;
        long lastSeenTick;
        boolean seen;

        Entry(UUID id) {
            this.id = id;
        }

        void push(Observation o, double emaAlpha) {
            hp[head] = o.hpRatio();
            dist[head] = o.distance();
            shield[head] = o.holdingShield();
            ranged[head] = o.holdingRanged();
            dealt[head] = o.damageDealtToMe();
            head = (head + 1) % RING;
            if (size < RING) {
                size++;
            }
            emaDealt = emaDealt * (1 - emaAlpha) + o.damageDealtToMe() * emaAlpha;
            emaHp = emaHp * (1 - emaAlpha) + o.hpRatio() * emaAlpha;
            emaDist = emaDist * (1 - emaAlpha) + o.distance() * emaAlpha;
            if (o.attackedFirst()) {
                alpha += 1.0;
            } else {
                beta += 1.0;
            }
            lastSeenTick = o.tick();
        }

        double rate(boolean[] arr) {
            if (size == 0) {
                return 0.0;
            }
            int c = 0;
            for (int k = 0; k < size; k++) {
                if (arr[k]) {
                    c++;
                }
            }
            return (double) c / size;
        }

        Snapshot snapshot() {
            double aggression = alpha / (alpha + beta);
            // 与 CombatData.EnemyProfile.threatScore() 同口径：kills*2 + avgDealt*0.5 + encounters*0.3
            double threat = encounters * 0.3 + emaDealt * 0.5 + aggression * 2.0;
            return new Snapshot(id, size, emaHp, emaDist, rate(shield), rate(ranged),
                    aggression, emaDealt, encounters, lastSeenTick, threat);
        }
    }

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    private final double emaAlpha;
    private long tick;

    public EnemyContext() {
        this(0.25);
    }

    public EnemyContext(double emaAlpha) {
        this.emaAlpha = Math.max(0.01, Math.min(0.9, emaAlpha));
    }

    /** 每 tick 或每次 sense 调用一次。 */
    public void observe(UUID id, Observation o) {
        tick = Math.max(tick, o.tick());
        Entry e = entries.get(id);
        if (e == null) {
            if (entries.size() >= MAX_ENTRIES) {
                evictOldest();
            }
            e = new Entry(id);
            entries.put(id, e);
        }
        if (e.seen && o.tick() - e.lastSeenTick > STALE_TICKS) {
            // 隔太久，旧的环和 Beta 都不再可信，重置但保留累计遭遇数
            int keep = e.encounters;
            entries.put(id, new Entry(id));
            e = entries.get(id);
            e.encounters = keep;
        }
        e.push(o, emaAlpha);
        if (!e.seen) {
            e.seen = true;
            e.encounters = 0;
        }
    }

    /** 一次交战结束（自己或对方撤了）时调一次，累计遭遇数。 */
    public void endEncounter(UUID id) {
        Entry e = entries.get(id);
        if (e != null) {
            e.encounters++;
        }
    }

    public Snapshot snapshot(UUID id) {
        Entry e = entries.get(id);
        return e == null ? null : e.snapshot();
    }

    /** 供特征拼装用：拿不到就返回中性值，不要返回 null 让上游 NPE。 */
    public double threatOrNeutral(UUID id) {
        Entry e = entries.get(id);
        return e == null ? 0.0 : e.snapshot().threatScore();
    }

    public int size() {
        return entries.size();
    }

    /** 定期清一遍，防止长期挂着几百个只见过一面的僵尸。 */
    public int prune(long nowTick) {
        int removed = 0;
        var it = entries.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            if (nowTick - en.getValue().lastSeenTick > STALE_TICKS) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    private void evictOldest() {
        entries.entrySet().stream()
                .min(Comparator.comparingLong(en -> en.getValue().lastSeenTick))
                .ifPresent(en -> entries.remove(en.getKey()));
    }

    // ------------------------------------------------------------------
    // 落盘：扁平 TSV，一枚敌人一行，读不懂就整份丢掉
    // ------------------------------------------------------------------

    public void save(Path file) throws IOException {
        StringBuilder sb = new StringBuilder("# mcagent enemy_context v1\n");
        sb.append("# id\tencounters\temaDealt\temaHp\tlastSeen\n");
        for (Entry e : entries.values()) {
            sb.append(e.id).append('\t')
              .append(e.encounters).append('\t')
              .append(String.format(Locale.ROOT, "%.4f", e.emaDealt)).append('\t')
              .append(String.format(Locale.ROOT, "%.4f", e.emaHp)).append('\t')
              .append(e.lastSeenTick).append('\n');
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }

    /** 恢复失败不抛，返回 0，调用方继续用空上下文跑。 */
    public int load(Path file) {
        if (!Files.exists(file)) {
            return 0;
        }
        int n = 0;
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (String line : lines) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] p = line.split("\t");
                if (p.length < 5) {
                    continue;
                }
                UUID id = UUID.fromString(p[0]);
                Entry e = new Entry(id);
                e.encounters = Integer.parseInt(p[1]);
                e.emaDealt = Double.parseDouble(p[2]);
                e.emaHp = Double.parseDouble(p[3]);
                e.lastSeenTick = Long.parseLong(p[4]);
                e.seen = true;
                entries.put(id, e);
                n++;
            }
        } catch (Exception ex) {
            entries.clear();
            return 0;
        }
        return n;
    }

    public List<Snapshot> all() {
        List<Snapshot> out = new ArrayList<>(entries.size());
        for (Entry e : entries.values()) {
            out.add(e.snapshot());
        }
        return out;
    }
}
