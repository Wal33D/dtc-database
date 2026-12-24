package android.content.pm;

/** JVM stand-in for the Android class: only what DTCDatabase calls. */
public abstract class PackageManager {
    public abstract PackageInfo getPackageInfo(String packageName, int flags) throws NameNotFoundException;

    public static class NameNotFoundException extends Exception {
        public NameNotFoundException(String name) {
            super(name);
        }
    }
}
