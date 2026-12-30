package org.lazulite.cypher;

import java.util.function.Function;

import org.apache.calcite.rex.RexCall;
import org.apache.calcite.rex.RexInputRef;
import org.apache.calcite.rex.RexLiteral;
import org.apache.calcite.rex.RexNode;
import org.apache.calcite.sql.SqlKind;

public final class RexToCypherTranslator {
    private final Function<RexInputRef, String> inputRefResolver;

    public RexToCypherTranslator(Function<RexInputRef, String> inputRefResolver) {
        this.inputRefResolver = inputRefResolver;
    }

    public String translate(RexNode node) {
        if (node instanceof RexLiteral literal) {
            return literal(literal);
        }
        if (node instanceof RexInputRef inputRef) {
            return inputRefResolver.apply(inputRef);
        }
        if (node instanceof RexCall call) {
            return call(call);
        }
        return node.toString();
    }

    private String call(RexCall call) {
        SqlKind kind = call.getOperator().getKind();
        if (kind == SqlKind.AND || kind == SqlKind.OR) {
            String operator = kind == SqlKind.AND ? " AND " : " OR ";
            return "(" + translate(call.operands.get(0)) + operator + translate(call.operands.get(1)) + ")";
        }
        if (kind == SqlKind.IS_NULL) {
            return translate(call.operands.getFirst()) + " IS NULL";
        }
        if (kind == SqlKind.IS_NOT_NULL) {
            return translate(call.operands.getFirst()) + " IS NOT NULL";
        }

        String operator = binaryOperator(kind);
        if (operator == null) {
            return call.toString();
        }
        if (call.operands.size() == 1) {
            return operator + " " + translate(call.operands.getFirst());
        }
        if (call.operands.size() == 2) {
            return translate(call.operands.get(0)) + " " + operator + " " + translate(call.operands.get(1));
        }
        return call.toString();
    }

    private static String binaryOperator(SqlKind kind) {
        return switch (kind) {
            case EQUALS -> "=";
            case NOT_EQUALS -> "<>";
            case GREATER_THAN -> ">";
            case GREATER_THAN_OR_EQUAL -> ">=";
            case LESS_THAN -> "<";
            case LESS_THAN_OR_EQUAL -> "<=";
            case PLUS -> "+";
            case MINUS -> "-";
            case TIMES -> "*";
            case DIVIDE -> "/";
            default -> null;
        };
    }

    private static String literal(RexLiteral literal) {
        Object value = literal.getValue();
        if (value == null) {
            return "null";
        }
        if (value instanceof Number) {
            return value.toString();
        }
        return CypherBuilder.literal(value);
    }
}