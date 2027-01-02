// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content;
import android.os.IBinder;
public interface ServiceConnection {
    void onServiceConnected(ComponentName name, IBinder service);
    void onServiceDisconnected(ComponentName name);
}
