package com.lesofn.dagflow.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable graph description independent of runtime futures and user command instances. */
public record DagGraph(List<Node> nodes) {
    public DagGraph { nodes = List.copyOf(nodes); }

    public record Node(String name, String commandType, List<String> dependencies, List<String> optionalDependencies) {
        public Node {
            dependencies = List.copyOf(dependencies);
            optionalDependencies = List.copyOf(optionalDependencies);
        }
    }

    /** Stable generated IDs keep arbitrary names out of Mermaid syntax. Optional edges are dotted. */
    public String toMermaid() {
        Map<String, String> ids = new LinkedHashMap<>();
        for (int i = 0; i < nodes.size(); i++) ids.put(nodes.get(i).name(), "n" + i);
        StringBuilder graph = new StringBuilder("flowchart TD\n");
        for (Node node : nodes) graph.append("    ").append(ids.get(node.name())).append("[\"")
                .append(escape(node.name())).append("\"]\n");
        for (Node node : nodes) {
            for (String dependency : node.dependencies()) {
                graph.append("    ").append(ids.get(dependency))
                        .append(node.optionalDependencies().contains(dependency) ? " -.-> " : " --> ")
                        .append(ids.get(node.name())).append('\n');
            }
        }
        return graph.toString();
    }

    private static String escape(String name) {
        StringBuilder text = new StringBuilder();
        name.codePoints().forEach(code -> {
            if (Character.isLetterOrDigit(code) || code == ' ' || code == '_' || code == '-' || code == '.') {
                text.appendCodePoint(code);
            } else { text.append('#').append(code).append(';'); }
        });
        return text.toString();
    }
}
