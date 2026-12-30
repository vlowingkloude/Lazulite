package org.lazulite.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.calcite.rel.RelNode;
import org.apache.calcite.rel.logical.LogicalFilter;
import org.apache.calcite.rel.logical.LogicalJoin;
import org.apache.calcite.rel.logical.LogicalTableScan;
import org.apache.calcite.rex.RexCall;
import org.apache.calcite.rex.RexInputRef;
import org.apache.calcite.rex.RexNode;
import org.apache.calcite.sql.SqlKind;

import org.lazulite.architecture.ArchitectureModels.ArchitectureSnapshot;
import org.lazulite.architecture.ArchitectureModels.CollectionNode;
import org.lazulite.architecture.ArchitectureModels.RelationshipEdge;
import org.lazulite.cypher.CypherBuilder;
import org.lazulite.cypher.RexToCypherTranslator;

public final class GraphQueryTranslator {
    private final CalciteRelPlanner relPlanner = new CalciteRelPlanner();

    public record GraphQuery(String cypher, Map<String, Object> params, String targetCollection) {}

    public GraphQuery translate(String sql, ArchitectureSnapshot snapshot) {
        RelNode root = relPlanner.plan(sql, snapshot);
        LogicalJoin join = find(LogicalJoin.class, root);
        LogicalFilter filter = find(LogicalFilter.class, root);
        if (join == null) {
            return null;
        }

        String leftTable = tableName(join.getLeft());
        String rightTable = tableName(join.getRight());
        if (leftTable == null || !leftTable.equalsIgnoreCase(rightTable)) {
            return null;
        }

        GraphProjection projection = graphProjection(snapshot, leftTable);
        if (projection == null) {
            return null;
        }

        ColumnRef joinLeft = columnRef(join.getCondition(), join, 0);
        ColumnRef joinRight = columnRef(join.getCondition(), join, 1);
        if (joinLeft == null || joinRight == null) {
            return null;
        }

        Shape shape = detectShape(joinLeft, joinRight, projection);
        if (shape == null) {
            return null;
        }

        String base = baseCypher(shape, projection);
        String where = whereCypher(filter, join, projection, shape);
        if (!where.isBlank()) {
            base = base.replace(" RETURN", " WHERE " + where + " RETURN");
        }
        return new GraphQuery(base, Map.of(), projection.targetCollectionName());
    }

    private static ColumnRef columnRef(RexNode condition, RelNode input, int operandIndex) {
        if (!(condition instanceof RexCall call)
                || call.getOperator().getKind() != SqlKind.EQUALS
                || call.operands.size() != 2) {
            return null;
        }
        RexNode operand = call.operands.get(operandIndex);
        if (!(operand instanceof RexInputRef inputRef)) {
            return null;
        }
        return fieldRef(input, inputRef.getIndex());
    }

    private static ColumnRef fieldRef(RelNode input, int index) {
        if (input instanceof LogicalJoin join) {
            int leftCount = join.getLeft().getRowType().getFieldCount();
            if (index < leftCount) {
                return new ColumnRef("left", join.getLeft().getRowType().getFieldList().get(index).getName());
            }
            return new ColumnRef("right", join.getRight().getRowType().getFieldList().get(index - leftCount).getName());
        }
        return new ColumnRef("input", input.getRowType().getFieldList().get(index).getName());
    }

    private static String whereCypher(LogicalFilter filter, LogicalJoin join, GraphProjection projection, Shape shape) {
        if (filter == null) {
            return "";
        }
        RexToCypherTranslator translator = new RexToCypherTranslator(inputRef ->
                resolveInputRef(inputRef.getIndex(), join, projection, shape));
        return translator.translate(filter.getCondition());
    }

    private static String resolveInputRef(int index, LogicalJoin join, GraphProjection projection, Shape shape) {
        ColumnRef ref = fieldRef(join, index);
        String column = ref.column();
        String srcColumn = projection.mapSrcProperties();
        String dstColumn = projection.mapDstProperties();

        if ("left".equals(ref.side())) {
            if (srcColumn.equalsIgnoreCase(column)) {
                return CypherBuilder.property(leftSourceVariable(shape), projection.srcNodeProperty());
            }
            if (dstColumn.equalsIgnoreCase(column)) {
                return CypherBuilder.property(leftTargetVariable(), projection.dstNodeProperty());
            }
        } else if ("right".equals(ref.side())) {
            if (srcColumn.equalsIgnoreCase(column)) {
                return CypherBuilder.property(rightSourceVariable(shape), projection.srcNodeProperty());
            }
            if (dstColumn.equalsIgnoreCase(column)) {
                return CypherBuilder.property(rightTargetVariable(shape), projection.dstNodeProperty());
            }
        }
        return ref.side() + "." + column;
    }

    private static Shape detectShape(ColumnRef joinLeft, ColumnRef joinRight, GraphProjection projection) {
        String srcColumn = projection.mapSrcProperties();
        String dstColumn = projection.mapDstProperties();
        boolean leftSrc = "left".equals(joinLeft.side()) && srcColumn.equalsIgnoreCase(joinLeft.column());
        boolean leftDst = "left".equals(joinLeft.side()) && dstColumn.equalsIgnoreCase(joinLeft.column());
        boolean rightSrc = "right".equals(joinRight.side()) && srcColumn.equalsIgnoreCase(joinRight.column());
        boolean rightDst = "right".equals(joinRight.side()) && dstColumn.equalsIgnoreCase(joinRight.column());

        if (leftDst && rightSrc) {
            return Shape.CHAIN;
        }
        if (leftDst && rightDst) {
            return Shape.TARGET_STAR;
        }
        if (leftSrc && rightSrc) {
            return Shape.SOURCE_STAR;
        }
        return null;
    }

