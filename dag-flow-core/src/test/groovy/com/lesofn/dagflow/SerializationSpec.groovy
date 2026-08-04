package com.lesofn.dagflow

import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.replay.DagFlowReplay
import com.lesofn.dagflow.replay.NodeReplayRecord
import spock.lang.Specification

import java.time.Instant

/**
 * Serialization regression tests for core immutable data objects.
 */
class SerializationSpec extends Specification {

    static class SampleContext extends DagFlowContext {
        String name
        int count
    }

    def "DagFlowContext subclass is serializable"() {
        given:
        def ctx = new SampleContext(name: "test", count: 42)

        when:
        def bytes = serialize(ctx)
        def restored = deserialize(bytes) as SampleContext

        then:
        restored.name == "test"
        restored.count == 42
    }

    def "DagFlowReplay is serializable"() {
        given:
        def now = Instant.now()
        def record = new NodeReplayRecord(
                "<node>",
                "AsyncCommand",
                "pool-1",
                ["dep1", "dep2"],
                0L, 50L, 0L, 50L,
                true,
                null
        )
        def replay = new DagFlowReplay(
                "replay-1",
                now,
                now.plusMillis(100),
                100L,
                1,
                true,
                [record]
        )

        when:
        def bytes = serialize(replay)
        def restored = deserialize(bytes) as DagFlowReplay

        then:
        restored.id == "replay-1"
        restored.totalDurationMs == 100L
        restored.nodeCount == 1
        restored.success
        restored.nodeRecords.size() == 1
        restored.nodeRecords[0].nodeName == "<node>"
        restored.nodeRecords[0].dependencies == ["dep1", "dep2"]
    }

    private static byte[] serialize(Object obj) {
        def baos = new ByteArrayOutputStream()
        def oos = new ObjectOutputStream(baos)
        oos.writeObject(obj)
        oos.close()
        return baos.toByteArray()
    }

    private static Object deserialize(byte[] bytes) {
        def bais = new ByteArrayInputStream(bytes)
        def ois = new ObjectInputStream(bais)
        return ois.readObject()
    }
}
