package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.typing.TypePiece;
import com.codedev.antro.compiler.middle.analysis.ControlFlowGraph;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.MirType;
import com.codedev.antro.compiler.middle.mir.Terminator;
import com.codedev.antro.compiler.middle.mir.TypeLayout;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Puts arrays, structs, enum items and objects on the stack when their size is
 * known while compiling and they never leave their function.
 *
 * @INFO: All of them lie next to one another in one place: an array of structs
 * is the array, its elements and the structs in a row. They look the same as in
 * an arena, so every function works on them. Their count says that nobody 
 * frees them; the function lets go of what they hold when it ends.
 *
 * @INFO: To find out what leaves, all values that can refer to the same thing 
 * are put in one group: what is stored in a variable goes with the variable, 
 * and what is stored in an array goes with the array. One value of the group 
 * that leaves keeps the whole group off the stack. That is a rough answer, but
 * always a safe one.
 *
 * What stays in an arena:
 *   - an array that can grow; one with a limit, such as `.int[=8]`, cannot
 *   - what is made inside a loop and used after that turn of the loop, because 
 *     the next turn uses the same place again
 *   - what is made in a function that calls itself, because nobody knows how 
 *     much stack that takes
 *   - more than `LARGEST` bytes, because the stack of an actor is small
 */
final class StackPlacement {

    private static final int LARGEST = 4096;
    private static final int HEADER = 48;       // @INFO: `AntroBlock`, rounded up
    private static final int ARRAY_HEADER = 48; // @INFO: `AntroArr`
    private static final int STRING_TAG = TypePiece.Kind.STRING.ordinal();

    /** Functions of the runtime that keep nothing of what they get. */
    private static final Set<String> READERS = Set.of(
        "antro_arr_length", "antro_arr_contains", "antro_arr_join", "antro_to_str", "antro_any_equal", "antro_any_is",
        "antro_any_compare", "antro_any_require", "antro_any_to_double", "antro_any_to_integer", "antro_get_type",
        "antro_copy", "antro_clone", "antro_arr_at", "antro_arr_write", "antro_arr_reverse", "antro_arr_sort", "antro_print",
        "antro_is_remote", "antro_any_binary"
    );

    /** Functions of the runtime whose result is (inside) their first argument. */
    private static final Set<String> VIEWS = Set.of("antro_arr_at", "antro_arr_write", "antro_any_to_pointer");

    /** Functions that make an array longer or shorter. They are fine for one that has room for all it can hold. */
    private static final Set<String> CHANGES = Set.of("antro_arr_push", "antro_arr_pop");

    private final MirModule module;
    private final Map<String, Summary> summaries = new HashMap<>();

    /**
     * What a function does with its parameters.
     *
     * @param leaving those that it stores somewhere, or returns.
     * @param filled those in which it stores something.
     * @param resized those in which it makes an array longer or shorter.
     * @param groups for every parameter, the first one that it can refer to after the call.
     */
    private record Summary(BitSet leaving, BitSet filled, BitSet resized, List<Integer> groups) {}

    /** The functions that a call through a value can end up in. */
    private final Set<String> valueFunctions = new LinkedHashSet<>();

    private StackPlacement(MirModule module) {
        this.module = module;
        for (MirFunction function : module.getFunctions().values()) {
            for (BasicBlock block : function.getBlocks()) {
                for (Instruction instruction : block.getInstructions()) instruction.operands().forEach(this::noteFunction);
                block.getTerminator().operands().forEach(this::noteFunction);
            }
        }
    }

    private void noteFunction(Value value) {
        if (value instanceof Value.FunctionAddress address) valueFunctions.add(address.name());
        if (value instanceof Value.FunctionObject object) valueFunctions.add(object.name());
    }

    static void run(MirModule module) {
        StackPlacement placement = new StackPlacement(module);
        for (MirFunction function : module.getFunctions().values()) {
            List<Integer> groups = new ArrayList<>();
            for (int index = 0; index < function.getParameters().size(); index++) groups.add(index);
            placement.summaries.put(function.getName(), new Summary(new BitSet(), new BitSet(), new BitSet(), groups));
        }

        /* @HINT: Start from the idea that nothing leaves, and go on until no function proves another one wrong */
        boolean isNew = true;
        while (isNew) {
            isNew = false;
            for (MirFunction function : module.getFunctions().values()) {
                Summary found = placement.new Groups(function).summarize();
                isNew |= !found.equals(placement.summaries.put(function.getName(), found));
            }
        }
        for (MirFunction function : module.getFunctions().values()) {
            if (!placement.callsItself(function)) placement.new Groups(function).place();
        }
    }

