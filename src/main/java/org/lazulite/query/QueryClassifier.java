package org.lazulite.query;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.apache.calcite.sql.SqlAggFunction;
import org.apache.calcite.sql.SqlBasicCall;
import org.apache.calcite.sql.SqlIdentifier;
import org.apache.calcite.sql.SqlJoin;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.SqlOrderBy;
import org.apache.calcite.sql.SqlSelect;
import org.apache.calcite.sql.parser.SqlParser;

public final class QueryClassifier {
    public static QueryType classify(String sql) {
        SqlNode root;
        try {
            root = SqlParser.create(sql).parseQuery();
        } catch (Exception e) {
            throw new IllegalArgumentException("Unable to parse query with Calcite: " + e.getMessage(), e);
        }
        SqlSelect select = findSelect(root);
        if (select == null) {
            return QueryType.OTHERS;
        }

        boolean aggregateOrWindow = containsAggregateOrWindow(select);
        int joinCount = countJoins(select.getFrom());
        List<String> tableOccurrences = new ArrayList<>();
        collectTables(select.getFrom(), tableOccurrences);
        Set<String> distinctTables = new LinkedHashSet<>(tableOccurrences);

        int tableCount = distinctTables.size();
        boolean selfJoin = tableOccurrences.size() > distinctTables.size();

        if (selfJoin && joinCount >= 1 && tableCount <= 2) {
            return QueryType.GRAPH_LIKE;
        } else if (!aggregateOrWindow && joinCount <= 1) {
            return QueryType.OLTP;
        } else if (aggregateOrWindow && joinCount >= 2) {
            return QueryType.OLAP;
        } else {
            return QueryType.OTHERS;
        }
    }

    public static List<String> tableNames(String sql) {
        SqlNode root;
        try {
            root = SqlParser.create(sql).parseQuery();
        } catch (Exception e) {
            throw new IllegalArgumentException("Unable to parse query with Calcite: " + e.getMessage(), e);
        }
        SqlSelect select = findSelect(root);
        List<String> tables = new ArrayList<>();
        if (select != null) {
            collectTables(select.getFrom(), tables);
        }
        return List.copyOf(new LinkedHashSet<>(tables));
    }

    private static boolean containsAggregateOrWindow(SqlNode node) {
        switch (node) {
            case null -> {
                return false;
            }
            case SqlSelect select -> {
                if (select.getGroup() != null) {
                    return true;
                }
                if (select.getWindowList() != null && !select.getWindowList().isEmpty()) {
                    return true;
                }
                return containsAggregateOrWindow(select.getSelectList())
                        || containsAggregateOrWindow(select.getHaving())
                        || containsAggregateOrWindow(select.getOrderList())
                        || containsAggregateOrWindow(select.getFrom());
            }
            case SqlBasicCall call -> {
                if (call.getOperator() instanceof SqlAggFunction) {
                    return true;
                }
                for (SqlNode operand : call.getOperandList()) {
                    if (containsAggregateOrWindow(operand)) {
                        return true;
                    }
                }
                return false;
            }
            case SqlNodeList list -> {
                for (SqlNode item : list) {
                    if (containsAggregateOrWindow(item)) {
                        return true;
                    }
                }
            }
            default -> {
            }
        }
        return false;
    }

    private static SqlSelect findSelect(SqlNode node) {
        if (node instanceof SqlSelect select) {
            return select;
        }
        if (node instanceof SqlOrderBy orderBy) {
            return findSelect(orderBy.query);
        }
        return null;
    }

    private static int countJoins(SqlNode node) {
        switch (node) {
            case null -> {
                return 0;
            }
            case SqlJoin join -> {
                return 1 + countJoins(join.getLeft()) + countJoins(join.getRight());
            }
            case SqlBasicCall call -> {
                int count = 0;
                for (SqlNode operand : call.getOperandList()) {
                    count += countJoins(operand);
                }
                return count;
            }
            case SqlSelect select -> {
                return countJoins(select.getFrom());
            }
            default -> {
            }
        }
        return 0;
    }

    private static void collectTables(SqlNode node, List<String> out) {
        switch (node) {
            case SqlIdentifier id -> out.add(id.getSimple().toLowerCase(Locale.ROOT));
            case SqlJoin join -> {
                collectTables(join.getLeft(), out);
                collectTables(join.getRight(), out);
            }
            case SqlBasicCall call -> {
                if (call.getOperator().getKind() == SqlKind.AS && call.operandCount() >= 1) {
                    collectTables(call.operand(0), out);
                    return;
                }
                for (SqlNode operand : call.getOperandList()) {
                    collectTables(operand, out);
                }
            }
            case SqlSelect select -> collectTables(select.getFrom(), out);
            case null, default -> {
            }
        }
    }
}