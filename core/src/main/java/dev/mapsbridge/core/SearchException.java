package dev.mapsbridge.core;

import java.io.IOException;

/** Safe to present to the user. Does not include URLs, key values or remote error descriptions. */
public final class SearchException extends IOException {
    SearchException(String message) {
        super(message);
    }
}