    private boolean callsItself(MirFunction function) {
        Set<String> seen = new HashSet<>();
        List<MirFunction> pending = new ArrayList<>(List.of(function));
        while (!pending.isEmpty()) {
            for (BasicBlock block : pending.remove(pending.size() - 1).getBlocks()) {
                for (Instruction instruction : block.getInstructions()) {
                    Set<String> callees = instruction instanceof Instruction.Call call ? Set.of(call.callee())
                        : instruction instanceof Instruction.CallValue ? valueFunctions : Set.of();
                    if (callees.contains(function.getName())) return true;
                    for (String callee : callees) {
                        MirFunction next = module.getFunction(callee);
                        if (next != null && seen.add(callee)) pending.add(next);
                    }
                }
            }
        }
        return false;
    }

    /** Something that can move to the stack. @param room how many elements an array has to have room for. */
    private record Candidate(BasicBlock block, Instruction.Call call, int size, long room) {}

    /** The values of one function that can refer to the same things. */
    private final class Groups {
        private final MirFunction function;
        private final Map<Value, Value> parents = new HashMap<>();
        private final Set<Value> left = new HashSet<>();
        private final Set<Value> foreign = new HashSet<>();  // @INFO: groups with something that was not made here
        private final Set<Value> filled = new HashSet<>();   // @INFO: groups in which something was stored
        private final Set<Value> resized = new HashSet<>();
        private final Set<Value> mixed = new HashSet<>();    // @INFO: groups that can hold something that is counted
        private final Map<Value, TypeLayout> sizes = new HashMap<>();
        private final Map<Value, Candidate> candidates = new LinkedHashMap<>();

        private Groups(MirFunction function) {
            this.function = function;
            findCandidates();
            for (BasicBlock block : function.getBlocks()) block.getInstructions().forEach(this::follow);
            for (BasicBlock block : function.getBlocks()) {
                if (block.getTerminator() instanceof Terminator.Return end && end.value() != null) leave(end.value());
            }
        }

        private void findCandidates() {
            ControlFlowGraph graph = new ControlFlowGraph(function);
            for (BasicBlock block : graph.getOrder()) {
                for (Instruction instruction : block.getInstructions()) {
                    if (instruction instanceof Instruction.SizeOf size) sizes.put(size.result(), size.layout());
                    if (!(instruction instanceof Instruction.Call call) || call.result() == null) continue;
                    Candidate candidate = switch (call.callee()) {
                        case "antro_alloc_block" -> objectOf(block, call);
                        case "antro_arr_new" -> arrayOf(block, call);
                        default -> null;
                    };
                    if (candidate == null) continue;
                    if (candidate.size() > LARGEST) candidate = new Candidate(block, call, -1, 0);
                    candidates.put(call.result(), candidate);
                }
            }
        }

        private Candidate objectOf(BasicBlock block, Instruction.Call call) {
            TypeLayout layout = sizes.get(call.arguments().get(0));
            if (layout == null) return null;
            int size = HEADER;
            for (MirType field : layout.fields()) size += field == MirType.ANY ? 16 : 8;
            return new Candidate(block, call, roundUp(size), 0);
        }

        private Candidate arrayOf(BasicBlock block, Instruction.Call call) {
            if (!(call.arguments().get(0) instanceof Value.Constant size) || !(call.arguments().get(2) instanceof Value.Constant maximum)
                    || !(call.arguments().get(3) instanceof Value.Constant count)) return null;
            long room = numberOf(maximum) >= 0 ? numberOf(maximum) : numberOf(count);
            if (room > LARGEST) return new Candidate(block, call, -1, 0);
            return new Candidate(block, call, roundUp((int) (2 * HEADER + ARRAY_HEADER + room * numberOf(size))), room);
        }

        private long numberOf(Value.Constant constant) {
            return constant.content() instanceof Long number ? number : 0;
        }

        private int roundUp(int size) {
            return (size + 15) & ~15;
        }

        /* =========================
           GROUPS
           ========================= */

        private Value groupOf(Value value) {
            Value parent = parents.getOrDefault(value, value);
            if (parent.equals(value)) return value;
            Value group = groupOf(parent);
            parents.put(value, group);
            return group;
        }

