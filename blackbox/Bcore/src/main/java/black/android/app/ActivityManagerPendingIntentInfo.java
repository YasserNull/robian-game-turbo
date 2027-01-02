package black.android.app;

import top.niunaijun.blackreflection.annotation.BClassName;
import top.niunaijun.blackreflection.annotation.BField;

/** Since Android 12. */
@BClassName("android.app.ActivityManager$PendingIntentInfo")
public interface ActivityManagerPendingIntentInfo {
    @BField
    String mCreatorPackage();

    @BField
    int mCreatorUid();
}
