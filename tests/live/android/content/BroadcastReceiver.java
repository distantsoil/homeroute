// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content;
import android.os.Bundle;
public abstract class BroadcastReceiver {
    private Bundle extras;
    public abstract void onReceive(Context context, Intent intent);
    public boolean isOrderedBroadcast() { return true; }
    public Bundle getResultExtras(boolean create) { return extras; }
    public void setResultExtras(Bundle value) { extras = value; }
}
