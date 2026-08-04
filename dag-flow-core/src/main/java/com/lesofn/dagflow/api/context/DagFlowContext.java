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

    private transient JobRunner<? extends DagFlowContext> runner;

    public <C extends DagFlowContext, T extends DagFlowCommand<C, R>, R> R getResult(Class<T> clazz) {
        return runner.getResultNow(clazz);
    }

    public <C extends DagFlowContext, T extends DagFlowCommand<C, R>, R> R getResult(String nodeName) {
        return runner.getResultNow(nodeName);
    }


}
