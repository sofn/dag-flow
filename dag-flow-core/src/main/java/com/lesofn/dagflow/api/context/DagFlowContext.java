package com.lesofn.dagflow.api.context;

import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.DagFlowCommand;
import lombok.Setter;

import java.io.Serializable;

/**
 * @author sofn
 * @version 1.0 Created at: 2020-11-06 20:20
 */
@Setter
public abstract class DagFlowContext implements Serializable {

    private static final long serialVersionUID = 1L;

    private transient volatile JobRunner<? extends DagFlowContext> runner;

    /** Cancel the execution associated with this context, if it has started. */
    public void cancel() {
        JobRunner<?> active = runner;
        if (active != null) active.cancel();
    }

    public com.lesofn.dagflow.replay.DagFlowReplay getReplayRecord() {
        return runner == null ? null : runner.getReplayRecord();
    }

    public <C extends DagFlowContext, T extends DagFlowCommand<C, R>, R> R getResult(Class<T> clazz) {
        return runner.getResultNow(clazz);
    }

    public <R> R getResult(com.lesofn.dagflow.api.NodeRef<R> reference) { return runner.getResultNow(reference); }

    public <C extends DagFlowContext, T extends DagFlowCommand<C, R>, R> R getResult(String nodeName) {
        return runner.getResultNow(nodeName);
    }


}
