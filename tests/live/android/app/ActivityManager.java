// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.app;
import android.content.ComponentName;
public class ActivityManager {
    public static class RunningTaskInfo { public ComponentName topActivity = new ComponentName("home", "Main"); }
    public final RunningTaskInfo top = new RunningTaskInfo();
    public java.util.List<RunningTaskInfo> getRunningTasks(int count) { return java.util.Collections.singletonList(top); }
}
