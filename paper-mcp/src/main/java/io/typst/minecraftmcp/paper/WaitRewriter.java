/*
 * Copyright (c) 2026 Spigradle contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.typst.minecraftmcp.paper;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConstantCaseLabelTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.PatternCaseLabelTree;
import com.sun.source.tree.PrimitiveTypeTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import io.typst.minecraftmcp.bridge.RpcException;

import javax.lang.model.element.Element;
import javax.lang.model.element.Name;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Lets a snippet call {@code wait(ticks);} without blocking the main thread: what follows becomes a callback.
 *
 * <pre>
 * while (busy()) wait(5);
 * return 1;
 * </pre>
 * becomes, with {@link SnippetSteps},
 * <pre>
 * return loop(() -> busy(), () -> { return pause(5, () -> END); }, () -> { return 1; });
 * </pre>
 *
 * The parts of the code keep their order and their lines. A callback can't change the local variables around it, so those
 * that are changed become the only element of an array, or a {@link SnippetSteps.Box}.
 */
final class WaitRewriter {
    private static final String STEPS = "SnippetSteps";
    private static final String OPEN = "() -> { if (true) {";
    private static final String END = "} return " + STEPS + ".END; }";

    private final String source;
    private final CompilationUnitTree unit;
    private final SourcePositions positions;
    private final Supplier<JavacTask> tasks;
    private final Set<VariableTree> boxed = new HashSet<>();
    // the types of the variables with `var` by their position, or null as long as nobody needs them
    private Map<Integer, String> primitives;
    // what to replace by its position: the changed variables, and the breaks and continues of the loops with a wait
    private final NavigableMap<Integer, Edit> edits = new TreeMap<>();
    private int variables;
    // of the next `for` to rewrite
    private List<Name> labelsOfFor = List.of();

    private record Edit(int end, String text) {
    }

    private WaitRewriter(String source, CompilationUnitTree unit, SourcePositions positions, Supplier<JavacTask> tasks) {
        this.source = source;
        this.tasks = tasks;
        this.unit = unit;
        this.positions = positions;
    }

    /**
     * @param tasks  create a task for the source
     * @param method the name of the method that may wait
     * @return the source, or the same if it doesn't wait
     */
    static String rewrite(String source, Supplier<JavacTask> tasks, String method) throws RpcException {
        JavacTask task = tasks.get();
        CompilationUnitTree unit;
        try {
            unit = task.parse().iterator().next();
        } catch (Exception e) {
            throw new RpcException("Failed to read the code: " + e);
        }
        if (!isWaiting(unit)) {
            return source;
        }
        BlockTree body = ((ClassTree) unit.getTypeDecls().get(0)).getMembers().stream()
                .filter(member -> member instanceof MethodTree tree && tree.getName().contentEquals(method))
                .map(member -> ((MethodTree) member).getBody())
                .findFirst().orElseThrow();
        WaitRewriter rewriter = new WaitRewriter(source, unit, Trees.instance(task).getSourcePositions(), tasks);
        rewriter.boxVariables(body);
        rewriter.findLabeledJumps(body);
        int start = rewriter.start(body) + 1;
        int end = rewriter.end(body) - 1;
        return "import " + SnippetSteps.class.getName() + ";" + source.substring(0, start)
                + rewriter.statements(body.getStatements(), start, end) + source.substring(end);
    }

    private static boolean isWait(Tree tree) {
        return tree instanceof MethodInvocationTree call && call.getArguments().size() == 1
                && call.getMethodSelect() instanceof IdentifierTree name && name.getName().contentEquals("wait");
    }

    private static boolean isWaiting(Tree tree) {
        return Boolean.TRUE.equals(new TreeScanner<Boolean, Void>() {
            @Override
            public Boolean visitMethodInvocation(MethodInvocationTree call, Void unused) {
                return isWait(call) || Boolean.TRUE.equals(super.visitMethodInvocation(call, null));
            }

            @Override
            public Boolean reduce(Boolean a, Boolean b) {
                return Boolean.TRUE.equals(a) || Boolean.TRUE.equals(b);
            }
        }.scan(tree, null));
    }

    private int start(Tree tree) {
        return (int) positions.getStartPosition(unit, tree);
    }

