package com.lesofn.dagflow;

import com.lesofn.dagflow.api.DagFlowCommand;
import com.lesofn.dagflow.api.CompletionStageCommand;
import com.lesofn.dagflow.api.NodeRef;
import com.lesofn.dagflow.api.RetryBackoff;
import com.lesofn.dagflow.model.DagGraph;
import com.lesofn.dagflow.model.DagNodeCheck;
import com.lesofn.dagflow.exception.DagFlowCycleException;
import com.lesofn.dagflow.replay.DagFlowReplaySink;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.api.function.ConsumerCommand;
import com.lesofn.dagflow.api.function.FunctionCommand;
import com.lesofn.dagflow.context.ContextPropagator;
import com.lesofn.dagflow.error.DagFlowErrorHandler;
import com.lesofn.dagflow.exception.DagFlowBuildException;
import com.lesofn.dagflow.executor.DagFlowDefaultExecutor;
import com.lesofn.dagflow.executor.DagFlowExecutor;
import com.lesofn.dagflow.listener.DagFlowListener;
import com.lesofn.dagflow.model.DagNode;
import com.lesofn.dagflow.model.DagNodeFactory;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * @author sofn
 * @version 1.0 Created at: 2020-10-29 15:42
 */
public class JobBuilder<C extends DagFlowContext> implements AutoCloseable {

    protected final DagNodeFactory<C> nodeFactory = new DagNodeFactory<>();

    protected DagNode<C, ?> currentNode;

    private final java.util.Set<JobRunner<C>> activeRunners = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 全局执行器覆盖，用于虚拟线程等场景
     */
    protected Executor executorOverride;

    /**
     * 当前 DAG 的共享执行器，默认每个 Builder 拥有独立实例
     */
    protected DagFlowExecutor dagFlowExecutor = DagFlowExecutor.defaultExecutor();

    /** False when the executor came from the caller, who may share it and must close it. */
    private boolean ownsExecutor = true;

    /**
     * DAG / 节点超时，0 表示不设置超时
     */
    protected long timeoutMillis = 0;

    /**
     * Whether replay recording is enabled
     */
    protected boolean replayEnabled;
    private DagFlowReplaySink replaySink;

    /**
     * DAG-level timeout for the entire execution
     */
    protected Duration dagTimeout;
    protected boolean failFast;

    /**
     * Optional DAG-level error handler.
     */
    protected DagFlowErrorHandler<C> errorHandler;

    /** Propagates caller thread context (e.g. MDC) into node execution threads. */
    protected ContextPropagator contextPropagator;

    /** Listeners notified of node start, retry, fallback and end events. */
    private final java.util.List<DagFlowListener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    // ======================== Class-based node registration ========================

    /**
     * Register a node by command class with auto-generated name (className#0, #1, …).
     */
    public JobBuilder<C> node(Class<? extends DagFlowCommand<C, ?>> commandClass) {
        currentNode = nodeFactory.createByClassAutoName(commandClass);
        //解析类中定义的依赖
        currentNode.addDepends(nodeFactory.parseDepends(currentNode.getInstance()));
        return this;
    }

    /**
     * Register a node by command class with explicit name.
     */
    public JobBuilder<C> node(String nodeName, Class<? extends DagFlowCommand<C, ?>> commandClass) {
        currentNode = nodeFactory.createByClass(nodeName, commandClass);
        //解析类中定义的依赖
        currentNode.addDepends(nodeFactory.parseDepends(currentNode.getInstance()));
        return this;
    }

    // ======================== Instance-based node registration ========================

    /**
     * Register a node by command instance with explicit name.
     */
    public JobBuilder<C> node(String nodeName, DagFlowCommand<C, ?> command) {
        currentNode = nodeFactory.createByInstance(nodeName, command);
        //解析类中定义的依赖
        currentNode.addDepends(nodeFactory.parseDepends(currentNode.getInstance()));
        return this;
    }

    // ======================== Function-based node registration ========================

    /**
     * Register a Function node with auto-generated name (node#0, node#1, …).
     */
    public JobBuilder<C> node(Function<C, ?> function) {
        return this.node(function, (Executor) null);
    }

    /**
     * Register a Function node with auto-generated name and custom executor.
     */
    public JobBuilder<C> node(Function<C, ?> function, Executor executor) {
        String nodeName = nodeFactory.generateFuncNodeName();
        return this.node(nodeName, function, executor);
    }

    /**
     * Register a Function node with explicit name.
     */
    public JobBuilder<C> node(String nodeName, Function<C, ?> function) {
        return this.node(nodeName, function, null);
    }

