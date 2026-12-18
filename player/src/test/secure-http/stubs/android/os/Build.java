package android.os;

/** Compile/runtime stand-in for Media3's static initializers in the JVM harness. */
public final class Build {
    public static final String DEVICE = "stub";
    public static final String MANUFACTURER = "stub";
    public static final String MODEL = "stub";

    private Build() {
    }

    public static final class VERSION {
        public static final int SDK_INT = 34;

        private VERSION() {
        }
    }
}
