package org.lazulite.query;

import java.util.List;
import java.util.Locale;

import org.apache.calcite.rel.RelNode;
import org.apache.calcite.rel.RelRoot;
import org.apache.calcite.rel.type.RelDataType;
import org.apache.calcite.rel.type.RelDataTypeFactory;
import org.apache.calcite.schema.SchemaPlus;
import org.apache.calcite.schema.impl.AbstractTable;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.type.SqlTypeName;
import org.apache.calcite.tools.FrameworkConfig;
import org.apache.calcite.tools.Frameworks;
import org.apache.calcite.tools.Planner;

import org.lazulite.architecture.ArchitectureModels.ArchitectureSnapshot;
import org.lazulite.architecture.ArchitectureModels.CollectionNode;

public final class CalciteRelPlanner {
    public RelNode plan(String sql, ArchitectureSnapshot snapshot) {
        SchemaPlus rootSchema = Frameworks.createRootSchema(true);
        for (CollectionNode collection : snapshot.collections()) {
            if (!"TABLE".equals(collection.kind())) {
                continue;
            }
            rootSchema.add(collection.name(), table(collection));
            rootSchema.add(collection.name().toUpperCase(Locale.ROOT), table(collection));
        }

        FrameworkConfig config = Frameworks.newConfigBuilder()
                .defaultSchema(rootSchema)
                .build();
        try (Planner planner = Frameworks.getPlanner(config)) {
            SqlNode parsed = planner.parse(sql);
            SqlNode validated = planner.validate(parsed);
            RelRoot root = planner.rel(validated);
            return root.rel;
        } catch (Exception e) {
            throw new IllegalArgumentException("Calcite planning failed: " + e.getMessage(), e);
        }
    }

    private static AbstractTable table(CollectionNode collection) {
        return new AbstractTable() {
            @Override
            public RelDataType getRowType(RelDataTypeFactory typeFactory) {
                RelDataTypeFactory.Builder builder = typeFactory.builder();
                List<String> fields = stringList(collection.properties().get("fields"));
                List<String> types = stringList(collection.properties().get("types"));
                for (int i = 0; i < fields.size(); i++) {
                    builder.add(fields.get(i).toUpperCase(Locale.ROOT), sqlType(typeFactory, i < types.size() ? types.get(i) : "string"));
                }
                return builder.build();
            }
        };
    }

    private static RelDataType sqlType(RelDataTypeFactory typeFactory, String type) {
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "long", "bigint", "int8" -> typeFactory.createSqlType(SqlTypeName.BIGINT);
            case "integer", "int", "int2", "int4", "smallint" -> typeFactory.createSqlType(SqlTypeName.INTEGER);
            case "double", "float", "float4", "float8", "real" -> typeFactory.createSqlType(SqlTypeName.DOUBLE);
            case "boolean", "bool" -> typeFactory.createSqlType(SqlTypeName.BOOLEAN);
            default -> typeFactory.createSqlType(SqlTypeName.VARCHAR);
        };
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }
}