package android.content.res;

import java.io.IOException;
import java.io.InputStream;

/** JVM stand-in for the Android class: a test overrides open(). */
public class AssetManager {
    public InputStream open(String fileName) throws IOException {
        throw new IOException("Stub: no asset " + fileName);
    }
}