        private void join(Value first, Value second) {
            if (!isTracked(first) || !isTracked(second)) return;
            Value a = groupOf(first), b = groupOf(second);
            if (a.equals(b)) return;
            parents.put(b, a);
            for (Set<Value> facts : List.of(left, foreign, filled, resized, mixed)) {
                if (facts.remove(b)) facts.add(a);
            }
        }

        /** Constants and functions need no owner, and numbers refer to nothing. */
        private boolean isTracked(Value value) {
            /* @HINT: Strings are never on the stack, so it doesn't matter where they go */
            return (value instanceof Value.Temp || value instanceof Value.Slot || value instanceof Value.Global) && !isText(value);
        }

        private boolean isText(Value value) {
            return texts.contains(value) || function.getTexts().contains(value);
        }

        private void leave(Value value) {
            if (isTracked(value)) left.add(groupOf(value));
        }

        private void note(Set<Value> facts, Value value) {
            if (isTracked(value)) facts.add(groupOf(value));
        }

        private boolean canRefer(MirType type) {
            return type == MirType.POINTER || type == MirType.ANY || type.kind() == MirType.Kind.PAIR;
        }

        private void follow(Instruction instruction) {
            switch (instruction) {
                case Instruction.Load load -> {
                    if (isText(load.address())) texts.add(load.result());
                    if (!canRefer(load.result().type()) || isText(load.result())) return;
                    if (load.address() instanceof Value.Global) note(foreign, load.result()); else join(load.address(), load.result());
                }
                case Instruction.Store store -> {
                    if (store.value() instanceof Value.FunctionAddress code && codePlaces.containsKey(store.address())
                            && doesPassOn(code.name())) leave(codePlaces.get(store.address()));
                    if (isText(store.value())) note(mixed, store.address());
                    if (!canRefer(store.value().type()) || !isTracked(store.value()) || isText(store.address())) return;
                    if (store.address() instanceof Value.Global) {
                        leave(store.value());
                    } else {
                        join(store.address(), store.value());
                        if (!(store.address() instanceof Value.Slot)) note(filled, store.address());
                    }
                }
                case Instruction.FieldAddress field -> {
                    if (field.position() == 1) codePlaces.put(field.result(), field.base());
                    if (field.layout().tags().get(field.position()) == STRING_TAG) texts.add(field.result());
                    join(field.base(), field.result());
                }
                case Instruction.ElementAddress element -> join(element.base(), element.result());
                case Instruction.Cast cast -> {
                    if (cast.operator() == Instruction.CastOperator.POINTER_TO_INT) join(cast.value(), cast.result());
                }
                case Instruction.Insert insert -> {
                    join(insert.whole(), insert.result());
                    join(insert.part(), insert.result());
                }
                case Instruction.Extract extract -> join(extract.whole(), extract.result());
                case Instruction.Select select -> {
                    if (!canRefer(select.result().type())) return;
                    join(select.left(), select.result());
                    join(select.right(), select.result());
                }
                case Instruction.Call call -> followCall(call);
                case Instruction.CallValue call -> {
                    /* @HINT: What a function does with its own environment is looked at where that is made */
                    call.arguments().subList(1, call.arguments().size()).forEach(this::leave);
                    if (call.result() != null && canRefer(call.result().type())) note(foreign, call.result());
                }
                default -> { }
            }
        }

        private final Set<Value> texts = new HashSet<>(); // @INFO: addresses of fields that hold a string

        private final Map<Value, Value> codePlaces = new HashMap<>(); // @INFO: where a function value has its code

        /** Whether a function lets anything of its environment get out. */
        private boolean doesPassOn(String name) {
            Summary summary = summaries.get(name);
            return summary == null || summary.leaving().get(0) || summary.groups().lastIndexOf(0) > 0;
        }

        private void followCall(Instruction.Call call) {
            if (candidates.containsKey(call.result())) return;
            if (call.callee().equals("antro_arr_new") || call.callee().equals("antro_alloc_block")) {
                /* @HINT: Its size isn't known, so it stays in an arena; but nobody else has it yet */
                note(mixed, call.result());
                return;
            }
            Summary summary = summaries.get(call.callee());

            for (int index = 0; index < call.arguments().size(); index++) {
                Value argument = call.arguments().get(index);
                if (summary == null) {
                    if (!READERS.contains(call.callee()) && !VIEWS.contains(call.callee()) && !CHANGES.contains(call.callee())) leave(argument);
                    continue;
                }
                if (summary.leaving().get(index)) leave(argument);
                if (summary.filled().get(index)) note(filled, argument);
                /* @HINT: The function can put in something that it made itself */
                if (summary.filled().get(index) || summary.resized().get(index)) note(mixed, argument);
                if (summary.resized().get(index)) note(resized, argument);
                if (summary.groups().get(index) != index) join(call.arguments().get(summary.groups().get(index)), argument);
            }
            if (CHANGES.contains(call.callee())) {
                note(resized, call.arguments().get(0));
                join(call.arguments().get(0), call.arguments().get(1));
                note(filled, call.arguments().get(0));
            }
            if (call.callee().equals("antro_any_binary")) return;
            if (call.result() == null || !canRefer(call.result().type())) return;
            if (VIEWS.contains(call.callee())) join(call.arguments().get(0), call.result()); else note(foreign, call.result());
        }

