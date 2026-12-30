package org.lazulite.cypher;

public final class CypherBuilder {

    public static String backtick(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    public static String node(String variable, String label) {
        return "(" + variable + ":" + label + ")";
    }

    public static String node(String variable, String label, String keyProperty, String keyParam) {
        return "(" + variable + ":" + label + " {" + backtick(keyProperty) + ": $" + keyParam + "})";
    }

    public static String relationshipOnly(String type) {
        return "-[:" + backtick(type) + "]->";
    }

    public static String relationship(String leftVariable, String type, String rightVariable) {
        return "(" + leftVariable + ")-[:" + backtick(type) + "]->(" + rightVariable + ")";
    }

    public static String property(String variable, String property) {
        return variable + "." + backtick(property);
    }

    public static String literal(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number) {
            return value.toString();
        }
        return "'" + value.toString().replace("'", "\\'") + "'";
    }

    public static String match(String pattern) {
        return "MATCH " + pattern;
    }

    public static String returnDistinct(String expression, String alias) {
        return "RETURN DISTINCT " + expression + " AS " + backtick(alias);
    }
}