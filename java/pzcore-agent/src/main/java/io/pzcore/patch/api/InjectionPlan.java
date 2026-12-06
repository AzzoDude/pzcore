package io.pzcore.patch.api;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** One-pass injection plan over an already-scanned code list. */
public final class InjectionPlan {
    @FunctionalInterface
    public interface Action {
        void inject(CodeBuilder builder, CodeElement anchor);
    }

    public interface Anchor {
        int[] resolve(List<CodeElement> code);
        static Anchor last(Predicate<CodeElement> p) {
            return code -> {
                for (int i = code.size() - 1; i >= 0; i--) if (p.test(code.get(i))) return new int[] { i };
                return new int[0];
            };
        }
        static Anchor lastCall(InvokeRef ref) { return last(ref::matches); }
    }

    private record Entry(Anchor anchor, Action action) {}
    private final List<Entry> entries = new ArrayList<>();

    public InjectionPlan after(Anchor anchor, Action action) { entries.add(new Entry(anchor, action)); return this; }
    public InjectionPlan markAfterLastCall(InvokeRef ref, String phase) {
        return after(Anchor.lastCall(ref), (b, _) -> ClassfileSupport.mark(b, phase));
    }

    public CodeTransform compile(List<CodeElement> code) {
        NavigableMap<Integer, List<Action>> at = new TreeMap<>();
        for (Entry e : entries) {
            int[] idx = e.anchor.resolve(code);
            for (int i : idx) at.computeIfAbsent(i, _ -> new ArrayList<>()).add(e.action);
        }
        return new CodeTransform() {
            private int i;
            @Override
            public void accept(CodeBuilder b, CodeElement e) {
                b.with(e);
                var actions = at.get(i++);
                if (actions != null) for (Action a : actions) a.inject(b, e);
            }
        };
    }
}