    private int end(Tree tree) {
        return (int) positions.getEndPosition(unit, tree);
    }

    private String copy(Tree tree) {
        return copy(start(tree), end(tree));
    }

    private String copy(int from, int to) {
        StringBuilder text = new StringBuilder();
        int at = from;
        for (Map.Entry<Integer, Edit> edit : edits.subMap(from, to).entrySet()) {
            // one can be in another
            if (edit.getKey() >= at) {
                text.append(source, at, edit.getKey()).append(edit.getValue().text);
                at = edit.getValue().end;
            }
        }
        return text.append(source, at, to).toString();
    }

    /**
     * The line breaks between two parts, to keep the numbers of the lines.
     */
    private String gap(int from, int to) {
        return "\n".repeat((int) source.substring(from, to).chars().filter(c -> c == '\n').count());
    }

    private String statements(List<? extends StatementTree> statements, int from, int to) throws RpcException {
        StringBuilder text = new StringBuilder();
        StringBuilder closing = new StringBuilder();
        int at = from;
        for (StatementTree statement : statements) {
            if (isWaiting(statement)) {
                text.append(copy(at, start(statement))).append("return ").append(STEPS).append('.');
                closing.insert(0, END + ");");
                StatementTree unlabeled = statement;
                List<Name> labels = new ArrayList<>();
                while (unlabeled instanceof LabeledStatementTree labeled) {
                    unlabeled = labeled.getStatement();
                    labels.add(labeled.getLabel());
                }
                text.append(gap(start(statement), start(unlabeled)));
                if (unlabeled instanceof ForLoopTree) {
                    // it has a block around it, where a continue would start it again
                    labelsOfFor = labels;
                } else {
                    text.append(label(labels));
                    closing.insert(END.length(), ")".repeat(labels.size()));
                }
                text.append(rewrite(unlabeled)).append(", ").append(OPEN);
                at = end(statement);
            }
        }
        return text.append(copy(at, to)).append(closing).toString();
    }

    private String label(List<Name> labels) {
        return labels.stream().map(label -> "labeled(\"" + label + "\", " + STEPS + ".").collect(Collectors.joining());
    }

    /**
     * The call for a statement, without its last argument: what comes after the statement.
     */
    private String rewrite(StatementTree statement) throws RpcException {
        int start = start(statement);
        if (statement instanceof ExpressionStatementTree expression && isWait(expression.getExpression())) {
            Tree ticks = ((MethodInvocationTree) expression.getExpression()).getArguments().get(0);
            if (!isWaiting(ticks)) {
                return "pause(" + gap(start, start(ticks)) + copy(ticks) + gap(end(ticks), end(statement));
            }
        } else if (statement instanceof BlockTree) {
            return "when(true, " + body(statement) + ", null";
        } else if (statement instanceof TryTree attempt && attempt.getResources().stream().noneMatch(WaitRewriter::isWaiting)) {
            return tryCatch(attempt);
        } else if (statement instanceof SwitchTree choice && !isWaiting(choice.getExpression())
                && choice.getCases().stream().allMatch(WaitRewriter::isSupported)) {
            findJumps(choice);
            return cases(choice);
        } else if (statement instanceof IfTree branch && !isWaiting(branch.getCondition())) {
            StatementTree then = branch.getThenStatement();
            StatementTree otherwise = branch.getElseStatement();
            return "when(" + gap(start, start(branch.getCondition())) + copy(branch.getCondition()) + ", "
                    + gap(end(branch.getCondition()), start(then)) + body(then) + ", "
                    + (otherwise == null ? "() -> " + STEPS + ".END" : gap(end(then), start(otherwise)) + body(otherwise));
        } else if (statement instanceof WhileLoopTree loop && !isWaiting(loop.getCondition())) {
            findJumps(loop.getStatement());
            return "loop(" + gap(start, start(loop.getCondition())) + "() -> " + copy(loop.getCondition()) + ", "
                    + gap(end(loop.getCondition()), start(loop.getStatement())) + body(loop.getStatement());
        } else if (statement instanceof DoWhileLoopTree loop && !isWaiting(loop.getCondition())) {
            findJumps(loop.getStatement());
            return "doLoop(" + gap(start, start(loop.getStatement())) + body(loop.getStatement()) + ", "
                    + gap(end(loop.getStatement()), start(loop.getCondition())) + "() -> " + copy(loop.getCondition())
                    + gap(end(loop.getCondition()), end(statement));
        } else if (statement instanceof EnhancedForLoopTree loop && !isWaiting(loop.getExpression())) {
            findJumps(loop.getStatement());
            String value = "value" + variables++ + "$";
            return "each(" + gap(start, start(loop.getExpression())) + copy(loop.getExpression()) + ", "
                    + gap(end(loop.getExpression()), start(loop.getStatement())) + value + " -> { if (true) { " + declare(loop.getVariable(), value) + " "
                    + content(loop.getStatement()) + END;
        } else if (statement instanceof ForLoopTree loop && (loop.getCondition() == null || !isWaiting(loop.getCondition()))
                && loop.getInitializer().stream().noneMatch(WaitRewriter::isWaiting)
                && loop.getUpdate().stream().noneMatch(WaitRewriter::isWaiting)) {
            findJumps(loop.getStatement());
            return forLoop(loop);
        }
        throw new RpcException("line " + lineOfWait(statement) + ": wait() has to be a statement of its own, "
                + "and doesn't work in a lambda, a class or `synchronized`");
    }

