package android.net;

import java.util.Objects;

/**
 * Minimal compile/runtime stand-in for the lightweight SecureHttpDataSource JVM harness.
 * Only the surface used by Media3's DataSpec and SecureHttpDataSource is implemented.
 */
public final class Uri {
    private final String value;

    private Uri(String value) {
        this.value = value;
    }

    public static Uri parse(String value) {
        return value == null ? null : new Uri(value);
    }

    @Override
    public String toString() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Uri && Objects.equals(value, ((Uri) other).value);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(value);
    }
}
