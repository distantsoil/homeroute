package android.os;
public class AsyncTask {
    public static int caller = -1;
    public static final java.util.concurrent.Executor SERIAL_EXECUTOR = action -> {
        int previous = Binder.callingUid;
        if (caller != -1) Binder.callingUid = caller;
        try { action.run(); } finally { Binder.callingUid = previous; }
    };
}