        /** What was not made here can be used by others, so what is stored in it leaves. */
        private boolean isLeaving(Value group) {
            return left.contains(group) || (foreign.contains(group) && filled.contains(group));
        }

        private Summary summarize() {
            BitSet leaving = new BitSet(), full = new BitSet(), other = new BitSet();
            List<Integer> groups = new ArrayList<>();
            Map<Value, Integer> firsts = new HashMap<>();
            for (int index = 0; index < function.getParameters().size(); index++) {
                Value group = groupOf(function.getParameters().get(index));
                groups.add(firsts.computeIfAbsent(group, key -> groups.size()));
                if (isLeaving(group)) leaving.set(index);
                if (filled.contains(group) || mixed.contains(group)) full.set(index);
                if (resized.contains(group)) other.set(index);
            }
            return new Summary(leaving, full, other, groups);
        }

        /* =========================
           MOVING
           ========================= */

        private void place() {
            for (Value parameter : function.getParameters()) note(foreign, parameter);

            Map<Value, Integer> needed = new LinkedHashMap<>(); // @INFO: how much stack every group takes
            for (Candidate candidate : candidates.values()) needed.merge(groupOf(candidate.call().result()), candidate.size(), Integer::sum);
            for (Candidate candidate : candidates.values()) {
                Value group = groupOf(candidate.call().result());
                boolean canGrow = resized.contains(group) && candidate.call().callee().equals("antro_arr_new")
                    && !(candidate.call().arguments().get(2) instanceof Value.Constant maximum && numberOf(maximum) >= 0);
                if (candidate.size() < 0 || isLeaving(group) || canGrow) needed.remove(group);
            }
            if (!needed.isEmpty()) removeThoseThatOutliveATurn(needed.keySet());
            Set<Value> whole = new HashSet<>();
            int total = 0;
            for (Map.Entry<Value, Integer> group : needed.entrySet()) {
                if (total + group.getValue() > LARGEST) continue;
                total += group.getValue();
                whole.add(group.getKey());
            }
            if (whole.isEmpty()) return;

            Set<Value> places = new LinkedHashSet<>(); // @INFO: those that can hold something that is counted
            int used = 0;
            for (BasicBlock block : function.getBlocks()) {
                List<Instruction> changed = new ArrayList<>();
                for (Instruction instruction : block.getInstructions()) {
                    Value counted = instruction instanceof Instruction.Retain retain ? retain.value()
                        : instruction instanceof Instruction.Release release ? release.value() : null;
                    /* @HINT: What is on the stack is not counted */
                    if (candidates.containsKey(counted) && whole.contains(groupOf(counted))) continue;
                    if (isTracked(counted) && whole.contains(groupOf(counted)) && !foreign.contains(groupOf(counted)) && !mixed.contains(groupOf(counted))) continue;

                    Candidate candidate = instruction.result() == null ? null : candidates.get(instruction.result());
                    if (candidate == null || !whole.contains(groupOf(instruction.result()))) {
                        changed.add(instruction);
                        continue;
                    }
                    changed.add(new Instruction.StackPlace(instruction.result(), used, List.copyOf(candidate.call().arguments()), candidate.room()));
                    if (holdsCounted(candidate)) places.add(instruction.result());
                    used += candidate.size();
                }
                block.setInstructions(changed);
            }
            function.setStackArea(used);
            letGoAtTheEnd(places);
        }