    private String tryCatch(TryTree statement) throws RpcException {
        BlockTree body = statement.getBlock();
        StringBuilder text = new StringBuilder("tryCatch(");
        int at = start(statement);
        for (Tree resource : statement.getResources()) {
            String name = resource instanceof VariableTree variable ? variable.getName().toString() : "value" + variables++ + "$";
            text.append("() -> { ").append(gap(at, start(resource)))
                    .append(resource instanceof VariableTree variable ? declare(variable, null) : "var " + name + " = " + copy(resource) + ";")
                    .append(" return ").append(STEPS).append(".resource(").append(name).append(", ");
            at = end(resource);
        }
        text.append(gap(at, start(body))).append(body(body))
                .append((", () -> " + STEPS + ".END); }").repeat(statement.getResources().size())).append(", ");
        at = end(body);
        if (statement.getCatches().isEmpty()) {
            text.append("null");
        } else {
            String thrown = "value" + variables++ + "$";
            text.append(thrown).append(" -> { try { throw ").append(thrown).append("; }");
            for (CatchTree handler : statement.getCatches()) {
                text.append(gap(at, start(handler))).append(" catch (")
                        .append(source, start(handler.getParameter()), end(handler.getParameter())).append(") { if (true) {")
                        .append(gap(start(handler), start(handler.getBlock()))).append(content(handler.getBlock())).append(END);
                at = end(handler);
            }
            text.append(" }");
        }
        text.append(", ");
        BlockTree cleanup = statement.getFinallyBlock();
        return text + (cleanup == null ? "null" : gap(at, start(cleanup)) + body(cleanup));
    }

    private static boolean isSupported(CaseTree choice) {
        return choice.getCaseKind() == CaseTree.CaseKind.RULE
                || choice.getLabels().stream().noneMatch(label -> label instanceof PatternCaseLabelTree);
    }

    private String cases(SwitchTree statement) throws RpcException {
        StringBuilder text = new StringBuilder("cases(");
        int at = start(statement);
        if (statement.getCases().get(0).getCaseKind() == CaseTree.CaseKind.RULE) {
            // a case doesn't fall through, so it can stay a switch
            text.append("() -> 0, java.util.List.of(").append(OPEN);
            for (CaseTree choice : statement.getCases()) {
                if (choice.getBody() instanceof StatementTree body && isWaiting(body)) {
                    text.append(copy(at, start(body))).append('{').append(content(body)).append('}');
                    at = end(body);
                }
            }
            return text.append(copy(at, end(statement))).append(END).append(")").toString();
        }
        text.append("() -> { if (true) { switch ").append(copy(statement.getExpression())).append(" { ");
        int index = 0;
        for (CaseTree choice : statement.getCases()) {
            text.append(choice.getLabels().stream().map(label -> label instanceof ConstantCaseLabelTree constant
                    ? "case " + copy(constant.getConstantExpression()) : "default").collect(Collectors.joining(": ")));
            text.append(": return ").append(index++).append("; ");
        }
        text.append("} } return -1; }, java.util.List.of(");
        for (CaseTree choice : statement.getCases()) {
            List<? extends StatementTree> statements = choice.getStatements();
            text.append(at == start(statement) ? "" : ", ");
            if (statements.isEmpty()) {
                text.append(gap(at, end(choice))).append(OPEN).append(END);
            } else {
                int from = start(statements.get(0));
                int to = end(statements.get(statements.size() - 1));
                text.append(gap(at, from)).append(OPEN).append(statements(statements, from, to)).append(gap(to, end(choice)))
                        .append(END);
            }
            at = end(choice);
        }
        return text.append(")").append(gap(at, end(statement))).toString();
    }

