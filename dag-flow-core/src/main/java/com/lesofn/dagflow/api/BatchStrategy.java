package com.lesofn.dagflow.api;

/**
 * 批量命令执行策略
 * <p>
 * - {@link #ALL}: 全部成功才算成功（默认），任一子项失败则整个节点失败
 * - {@link #atLeast(int)}: 至少 N 个子项成功后立即返回成功子项并取消剩余任务
 * - {@link #ANY}: 至少 1 个子项成功后立即返回（等价于 atLeast(1)）
 * - {@link #PARTIAL}: 等待所有子项结束，返回所有成功子项的结果（忽略失败子项）；
 *   若非空批次没有任何子项成功则视为失败（可使用节点 fallback 降级）
 *
 * @author sofn
 */
public final class BatchStrategy {

    /**
     * 全部成功才成功（默认策略）
     */
    public static final BatchStrategy ALL = new BatchStrategy(0, false);

    /**
     * 至少 1 个执行成功
     */
    public static final BatchStrategy ANY = new BatchStrategy(1, false);

    /**
     * 允许部分成功：等待所有子项完成，返回成功子项组成的 Map（至少 1 个成功，非空批次）。
     */
    public static final BatchStrategy PARTIAL = new BatchStrategy(0, true);

    /**
     * 所需最少成功数，0 表示全部（或 PARTIAL 模式）
     */
    private final int requiredCount;
    private final boolean partial;

    private BatchStrategy(int requiredCount, boolean partial) {
        this.requiredCount = requiredCount;
        this.partial = partial;
    }

    /**
     * 至少 N 个执行成功
     *
     * @param n 最少成功数，必须 >= 1
     * @return BatchStrategy
     */
    public static BatchStrategy atLeast(int n) {
        if (n < 1) {
            throw new IllegalArgumentException("requiredCount must be >= 1, got: " + n);
        }
        if (n == 1) {
            return ANY;
        }
        return new BatchStrategy(n, false);
    }

    /**
     * 是否要求全部成功完成
     */
    public boolean isAll() {
        return requiredCount == 0 && !partial;
    }

    /**
     * 是否允许部分成功（等待全部子项结束，收集成功结果）
     */
    public boolean isPartial() {
        return partial;
    }

    public int getRequiredCount() {
        return requiredCount;
    }
}