    private static String baseCypher(Shape shape, GraphProjection projection) {
        return switch (shape) {
            case CHAIN -> chainCypher(projection);
            case TARGET_STAR -> targetStarCypher(projection);
            case SOURCE_STAR -> sourceStarCypher(projection);
        };
    }

    private static String leftSourceVariable(Shape shape) {
        return switch (shape) {
            case CHAIN, TARGET_STAR -> "a";
            case SOURCE_STAR -> "b";
        };
    }

    private static String leftTargetVariable() {
        return "b";
    }

    private static String rightSourceVariable(Shape shape) {
        return switch (shape) {
            case CHAIN, SOURCE_STAR -> "b";
            case TARGET_STAR -> "c";
        };
    }

    private static String rightTargetVariable(Shape shape) {
        return switch (shape) {
            case CHAIN, SOURCE_STAR -> "c";
            case TARGET_STAR -> "b";
        };
    }

    private static GraphProjection graphProjection(ArchitectureSnapshot snapshot, String sourceTable) {
        for (RelationshipEdge edge : snapshot.relationships()) {
            if (!"ProjectsOn".equals(edge.type()) || !edge.source().equalsIgnoreCase(sourceTable)) {
                continue;
            }
            CollectionNode target = snapshot.collections().stream()
                    .filter(collection -> collection.name().equalsIgnoreCase(edge.target()))
                    .findFirst()
                    .orElse(null);
            if (target == null || !"EDGE".equals(target.kind())) {
                continue;
            }
            return new GraphProjection(
                    target.name(),
                    first(stringList(target.properties().get("src_node_labels"))),
                    first(stringList(target.properties().get("dst_node_labels"))),
                    first(stringList(target.properties().get("src_node_properties"))),
                    first(stringList(target.properties().get("dst_node_properties"))),
                    first(stringList(target.properties().get("map_src_properties"))),
                    first(stringList(target.properties().get("map_dst_properties"))),
                    String.valueOf(target.properties().get("edge_label"))
            );
        }
        return null;
    }

    private static String chainCypher(GraphProjection projection) {
        String src = CypherBuilder.node("a", projection.srcNodeLabel());
        String hop1 = CypherBuilder.relationshipOnly(projection.edgeLabel());
        String hop2 = CypherBuilder.relationship("b", projection.edgeLabel(), "c");
        String friend = CypherBuilder.property("c", projection.dstNodeProperty());
        return CypherBuilder.match(src) + " " + hop1 + " " + hop2 + " "
                + CypherBuilder.returnDistinct(friend, "friend_id");
    }

    private static String targetStarCypher(GraphProjection projection) {
        String a = CypherBuilder.node("a", projection.srcNodeLabel(), projection.srcNodeProperty(), "a");
        String aToB = CypherBuilder.relationship("a", projection.edgeLabel(), "b");
        String c = CypherBuilder.node("c", projection.srcNodeLabel(), projection.srcNodeProperty(), "c");
        String cToB = CypherBuilder.relationship("c", projection.edgeLabel(), "b");
        String common = CypherBuilder.property("b", projection.dstNodeProperty());
        return CypherBuilder.match(a) + " " + aToB + " "
                + CypherBuilder.match(c) + " " + cToB + " "
                + CypherBuilder.returnDistinct(common, "common_friend_id");
    }

    private static String sourceStarCypher(GraphProjection projection) {
        String b = CypherBuilder.node("b", projection.srcNodeLabel(), projection.srcNodeProperty(), "b");
        String bToA = CypherBuilder.relationship("b", projection.edgeLabel(), "a");
        String bToC = CypherBuilder.relationship("b", projection.edgeLabel(), "c");
        String target = CypherBuilder.property("c", projection.dstNodeProperty());
        return CypherBuilder.match(b) + " " + bToA + " "
                + CypherBuilder.match(b) + " " + bToC + " "
                + CypherBuilder.returnDistinct(target, "target_id");
    }

    private static String tableName(RelNode node) {
        if (node instanceof LogicalTableScan scan) {
            assert scan.getTable() != null;
            List<String> names = scan.getTable().getQualifiedName();
            return names.isEmpty() ? null : names.getLast();
        }
        if (node.getInputs().size() == 1) {
            return tableName(node.getInput(0));
        }
        return null;
    }

    private static <T extends RelNode> T find(Class<T> type, RelNode node) {
        if (type.isInstance(node)) {
            return type.cast(node);
        }
        for (RelNode input : node.getInputs()) {
            T result = find(type, input);
            if (result != null) {
                return result;
            }
        }
        return null;
    }

    private static String first(List<String> values) {
        return values.isEmpty() ? null : values.getFirst();
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return new ArrayList<>();
    }

    private enum Shape {
        CHAIN,
        TARGET_STAR,
        SOURCE_STAR
    }

    private record ColumnRef(String side, String column) {}

    private record GraphProjection(
            String targetCollectionName,
            String srcNodeLabel,
            String dstNodeLabel,
            String srcNodeProperty,
            String dstNodeProperty,
            String mapSrcProperties,
            String mapDstProperties,
            String edgeLabel
    ) {}
}