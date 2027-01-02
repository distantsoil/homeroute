// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.content;
import android.os.Bundle;
public abstract class BroadcastReceiver {
    private Bundle extras;
    public abstract void onReceive(Context context, Intent intent);
    public boolean isOrderedBroadcast() { return true; }
    public Bundle getResultExtras(boolean create) { return extras; }
    public void setResultExtras(Bundle value) { extras = value; }
}
