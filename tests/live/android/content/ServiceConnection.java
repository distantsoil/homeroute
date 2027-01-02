// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.content;
import android.os.IBinder;
public interface ServiceConnection {
    void onServiceConnected(ComponentName name, IBinder service);
    void onServiceDisconnected(ComponentName name);
}
