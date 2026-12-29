package com.lesofn.dagflow;

import com.lesofn.dagflow.api.DagFlowCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.api.function.ConsumerCommand;
import com.lesofn.dagflow.api.function.FunctionCommand;
import com.lesofn.dagflow.exception.DagFlowBuildException;
import com.lesofn.dagflow.exception.DagFlowCycleException;
import com.lesofn.dagflow.model.DagNode;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 动态 DAG 构建器。
 * <p>
 * 与 {@link JobBuilder} 的区别：
 * <ul>
 *   <li>每次 addNode 必须同时传入依赖，不需要在一个地方集中维护</li>
 *   <li>添加时校验已有名称依赖和自环；运行前校验完整 DAG</li>
 *   <li>天然支持实例对象和 lambda，无需为每个节点创建 Class</li>
 * </ul>
 * <p>
 * 用法示例：
 * <pre>{@code
 * DynamicDag<MyContext> dag = new DynamicDag<>();
 * dag.addNode("a", ctx -> "resultA");
 * dag.addNode("b", ctx -> "resultB", "a");
 * dag.addNode("c", myCommand, "a", "b");
 * dag.run(context);
 * }</pre>
 *
 * @author sofn
 */
public class DynamicDag<C extends DagFlowContext> extends JobBuilder<C> {



    /**
     * 添加命令实例节点，同时指定依赖
     *
     * @param name    节点名称（唯一）
     * @param command 命令实例
     * @param depends 依赖的节点名称（必须已注册）
     * @return this
     * @throws DagFlowBuildException 节点名重复或依赖不存在
     * @throws DagFlowCycleException 添加后检测到环
     */
    public DynamicDag<C> addNode(String name, DagFlowCommand<C, ?> command, String... depends) {
        checkNodeNotExists(name);
        DagNode<C, ?> node = nodeFactory.createByInstance(name, command);
        addDependsAndCheckCycle(node, depends);
        return this;
    }

    /**
     * 添加 Class 节点（通过无参构造反射创建实例），同时指定依赖
     *
     * @param commandClass 命令类
     * @param depends      依赖的节点名称（必须已注册）
     * @return this
     */
    public DynamicDag<C> addNode(Class<? extends DagFlowCommand<C, ?>> commandClass, String... depends) {
        DagNode<C, ?> node = nodeFactory.createByClassAutoName(commandClass);
        addDependsAndCheckCycle(node, depends);
        return this;
    }

    /**
     * 添加 Function lambda 节点，同时指定依赖
     *
     * @param name     节点名称
     * @param function 函数
     * @param depends  依赖的节点名称
     * @return this
     */
    public DynamicDag<C> funcNode(String name, Function<C, ?> function, String... depends) {
        return funcNode(name, function, null, depends);
    }

    /**
     * 添加 Function lambda 节点（自定义执行器），同时指定依赖
     */
    public DynamicDag<C> funcNode(String name, Function<C, ?> function, Executor executor, String... depends) {
        checkNodeNotExists(name);
        FunctionCommand<C, ?> command = new FunctionCommand<>(function, executor);
        DagNode<C, ?> node = nodeFactory.createByNameFunction(name, command);
        addDependsAndCheckCycle(node, depends);
        return this;
    }

    /**
     * 添加 Consumer lambda 节点，同时指定依赖
     *
     * @param name     节点名称
     * @param consumer 消费者
     * @param depends  依赖的节点名称
     * @return this
     */
    public DynamicDag<C> consumerNode(String name, Consumer<C> consumer, String... depends) {
        return consumerNode(name, consumer, null, depends);
    }

    /**
     * 添加 Consumer lambda 节点（自定义执行器），同时指定依赖
     */
    public DynamicDag<C> consumerNode(String name, Consumer<C> consumer, Executor executor, String... depends) {
        checkNodeNotExists(name);
        ConsumerCommand<C, ?> command = new ConsumerCommand<>(consumer, executor);
        DagNode<C, ?> node = nodeFactory.createByNameConsumer(name, command);
        addDependsAndCheckCycle(node, depends);
        return this;
    }

    /**
     * 启用虚拟线程执行器 (Java 21+)
     */
    public DynamicDag<C> useVirtualThreads() {
        super.useVirtualThreads();
        return this;
    }

    @Override public DynamicDag<C> enableReplay() { super.enableReplay(); return this; }
    @Override public DynamicDag<C> dagTimeout(java.time.Duration timeout) { super.dagTimeout(timeout); return this; }
    @Override public DynamicDag<C> timeout(java.time.Duration timeout) { super.timeout(timeout); return this; }
    @Override public DynamicDag<C> retry(int count, java.time.Duration delay) { super.retry(count, delay); return this; }
    @Override public DynamicDag<C> retry(int count, java.time.Duration delay, java.util.function.Predicate<Throwable> predicate, boolean backoff) {
        super.retry(count, delay, predicate, backoff); return this;
    }
    @Override public DynamicDag<C> onError(com.lesofn.dagflow.error.DagFlowErrorHandler<C> handler) { super.onError(handler); return this; }
    @Override public DynamicDag<C> failFast(boolean enabled) { super.failFast(enabled); return this; }

    /**
     * 获取已注册节点数
     */
    public int size() {
        return nodeFactory.getNodes().size();
    }

    /**
     * 执行 DAG
     */
    public JobRunner<C> run(C context) throws ExecutionException, InterruptedException {
        return super.run(context);
    }

    /**
     * 检查节点名不存在
     */
    private void checkNodeNotExists(String name) {
        try {
            nodeFactory.getByNodeName(name);
            throw new DagFlowBuildException("node already exists: " + name);
        } catch (DagFlowBuildException e) {
            if (e.getMessage().startsWith("node already exists")) {
                throw e;
            }
            // getByNodeName throws "cannot ref unbind node" when node doesn't exist — this is expected
        }
    }

    /**
     * 添加依赖并校验自环。完整 DAG 的环由共享 Runner 校验。
     */
    @SuppressWarnings("unchecked")
    private void addDependsAndCheckCycle(DagNode<C, ?> node, String[] depends) {
        node.addDepends(nodeFactory.parseDepends(node.getInstance()));
        if (depends != null && depends.length > 0) {
            List<DagNode<C, ?>> depNodes = Arrays.stream(depends)
                    .map(depName -> {
                        try {
                            return (DagNode<C, ?>) nodeFactory.getByNodeName(depName);
                        } catch (DagFlowBuildException e) {
                            // 回滚：移除刚添加的节点
                            removeNode(node.getName());
                            throw new DagFlowBuildException("dependency not found: " + depName + " (required by node: " + node.getName() + ")");
                        }
                    })
                    .collect(Collectors.toList());
            node.addDepends(depNodes);
        }

        currentNode = node;

        // Named dependencies already exist, so an added edge can only form a self-cycle.
        // The shared runner validates the complete graph, including command-declared dependencies.
        if (node.getDepends().contains(node)) {
            removeNode(node.getName());
            currentNode = null;
            throw new DagFlowCycleException("self-cycle at node: " + node.getName());
        }
    }

    /**
     * 从 nodeFactory 中移除节点（回滚用）
     */
    private void removeNode(String name) {
        nodeFactory.removeNode(name);
    }

    /**
     * 关闭当前 DynamicDag 拥有的执行器覆盖（例如通过 {@link #useVirtualThreads()} 创建的虚拟线程池）。
     */
    @Override
    public void close() {
        super.close();
    }
}
