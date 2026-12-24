# Android wrapper tests on the JVM

`sh java/run-tests.sh` compiles the real `DTCDatabase.java` and
`DatabaseInstaller.java` from `dtc-database-android/src/main/java` together
with the two folders here, and runs the shared lookup cases
(`tests/lookup_cases.json`) against the database in the module's assets. It
then runs the module's JUnit tests (`dtc-database-android/src/test`, the ones
Gradle runs as `:dtc-database-android:testReleaseUnitTest`) against the same
compiled classes. No Android SDK, Gradle, device or emulator is needed; JUnit
4.13.2 is fetched once into `java/build/`, like the sqlite-jdbc driver.

- `stubs/` holds stand-ins for the few Android classes the wrapper uses
  (`Context`, `AssetManager`, `PackageManager`, `PackageInfo`, `Cursor`,
  `SQLiteDatabase`, `SQLiteOpenHelper`). They have the same names and method
  signatures as the platform classes and only the methods the wrapper calls.
  `SQLiteDatabase` runs its queries through the sqlite-jdbc driver the Java
  wrapper's tests already use, and binds every argument as text, as
  `rawQuery` does on Android.
- `test/` holds `AndroidLookupCasesTest`, a plain `main` like
  `java/LookupCasesTest`.

This folder is not part of the Gradle build and is not packaged in the library.

What it does not check: Android's own SQLite build, the real asset and
package-manager calls, and behaviour on a device. The instrumented tests in
`dtc-database-android/src/androidTest` cover those and need a device or an
emulator (`gradle :dtc-database-android:connectedDebugAndroidTest`).
