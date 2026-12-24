package android.content;

import android.content.pm.PackageManager;
import android.content.res.AssetManager;

import java.io.File;

/** JVM stand-in for the Android class: only what DTCDatabase calls. See ../../../README.md. */
public abstract class Context {
    public abstract Context getApplicationContext();

    public abstract File getDatabasePath(String name);

    public abstract AssetManager getAssets();

    public abstract PackageManager getPackageManager();

    public abstract String getPackageName();
}
