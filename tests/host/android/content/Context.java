// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
/** Host capture file and broadcast boundary; no Android runtime or permissions. */
public class Context {
    public static final int MODE_PRIVATE=0;
    public File filesDir;
    public boolean failWrite;
    public Context getApplicationContext() { return null; }
    public File getFilesDir() { return filesDir; }
    public void sendBroadcast(Intent intent) { throw new AssertionError("Unexpected host broadcast"); }
    public FileOutputStream openFileOutput(String name, int mode) throws FileNotFoundException {
        if (failWrite) throw new FileNotFoundException("Test write refused");
        return new FileOutputStream(new File(filesDir,name));
    }
}
