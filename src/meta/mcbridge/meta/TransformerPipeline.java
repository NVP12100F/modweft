package mcbridge.meta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Ordered, explicit class-transformer pipeline.  AW/AT run before adapter
 * patches and Mixin; a failing stage is reported instead of silently skipped.
 */
public final class TransformerPipeline {
    public interface Stage {
        byte[] transform(String className, byte[] bytes) throws Exception;
    }

    public record Entry(String name, int priority, boolean reentrant, Stage stage) { }

    private final List<Entry> entries = new ArrayList<>();

    public synchronized void add(String name, int priority, boolean reentrant, Stage stage) {
        entries.add(new Entry(name, priority, reentrant, stage));
        entries.sort(Comparator.comparingInt(Entry::priority));
    }

    public synchronized List<String> names() {
        return entries.stream().map(Entry::name).toList();
    }

    public byte[] transform(String className, byte[] bytes) throws Exception {
        List<Entry> snapshot;
        synchronized (this) {
            snapshot = List.copyOf(entries);
        }
        byte[] current = bytes;
        for (Entry entry : snapshot) {
            try {
                byte[] next = entry.stage().transform(className, current);
                if (next != null) current = next;
            } catch (Exception e) {
                throw new IllegalStateException("pipeline stage " + entry.name()
                        + " failed on " + className, e);
            }
        }
        return current;
    }
}
