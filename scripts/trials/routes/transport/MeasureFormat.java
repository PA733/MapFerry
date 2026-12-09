package android.icu.text;

import android.icu.util.Measure;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/** Locale-specific distance and duration formatting is exercised on Android. */
public final class MeasureFormat {
    public enum FormatWidth { SHORT, WIDE }

    public static MeasureFormat getInstance(Locale locale, FormatWidth width) { return new MeasureFormat(); }

    public String formatMeasures(Measure... measures) {
        return Arrays.stream(measures).map(m -> m.number().toString()).collect(Collectors.joining(" "));
    }
}
