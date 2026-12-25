package com.example.types;

/** A drawable shape. */
public sealed interface Shape permits Circle, Square {

    double area();

    default String describe() {
        return "area " + area();
    }
}

/**
 * Circle around a center point.
 *
 * @param radius must be positive
 */
record Circle(Point center, double radius) implements Shape {

    static final double TAU;

    static {
        TAU = 2 * Math.PI;
    }

    /** Rejects invalid radii. */
    Circle {
        if (radius <= 0) {
            throw new IllegalArgumentException("radius");
        }
    }

    Circle(double radius) {
        this(Point.ORIGIN, radius);
    }

    @Override
    public double area() {
        return TAU * radius * radius / 2;
    }
}

enum Operator {
    /** Adds both operands. */
    PLUS("+") {
        @Override
        int apply(int a, int b) {
            return a + b;
        }
    },
    @Deprecated MINUS("-") {
        @Override
        int apply(int a, int b) {
            return a - b;
        }
    };

    private final String symbol;

    Operator(String symbol) {
        this.symbol = symbol;
    }

    abstract int apply(int a, int b);
}

abstract class Registry<K extends Comparable<K>, V>
        extends AbstractMap<K, V>
        implements Closeable {

    private final Map<K, V> entries = new HashMap<>();

    // Registries start with the built-in entries
    {
        entries.putAll(defaults());
    }

    protected abstract Map<K, V> defaults();

    /// Mutable *cache* entry.
    /// @param <T> unused
    static class Entry<T> {
        int hits;
    }
}

/**
 * Reads {@link Shape shapes} written by {@link Shape#describe()}.
 * <p>
 * Yields an {@code Optional<Shape>} for <b>every</b> line,<br>
 * even if <code>width &lt; 0 &amp;&amp; strict</code>.
 */
final class ShapeReader {

    boolean strict; // NOPMD
    int line; // starts at 1
}
