package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.error.DagFlowErrorHandler;
import com.lesofn.dagflow.error.ErrorDecision;

import java.util.concurrent.ExecutionException;

/**
 * DAG 级错误处理示例：
 * 1. 默认行为：节点异常会抛出 ExecutionException。
 * 2. onError 返回 IGNORE：不抛异常，runner 可用来查看已完成的节点结果。
 */
public class ErrorHandlingExample {

    public static class RequestContext extends DagFlowContext {
        private final boolean triggerError;

        public RequestContext(boolean triggerError) {
            this.triggerError = triggerError;
        }
    }

    public static class ValidateCommand implements AsyncCommand<RequestContext, Boolean> {
        @Override
        public Boolean run(RequestContext context) throws Exception {
            Thread.sleep(10);
            return !context.triggerError;
        }
    }

    public static class ProcessCommand implements AsyncCommand<RequestContext, String> {
        @Override
        public String run(RequestContext context) throws Exception {
            Boolean valid = context.getResult(ValidateCommand.class);
            if (!valid) {
                throw new IllegalStateException("validation failed");
            }
            return "processed";
        }
    }

    public static void main(String[] args) throws Exception {
        // 1. Default behavior: rethrow
        System.out.println("[ErrorHandling] Case 1: default (RETHROW)");
        try (JobBuilder<RequestContext> builder = new JobBuilder<RequestContext>()) {
            builder
                    .node(ValidateCommand.class)
                    .node(ProcessCommand.class).depend(ValidateCommand.class);

            try {
                builder.run(new RequestContext(true));
                System.out.println("[ErrorHandling] Unexpected success");
            } catch (ExecutionException e) {
                System.out.println("[ErrorHandling] Caught expected error: " + e.getCause().getMessage());
            }
        }

        // 2. With IGNORE handler
        System.out.println("\n[ErrorHandling] Case 2: IGNORE handler");
        try (JobBuilder<RequestContext> builder = new JobBuilder<RequestContext>()) {
            builder
                    .node(ValidateCommand.class)
                    .node(ProcessCommand.class).depend(ValidateCommand.class)
                    .onError((DagFlowErrorHandler<RequestContext>) (ctx, error) -> {
                        System.out.println("[ErrorHandling] Handler intercepted: " + error.getMessage());
                        return ErrorDecision.IGNORE;
                    });

            JobRunner<RequestContext> runner = builder.run(new RequestContext(true));
            Boolean validation = runner.tryGetResult(ValidateCommand.class).orElse(null);
            System.out.println("[ErrorHandling] Validate result still available: " + validation);
            System.out.println("[ErrorHandling] Process result: " + runner.tryGetResult(ProcessCommand.class).orElse("<failed>"));
        }
    }
}