    private long lineOfWait(StatementTree statement) {
        long[] line = {0};
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                if (line[0] == 0 && isWait(call)) {
                    line[0] = unit.getLineMap().getLineNumber(start(call));
                }
                return super.visitMethodInvocation(call, null);
            }
        }.scan(statement, null);
        return line[0];
    }

    /**
     * The variables become those of a block around the loop.
     */
    private String forLoop(ForLoopTree loop) throws RpcException {
        List<Name> labels = labelsOfFor;
        StringBuilder text = new StringBuilder("when(true, () -> { ");
        int at = start(loop);
        for (StatementTree first : loop.getInitializer()) {
            Tree value = first instanceof VariableTree variable && variable.getInitializer() != null
                    ? variable.getInitializer() : first;
            text.append(gap(at, Math.max(at, start(value))))
                    .append(first instanceof VariableTree variable ? declare(variable, null) : copy(first) + ";").append(' ');
            at = end(value);
        }
        text.append("return ").append(STEPS).append('.').append(label(labels)).append("forLoop(() -> ");
        if (loop.getCondition() == null) {
            text.append("true");
        } else {
            text.append(gap(at, start(loop.getCondition()))).append(copy(loop.getCondition()));
            at = end(loop.getCondition());
        }
        text.append(", () -> { ");
        for (StatementTree update : loop.getUpdate()) {
            text.append(gap(at, start(update))).append(copy(update)).append("; ");
            at = end(update);
        }
        return text.append("return null; }, ").append(gap(at, start(loop.getStatement()))).append(body(loop.getStatement()))
                .append(", () -> ").append(STEPS).append(".END)").append(")".repeat(labels.size())).append("; }, null").toString();
    }

    private String body(StatementTree statement) throws RpcException {
        return OPEN + content(statement) + END;
    }

    private String content(StatementTree statement) throws RpcException {
        return statement instanceof BlockTree block
                ? statements(block.getStatements(), start(block) + 1, end(block) - 1)
                : statements(List.of(statement), start(statement), end(statement));
    }

    /**
     * Boxes the variables that are changed, if there is a wait where they can be used.
     */
    private void boxVariables(BlockTree method) {
        List<List<VariableTree>> declarations = new ArrayList<>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitBlock(BlockTree block, Void unused) {
                boxAll(block.getStatements());
                return super.visitBlock(block, null);
            }

            @Override
            public Void visitCase(CaseTree choice, Void unused) {
                if (choice.getStatements() != null) {
                    boxAll(choice.getStatements());
                }
                return super.visitCase(choice, null);
            }

            private void boxAll(List<? extends StatementTree> statements) {
                for (int i = 0; i < statements.size(); i++) {
                    if (!(statements.get(i) instanceof VariableTree variable)) {
                        continue;
                    }
                    List<? extends StatementTree> scope = statements.subList(i + 1, statements.size());
                    if (scope.stream().anyMatch(WaitRewriter::isWaiting)) {
                        box(variable, scope);
                    }
                    // e.g. int a = 0, b = 0;
                    boolean isSameStatement = i > 0 && statements.get(i - 1) instanceof VariableTree previous
                            && start(previous) == start(variable);
                    if (!isSameStatement) {
                        declarations.add(new ArrayList<>());
                    }
                    declarations.get(declarations.size() - 1).add(variable);
                }
            }

            @Override
            public Void visitForLoop(ForLoopTree loop, Void unused) {
                if (isWaiting(loop)) {
                    List<Tree> scope = new ArrayList<>(loop.getInitializer());
                    scope.add(loop.getCondition());
                    scope.addAll(loop.getUpdate());
                    scope.add(loop.getStatement());
                    for (StatementTree first : loop.getInitializer()) {
                        if (first instanceof VariableTree variable) {
                            box(variable, scope);
                        }
                    }
                }
                return super.visitForLoop(loop, null);
            }

            @Override
            public Void visitEnhancedForLoop(EnhancedForLoopTree loop, Void unused) {
                if (isWaiting(loop)) {
                    box(loop.getVariable(), List.of(loop.getStatement()));
                }
                return super.visitEnhancedForLoop(loop, null);
            }

            @Override
            public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                return null;
            }

            @Override
            public Void visitClass(ClassTree type, Void unused) {
                return null;
            }
        }.scan(method, null);
        for (List<VariableTree> declaration : declarations) {
            if (declaration.stream().anyMatch(boxed::contains)) {
                int start = start(declaration.get(0));
                int end = end(declaration.get(declaration.size() - 1));
                String text = declaration.stream()
                        .map(variable -> declare(variable, null)).collect(Collectors.joining(" "));
                int lines = gap(start, end).length() - (int) text.chars().filter(c -> c == '\n').count();
                edits.put(start, new Edit(end, text + "\n".repeat(Math.max(0, lines))));
            }
        }
    }

    private void box(VariableTree variable, List<? extends Tree> scope) {
        if (isChanged(variable, scope)) {
            boxed.add(variable);
            replaceUses(variable, scope);
        }
    }

    private static boolean isChanged(VariableTree variable, List<? extends Tree> scope) {
        boolean[] isChanged = {false};
        new TreeScanner<Void, Void>() {
            private void change(Tree target) {
                isChanged[0] |= target instanceof IdentifierTree name && name.getName().equals(variable.getName());
            }

            @Override
            public Void visitAssignment(AssignmentTree tree, Void unused) {
                change(tree.getVariable());
                return super.visitAssignment(tree, null);
            }

            @Override
            public Void visitCompoundAssignment(CompoundAssignmentTree tree, Void unused) {
                change(tree.getVariable());
                return super.visitCompoundAssignment(tree, null);
            }

            @Override
            public Void visitUnary(UnaryTree tree, Void unused) {
                switch (tree.getKind()) {
                    case PREFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_INCREMENT, POSTFIX_DECREMENT ->
                            change(tree.getExpression());
                    default -> {
                    }
                }
                return super.visitUnary(tree, null);
            }
        }.scan(scope, null);
        return isChanged[0];
    }

    private void replaceUses(VariableTree variable, List<? extends Tree> scope) {
        String use = variable.getName() + (primitiveOf(variable) == null ? "$.value" : "$[0]");
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree name, Void unused) {
                if (name.getName().equals(variable.getName())) {
                    edits.put(start(name), new Edit(end(name), use));
                }
                return null;
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                // a method can have the same name
                return call.getMethodSelect() instanceof IdentifierTree ? scan(call.getArguments(), null)
                        : super.visitMethodInvocation(call, null);
            }
        }.scan(scope, null);
    }

    /**
     * @param given the value, or null for the one in the declaration
     */
    private String declare(VariableTree variable, String given) {
        Tree first = variable.getInitializer();
        String type = typeOf(variable);
        String value = given != null ? given : first == null ? null
                // int[] a = {1};
                : first instanceof NewArrayTree array && array.getType() == null ? "new " + type + copy(first) : copy(first);
        if (!boxed.contains(variable)) {
            return (type == null ? "var" : type) + " " + variable.getName() + (value == null ? "" : " = " + value) + ";";
        }
        String primitive = primitiveOf(variable);
        if (primitive != null) {
            return primitive + "[] " + variable.getName() + "$ = " + (value == null ? "new " + primitive + "[1]" : "{" + value + "}") + ";";
        }
        return (type == null ? "var" : STEPS + ".Box<" + type + ">") + " " + variable.getName() + "$ = " + STEPS + ".box("
                + value + ");";
    }

    /**
     * The written type, or null for {@code var}.
     */
    private String typeOf(VariableTree variable) {
        Tree type = variable.getType();
        String text = type == null || start(type) < 0 ? "var" : source.substring(start(type), end(type));
        return text.equals("var") ? null : text;
    }

    private String primitiveOf(VariableTree variable) {
        if (variable.getType() instanceof PrimitiveTypeTree type) {
            return type.toString();
        }
        if (typeOf(variable) != null) {
            return null;
        }
        if (primitives == null) {
            primitives = findPrimitives();
        }
        return primitives.get(start(variable));
    }

    /**
     * Asks the compiler for the primitive types of the variables with {@code var}. As objects, they would be compared by
     * their identity.
     */
    private Map<Integer, String> findPrimitives() {
        Map<Integer, String> found = new HashMap<>();
        JavacTask task = tasks.get();
        try {
            CompilationUnitTree typed = task.parse().iterator().next();
            task.analyze();
            Trees trees = Trees.instance(task);
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitVariable(VariableTree variable, Void unused) {
                    Element element = trees.getElement(getCurrentPath());
                    if (element != null && element.asType().getKind().isPrimitive()) {
                        found.put((int) trees.getSourcePositions().getStartPosition(typed, variable), element.asType().toString());
                    }
                    return super.visitVariable(variable, null);
                }
            }.scan(typed, null);
        } catch (IOException | RuntimeException ignored) {
            // the code has errors, which the compiler reports afterwards
        }
        return found;
    }

    /**
     * Finds the breaks and the continues with the label of a statement with a wait.
     */
    private void findLabeledJumps(BlockTree method) {
        Set<Name> labels = new HashSet<>();
        new TreeScanner<Void, Void>() {
            private void add(Tree jump, Name label, boolean isBreak) {
                if (label != null && labels.contains(label)) {
                    edits.put(start(jump), new Edit(end(jump), "return " + STEPS + ".jump(\"" + label + "\", " + isBreak + ");"));
                }
            }

            @Override
            public Void visitLabeledStatement(LabeledStatementTree labeled, Void unused) {
                if (isWaiting(labeled)) {
                    labels.add(labeled.getLabel());
                }
                return super.visitLabeledStatement(labeled, null);
            }

            @Override
            public Void visitBreak(BreakTree jump, Void unused) {
                add(jump, jump.getLabel(), true);
                return null;
            }

            @Override
            public Void visitContinue(ContinueTree jump, Void unused) {
                add(jump, jump.getLabel(), false);
                return null;
            }
        }.scan(method, null);
    }

    /**
     * Finds the breaks and the continues that belong to the loop with the body, or the breaks of the switch.
     */
    private void findJumps(StatementTree body) {
        boolean isSwitch = body instanceof SwitchTree;
        new TreeScanner<Void, Boolean>() {
            @Override
            public Void visitBreak(BreakTree jump, Boolean isInSwitch) {
                if (!isInSwitch && jump.getLabel() == null) {
                    edits.put(start(jump), new Edit(end(jump), "return " + STEPS + ".BREAK;"));
                }
                return null;
            }

            @Override
            public Void visitContinue(ContinueTree jump, Boolean isInSwitch) {
                if (!isSwitch && jump.getLabel() == null) {
                    edits.put(start(jump), new Edit(end(jump), "return " + STEPS + ".CONTINUE;"));
                }
                return null;
            }

            @Override
            public Void visitSwitch(SwitchTree tree, Boolean isInSwitch) {
                return super.visitSwitch(tree, tree != body);
            }

            @Override
            public Void visitWhileLoop(WhileLoopTree loop, Boolean isInSwitch) {
                return null;
            }

            @Override
            public Void visitDoWhileLoop(DoWhileLoopTree loop, Boolean isInSwitch) {
                return null;
            }

            @Override
            public Void visitForLoop(ForLoopTree loop, Boolean isInSwitch) {
                return null;
            }

            @Override
            public Void visitEnhancedForLoop(EnhancedForLoopTree loop, Boolean isInSwitch) {
                return null;
            }

            @Override
            public Void visitLambdaExpression(LambdaExpressionTree lambda, Boolean isInSwitch) {
                return null;
            }

            @Override
            public Void visitClass(ClassTree type, Boolean isInSwitch) {
                return null;
            }
        }.scan(body, false);
    }
}
