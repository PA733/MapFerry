package android.icu.util;

/** The transport fixture only needs a nonempty formatted value in the response. */
public record Measure(Number number, MeasureUnit unit) {}
