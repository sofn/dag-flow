package com.lesofn.dagflow.springcloud.circuitbreaker;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.api.context.DagFlowContext;

/**
 * Spring Cloud Circuit Breaker extension of {@link JobBuilder}.
 *
 * @author sofn
 */
public class SpringCloudCircuitBreakerJobBuilder<C extends DagFlowContext> extends JobBuilder<C> {

    /**
     * Add a Spring Cloud Circuit Breaker-protected node to the DAG.
     *
     * @param nodeName the node name
     * @param command  the circuit breaker command
     */
    public SpringCloudCircuitBreakerJobBuilder<C> addCircuitBreakerNode(String nodeName, SpringCloudCircuitBreakerCommand<C, ?> command) {
        this.node(nodeName, command);
        return this;
    }
}