        /** A value that is made in a loop has to be gone when the next turn starts. */
        private void removeThoseThatOutliveATurn(Set<Value> groups) {
            ControlFlowGraph graph = new ControlFlowGraph(function);
            if (graph.getBackEdges().isEmpty()) return;
            Map<BasicBlock, Set<Value>> needed = findNeeded(graph, groups);

            for (ControlFlowGraph.BackEdge edge : graph.getBackEdges()) {
                Set<BasicBlock> loop = graph.getLoop(edge);
                Set<Value> alive = new HashSet<>();
                for (Value value : needed.getOrDefault(edge.header(), Set.of())) alive.add(groupOf(value));
                for (Candidate candidate : candidates.values()) {
                    Value group = groupOf(candidate.call().result());
                    if (loop.contains(candidate.block()) && alive.contains(group)) groups.remove(group);
                }
            }
        }

        /** For every block, the values of these groups that something still reads after its start. */
        private Map<BasicBlock, Set<Value>> findNeeded(ControlFlowGraph graph, Set<Value> groups) {
            Set<Value> used = new HashSet<>();
            for (BasicBlock block : graph.getOrder()) {
                for (Instruction instruction : block.getInstructions()) {
                    if (!(instruction instanceof Instruction.Release)) used.addAll(instruction.operands());
                }
                used.addAll(block.getTerminator().operands());
            }

            Map<BasicBlock, Set<Value>> starts = new HashMap<>();
            boolean isNew = true;
            while (isNew) {
                isNew = false;
                for (int index = graph.getOrder().size() - 1; index >= 0; index--) {
                    BasicBlock block = graph.getOrder().get(index);
                    Set<Value> needed = new HashSet<>();
                    for (BasicBlock next : block.getTerminator().successors()) needed.addAll(starts.getOrDefault(next, Set.of()));
                    for (Value operand : block.getTerminator().operands()) need(operand, needed, groups);

                    for (int at = block.getInstructions().size() - 1; at >= 0; at--) {
                        Instruction instruction = block.getInstructions().get(at);
                        if (instruction.result() != null) needed.remove(instruction.result());
                        switch (instruction) {
                            case Instruction.Store store when store.address() instanceof Value.Slot -> {
                                needed.remove(store.address());
                                need(store.value(), needed, groups);
                            }
                            /* @HINT: Reading a variable only to let go of its value doesn't count */
                            case Instruction.Load load when !used.contains(load.result()) -> { }
                            case Instruction.Release release -> { }
                            default -> instruction.operands().forEach(operand -> need(operand, needed, groups));
                        }
                    }
                    isNew |= !needed.equals(starts.put(block, needed));
                }
            }
            return starts;
        }

        private void need(Value value, Set<Value> needed, Set<Value> groups) {
            if (isTracked(value) && groups.contains(groupOf(value))) needed.add(value);
        }

        /** What is in the values on the stack lives until the function returns, or until its place is used again. */
        private void letGoAtTheEnd(Set<Value> places) {
            Map<Value, Value.Slot> made = new LinkedHashMap<>();
            for (Value value : places) made.put(value, function.newSlot(MirType.POINTER, "on.stack", null));

            for (BasicBlock block : function.getBlocks()) {
                List<Instruction> changed = new ArrayList<>();
                for (Instruction instruction : block.getInstructions()) {
                    Value.Slot known = instruction instanceof Instruction.StackPlace place ? made.get(place.result()) : null;
                    if (known != null) letGo(known, changed);
                    changed.add(instruction);
                    if (known != null && instruction instanceof Instruction.StackPlace place) {
                        changed.add(new Instruction.Store(place.result(), known, null));
                    }
                }
                if (block.getTerminator() instanceof Terminator.Return) {
                    for (Value.Slot slot : made.values()) letGo(slot, changed);
                }
                block.setInstructions(changed);
            }
        }

        /** Whether a value can hold strings, or other things that were not made here and so are not on the stack. */
        private boolean holdsCounted(Candidate candidate) {
            boolean isMixed = foreign.contains(groupOf(candidate.call().result())) || mixed.contains(groupOf(candidate.call().result()));
            if (candidate.call().callee().equals("antro_arr_new")) {
                long tag = numberOf((Value.Constant) candidate.call().arguments().get(1));
                return tag == -1 || tag == STRING_TAG || (tag > STRING_TAG && isMixed);
            }
            for (int tag : sizes.get(candidate.call().arguments().get(0)).tags()) {
                if (tag == -1 || tag == STRING_TAG || (tag != TypeLayout.NO_TAG && isMixed)) return true;
            }
            return false;
        }

        private void letGo(Value.Slot slot, List<Instruction> into) {
            Value.Temp value = function.newTemp(MirType.POINTER);
            into.add(new Instruction.Load(value, slot, null, false));
            into.add(new Instruction.Call(null, "antro_stack_drop", MirType.VOID, List.of(value), null));
        }
    }
}
