package com.lesofn.dagflow.examples;

/**
 * dag-flow 能力展示入口：依次运行所有示例。
 */
public class DagFlowExamplesApplication {

    public static void main(String[] args) throws Exception {
        System.out.println("\n========== dag-flow Examples Start ==========\n");

        EcommercePricingExample.main(args);
        System.out.println();

        ApiOrchestrationExample.main(args);
        System.out.println();

        BatchProcessingExample.main(args);
        System.out.println();

        ResilienceExample.main(args);
        System.out.println();

        VirtualThreadBenchmarkExample.main(args);
        System.out.println();

        SpringBeanExample.main(args);
        System.out.println();

        SerializationExample.main(args);
        System.out.println();

        ErrorHandlingExample.main(args);
        System.out.println();

        ResultConditionExample.main(args);
        System.out.println();

        ConcurrentBuilderExample.main(args);
        AiOrchestrationExample.main(args);
        System.out.println();

        RoadmapP0Example.main(args);

        System.out.println("\n========== dag-flow Examples Done ==========\n");
    }
}