    /**
     * Register a Function node with explicit name and custom executor.
     */
    public JobBuilder<C> node(String nodeName, Function<C, ?> function, Executor executor) {
        FunctionCommand<C, ?> command = new FunctionCommand<>(function, executor);
        currentNode = nodeFactory.createByNameFunction(nodeName, command);
        currentNode.addDepends(nodeFactory.parseDepends(currentNode.getInstance()));
        return this;
    }

    // ======================== Consumer-based node registration ========================

    /**
     * Register a Consumer node with auto-generated name (node#0, node#1, …).
     */
    public JobBuilder<C> node(Consumer<C> consumer) {
        return this.node(consumer, (Executor) null);
    }

    /**
     * Register a Consumer node with auto-generated name and custom executor.
     */
    public JobBuilder<C> node(Consumer<C> consumer, Executor executor) {
        String nodeName = nodeFactory.generateFuncNodeName();
        return this.node(nodeName, consumer, executor);
    }

    /**
     * Register a Consumer node with explicit name.
     */
    public JobBuilder<C> node(String nodeName, Consumer<C> consumer) {
        return this.node(nodeName, consumer, null);
    }

    /**
     * Register a Consumer node with explicit name and custom executor.
     */
    public JobBuilder<C> node(String nodeName, Consumer<C> consumer, Executor executor) {
        ConsumerCommand<C, ?> command = new ConsumerCommand<>(consumer, executor);
        currentNode = nodeFactory.createByNameConsumer(nodeName, command);
        currentNode.addDepends(nodeFactory.parseDepends(currentNode.getInstance()));
        return this;
    }

    /** Register a typed command and validate its served result against the reference type. */
    public <R> JobBuilder<C> node(NodeRef<R> reference, DagFlowCommand<C, R> command) {
        node(reference.name(), command);
        currentNode.setResultType(reference.type());
        return this;
    }

    /** Typed function registration; incompatible function results fail at compile time. */
    public <R> JobBuilder<C> node(NodeRef<R> reference, Function<C, R> function) {
        node(reference.name(), function);
        currentNode.setResultType(reference.type());
        return this;
    }

    /** Invoke a nonblocking client and make its completed value available to dependent nodes. */
    public <R> JobBuilder<C> stageNode(String name, Function<C, ? extends java.util.concurrent.CompletionStage<R>> function) {
        java.util.Objects.requireNonNull(function, "function");
        return node(name, new CompletionStageCommand<C, R>() {
            @Override public java.util.concurrent.CompletionStage<R> runAsync(C context) { return function.apply(context); }
        });
    }

    public <R> JobBuilder<C> stageNode(NodeRef<R> reference, Function<C, ? extends java.util.concurrent.CompletionStage<R>> function) {
        stageNode(reference.name(), function);
        currentNode.setResultType(reference.type());
        return this;
    }

    // ======================== Dependency declaration ========================

