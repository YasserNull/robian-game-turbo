package top.niunaijun.blackbox.proxy.record;

import android.content.Intent;


public class ProxyPendingRecord {
    private static final String USER_ID = "_B_|_P_user_id_";
    private static final String TARGET = "_B_|_P_target_";
    private static final String TYPE = "_B_|_P_type_";

    public int mUserId;
    public Intent mTarget;
    /** What it is for, one of ActivityManagerCompat.INTENT_SENDER_*. */
    public int mType;

    public ProxyPendingRecord(Intent target, int userId, int type) {
        mUserId = userId;
        mTarget = target;
        mType = type;
    }

    public static void saveStub(Intent shadow, Intent target, int userId, int type) {
        shadow.putExtra(USER_ID, userId);
        shadow.putExtra(TARGET, target);
        shadow.putExtra(TYPE, type);
    }

    public static ProxyPendingRecord create(Intent intent) {
        int userId = intent.getIntExtra(USER_ID, 0);
        Intent target = intent.getParcelableExtra(TARGET);
        return new ProxyPendingRecord(target, userId, intent.getIntExtra(TYPE, 0));
    }

    /** The guest's intent, with what the sender of the pending intent added to [received]. */
    public Intent fillIn(Intent received) {
        Intent added = new Intent(received);
        // Ours, which Android had to match and to find the host with.
        added.setAction(null).setComponent(null).setPackage(null);
        added.removeExtra(USER_ID);
        added.removeExtra(TARGET);
        added.removeExtra(TYPE);
        Intent target = new Intent(mTarget);
        target.fillIn(added, 0);
        return target;
    }

    @Override
    public String toString() {
        return "ProxyPendingActivityRecord{" +
                "mUserId=" + mUserId +
                ", mTarget=" + mTarget +
                ", mType=" + mType +
                '}';
    }
}
