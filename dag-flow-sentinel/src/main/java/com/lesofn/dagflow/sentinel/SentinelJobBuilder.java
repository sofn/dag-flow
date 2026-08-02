package com.lesofn.dagflow.sentinel;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.api.context.DagFlowContext;

/**
 * Sentinel extension of {@link JobBuilder} that makes it easy to add Sentinel-protected nodes.
 *
 * @author sofn
 */
public class SentinelJobBuilder<C extends DagFlowContext> extends JobBuilder<C> {

    /**
     * Add a Sentinel-protected node to the DAG.
     *
     * @param nodeName the node name
     * @param command  the Sentinel command
     */
    public SentinelJobBuilder<C> addSentinelNode(String nodeName, SentinelCommand<C, ?> command) {
        this.node(nodeName, command);
        return this;
    }
}