    @SafeVarargs
    public final JobBuilder<C> depend(Class<? extends DagFlowCommand<C, ?>>... depends) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        //解析Builder中定义的依赖
        this.currentNode.addDepends(Arrays.stream(depends).map(nodeFactory::findOrCreateByClass).collect(Collectors.toList()));
        return this;
    }

    public JobBuilder<C> depend(NodeRef<?>... references) {
        verifyReferences(references);
        return depend(Arrays.stream(references).map(NodeRef::name).toArray(String[]::new));
    }

    public JobBuilder<C> dependOptional(NodeRef<?>... references) {
        verifyReferences(references);
        return dependOptional(Arrays.stream(references).map(NodeRef::name).toArray(String[]::new));
    }

    private void verifyReferences(NodeRef<?>[] references) {
        for (NodeRef<?> reference : references) {
            DagNode<C, ?> node = nodeFactory.getByNodeName(reference.name());
            if (node.getResultType() != reference.type()) throw new DagFlowBuildException("Mismatched typed reference: " + reference.name());
        }
    }

    public JobBuilder<C> depend(String... depends) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        //解析Builder中定义的依赖
        this.currentNode.addDepends(Arrays.stream(depends).map(nodeFactory::getByNodeName).collect(Collectors.toList()));
        return this;
    }

    /**
     * Declare optional dependencies by node name. The current node waits for them to finish,
     * but still executes if they fail, time out or are cancelled. Inside the node (and in result
     * lookups via {@link JobRunner#getResult(String)}), a failed optional dependency's result is null.
     * Upstream nodes that succeeded (or succeeded via their own fallback) provide their normal result.
     * Optional edges participate in cycle detection and execution ordering.
     */
    public JobBuilder<C> dependOptional(String... depends) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        for (String depName : depends) {
            DagNode<C, ?> depNode = nodeFactory.getByNodeName(depName);
            this.currentNode.addOptionalDepend(depNode);
        }
        return this;
    }

    /** Declare optional dependencies by command class (auto-creating unregistered classes like depend(Class...)). */
    public JobBuilder<C> dependOptional(Class<? extends DagFlowCommand<C, ?>>... depends) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        for (Class<? extends DagFlowCommand<C, ?>> depClass : depends) {
            DagNode<C, ?> depNode = nodeFactory.findOrCreateByClass(depClass);
            this.currentNode.addOptionalDepend(depNode);
        }
        return this;
    }

    /** Bind bean dependencies to a specific context when multiple contexts coexist. */
    public JobBuilder<C> springContext(Object context) {
        nodeFactory.setSpringContext(java.util.Objects.requireNonNull(context));
        return this;
    }

    public JobBuilder<C> dependSpringBean(String... depends) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        //解析Builder中定义的依赖
        this.currentNode.addDepends(Arrays.stream(depends).map(nodeFactory::createBySpringBean).collect(Collectors.toList()));
        return this;
    }

    // ======================== Conditional dependency ========================

    /**
     * Add a conditional dependency. The current node depends on the specified dependency class,
     * and will only execute if the condition evaluates to true after the dependency completes.
     *
     * @param depend    the dependency class
     * @param condition the condition predicate evaluated against the context
     */
    public JobBuilder<C> dependIf(Class<? extends DagFlowCommand<C, ?>> depend, Predicate<C> condition) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        this.currentNode.addDepend(nodeFactory.findOrCreateByClass(depend));
        this.currentNode.setCondition(this.currentNode.getCondition() == null ? condition : this.currentNode.getCondition().and(condition));
        return this;
    }

    /**
     * Add a conditional dependency with negated condition. The current node depends on the specified
     * dependency class, and will only execute if the condition evaluates to false.
     *
     * @param depend    the dependency class
     * @param condition the condition predicate (will be negated)
     */
    public JobBuilder<C> dependIfNot(Class<? extends DagFlowCommand<C, ?>> depend, Predicate<C> condition) {
        return dependIf(depend, condition.negate());
    }

    /**
     * Add a conditional dependency whose predicate can inspect the dependency's actual return value.
     * The current node depends on the specified dependency class and will only execute if the
     * {@code condition} evaluates to true after the dependency completes successfully.
     *
     * @param depend    the dependency class
     * @param condition the condition predicate receiving context and the dependency result
     * @param <D>       the dependency command type
     * @param <R>       the dependency result type
     */
    @SuppressWarnings("unchecked")
    public <D extends DagFlowCommand<C, R>, R> JobBuilder<C> dependIf(Class<D> depend, BiPredicate<C, R> condition) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        this.currentNode.addDepend(nodeFactory.findOrCreateByClass(depend));
        Predicate<C> predicate = context -> {
            R result = (R) context.getResult(depend);
            return condition.test(context, result);
        };
        this.currentNode.setCondition(this.currentNode.getCondition() == null ? predicate : this.currentNode.getCondition().and(predicate));
        return this;
    }

    /**
     * Add a conditional dependency with a result-aware negated predicate.
     *
     * @param depend    the dependency class
     * @param condition the condition predicate (will be negated)
     * @param <D>       the dependency command type
     * @param <R>       the dependency result type
     */
    public <D extends DagFlowCommand<C, R>, R> JobBuilder<C> dependIfNot(Class<D> depend, BiPredicate<C, R> condition) {
        return dependIf(depend, condition.negate());
    }

    // ======================== Node-level configuration ========================

    /**
     * Set timeout for the current node. Overrides the command's timeout() declaration.
     *
     * @param timeout timeout duration
     */
    public JobBuilder<C> timeout(Duration timeout) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        this.currentNode.setTimeout(timeout);
        return this;
    }

    /**
     * Set per-attempt timeout for the current node. Each attempt (initial or retry) that exceeds
     * this duration fails with {@link java.util.concurrent.TimeoutException}, its running thread is
     * interrupted, and the configured retry/fallback policy is applied. Independent from the
     * overall node {@link #timeout(Duration)} budget. Builder value overrides command's attemptTimeout().
     *
     * @param timeout per-attempt timeout, must be positive
     */
    public JobBuilder<C> attemptTimeout(Duration timeout) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("attemptTimeout must be positive");
        }
        this.currentNode.setAttemptTimeout(timeout);
        return this;
    }

    /**
     * Set retry policy for the current node.
     *
     * @param maxRetries maximum number of retries (must be > 0)
     * @param delay      delay between retries
     */
    public JobBuilder<C> retry(int maxRetries, Duration delay) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        if (maxRetries < 0 || delay == null || delay.isNegative()) throw new IllegalArgumentException("Invalid retry policy");
        this.currentNode.setMaxRetries(maxRetries);
        this.currentNode.setRetryDelay(delay);
        this.currentNode.setRetryBackoff(null);
        return this;
    }

    /** Retry only selected failures, with optional exponential backoff. */
    public JobBuilder<C> retry(int maxRetries, Duration delay, Predicate<Throwable> retryWhen, boolean exponentialBackoff) {
        retry(maxRetries, delay);
        this.currentNode.setRetryWhen(java.util.Objects.requireNonNull(retryWhen));
        this.currentNode.setExponentialBackoff(exponentialBackoff);
        return this;
    }

    /** Bounded, optionally jittered retry policy. */
    public JobBuilder<C> retry(int count, RetryBackoff backoff) {
        return retry(count, backoff, failure -> true);
    }

    public JobBuilder<C> retry(int count, RetryBackoff backoff, Predicate<Throwable> predicate) {
        java.util.Objects.requireNonNull(backoff, "backoff");
        retry(count, backoff.initialDelay(), predicate, false);
        currentNode.setRetryBackoff(backoff);
        return this;
    }

    /**
     * Limit the number of concurrent in-flight items for the current BatchCommand node.
     * Prevents large batches on virtual threads or unbounded pools from overwhelming downstream services.
     *
     * @param maxConcurrency maximum concurrent items, must be >= 1
     */
    public JobBuilder<C> maxConcurrency(int maxConcurrency) {
        if (this.currentNode == null) {
            throw new DagFlowBuildException("please add node");
        }
        if (maxConcurrency < 1) {
            throw new IllegalArgumentException("maxConcurrency must be >= 1");
        }
        this.currentNode.setMaxConcurrency(maxConcurrency);
        return this;
    }

    /** Stop remaining nodes as soon as any node fails; default is to wait for all nodes. */
    public JobBuilder<C> failFast(boolean enabled) {
        this.failFast = enabled;
        return this;
    }

    // ======================== Configuration ========================

    /**
     * 配置当前 DAG 使用的共享执行器
     */
    public JobBuilder<C> executor(DagFlowExecutor executor) {
        if (this.dagFlowExecutor != executor) {
            close();
            ownsExecutor = false;
        }
        this.dagFlowExecutor = executor;
        return this;
    }

    /**
     * 设置 DAG 与节点的超时时间
     */
    public JobBuilder<C> timeout(long timeout, TimeUnit unit) {
        this.timeoutMillis = unit.toMillis(timeout);
        return this;
    }

    /**
     * 启用虚拟线程执行器 (Java 21+)，所有非 SyncCommand 节点将在虚拟线程上执行
     */
    public JobBuilder<C> useVirtualThreads() {
        close();
        ownsExecutor = true;
        this.dagFlowExecutor = DagFlowExecutor.virtualThreads();
        return this;
    }

    /** Enable recording and automatically store completed runs, including failed and cancelled runs. */
    public JobBuilder<C> replaySink(DagFlowReplaySink sink) {
        this.replaySink = java.util.Objects.requireNonNull(sink, "sink");
        return enableReplay();
    }

    /** Enable replay recording; inspect {@code runner.getReplayRecord()} after execution. */
    public JobBuilder<C> enableReplay() {
        this.replayEnabled = true;
        return this;
    }

    /**
     * Set DAG-level timeout. The entire DAG execution must complete within this duration.
     *
     * @param timeout timeout duration for the whole DAG execution
     */
    public JobBuilder<C> dagTimeout(Duration timeout) {
        this.dagTimeout = timeout;
        return this;
    }

    /** Register a listener for node start, retry, fallback and end events. */
    public JobBuilder<C> listener(DagFlowListener listener) {
        this.listeners.add(java.util.Objects.requireNonNull(listener, "listener"));
        return this;
    }

    /** Register several listeners at once. */
    public JobBuilder<C> listeners(Collection<? extends DagFlowListener> listeners) {
        for (DagFlowListener listener : listeners) {
            listener(listener);
        }
        return this;
    }

    /** Capture caller context once per run and restore each worker after user work. */
    public JobBuilder<C> contextPropagator(ContextPropagator contextPropagator) {
        this.contextPropagator = java.util.Objects.requireNonNull(contextPropagator, "contextPropagator");
        return this;
    }

    /** Handle the DAG root failure; IGNORE serves partial results. */
    public JobBuilder<C> onError(DagFlowErrorHandler<C> errorHandler) {
        this.errorHandler = errorHandler;
        return this;
    }

    /** Validate definitions without starting user commands or creating executor threads. */
    public JobBuilder<C> validate() {
        Collection<DagNode<C, ?>> nodes = nodeFactory.getNodes();
        java.util.Set<DagNode<C, ?>> registered = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        registered.addAll(nodes);
        for (DagNode<C, ?> node : nodes) {
            if (node.getName() == null || node.getName().isBlank() || node.getInstance() == null) {
                throw new DagFlowBuildException("Node needs a name and command");
            }
            for (DagNode<C, ?> dependency : node.getDepends()) {
                if (!registered.contains(dependency)) throw new DagFlowBuildException("Unregistered dependency for " + node.getName());
            }
            if (node.getMaxConcurrency() > 0 && !(node.getInstance() instanceof com.lesofn.dagflow.api.BatchCommand)) {
                throw new DagFlowBuildException("maxConcurrency requires a BatchCommand: " + node.getName());
            }
            validateTimeout(node.getTimeout() != null ? node.getTimeout() : node.getInstance().timeout());
            validateTimeout(node.getAttemptTimeout() != null ? node.getAttemptTimeout() : node.getInstance().attemptTimeout());
        }
        validateTimeout(dagTimeout);
        if (DagNodeCheck.hasCycle(nodes)) throw new DagFlowCycleException("Cycle detected in DAG nodes");
        return this;
    }

    private static void validateTimeout(Duration timeout) {
        if (timeout != null && (timeout.isZero() || timeout.isNegative())) throw new IllegalArgumentException("Timeout must be positive");
    }

    public DagGraph describe() {
        validate();
        return new DagGraph(nodeFactory.getNodes().stream().map(node -> new DagGraph.Node(node.getName(), node.getCommandType(),
                node.getDepends().stream().map(DagNode::getName).toList(),
                node.getDepends().stream().filter(node::isOptionalDepend).map(DagNode::getName).toList())).toList());
    }

    public String toMermaid() { return describe().toMermaid(); }

    public JobRunner<C> run(C context) throws ExecutionException, InterruptedException {
        validate();
        JobRunner<C> runner = new JobRunner<>();
        runner.setErrorHandler(this.errorHandler);
        runner.setFailFast(this.failFast);
        runner.setContextPropagator(this.contextPropagator);
        runner.setListeners(this.listeners);
        runner.setReplaySink(this.replaySink);
        DagFlowExecutor executor = this.dagFlowExecutor;
        Duration effectiveDagTimeout = this.dagTimeout;
        if (effectiveDagTimeout == null && this.timeoutMillis > 0) {
            effectiveDagTimeout = Duration.ofMillis(this.timeoutMillis);
        }
        boolean inheritedDeadline = executor != null && executor.checkNestedRun(effectiveDagTimeout != null);
        boolean deadlineBounded = effectiveDagTimeout != null || inheritedDeadline;
        // 创建运行时快照：每次 run 使用独立的 DagNode 实例，避免多线程复用 builder 时共享 future/started 状态
        Collection<DagNode<C, ?>> snapshot = nodeFactory.snapshotNodes();
        snapshot.forEach(node -> {
            node.init();
            node.setDagFlowExecutor(executor);
            node.setExecutorOverride(executorOverride);
            node.setDagTimeoutBounded(deadlineBounded);
        });
        Runnable cancelOnClose = runner::cancel;
        activeRunners.add(runner);
        try {
            if (executor != null) executor.addCloseAction(cancelOnClose);
            return runner.run(context, snapshot, this.replayEnabled, effectiveDagTimeout);
        } catch (java.util.concurrent.RejectedExecutionException failure) {
            throw new ExecutionException(failure);
        } finally {
            activeRunners.remove(runner);
            if (executor != null) executor.removeCloseAction(cancelOnClose);
        }
    }

    /**
     * 关闭当前 Builder 拥有的执行器。用户通过 {@link #executor(DagFlowExecutor)} 传入的执行器
     * 可能被多个 Builder 共享，由传入方负责关闭；此处只取消本 Builder 正在进行的执行。
     */
    @Override
    public void close() {
        if (ownsExecutor && dagFlowExecutor != null) {
            // Without active runs only abandoned work can remain, so there is nothing to wait for.
            dagFlowExecutor.close(activeRunners.isEmpty() ? 0 : 5, TimeUnit.SECONDS);
        }
        activeRunners.forEach(JobRunner::cancel);
    }

}
