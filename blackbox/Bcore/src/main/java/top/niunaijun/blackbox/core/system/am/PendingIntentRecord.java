package top.niunaijun.blackbox.core.system.am;

import android.app.PendingIntent;
import android.content.Intent;

import java.util.Objects;


public class PendingIntentRecord {
    public int uid;
    public String packageName;
    /** The flags it was made with. */
    public int flags;
    /** The screen it opens; null for a broadcast, a service or several screens. */
    public Intent activity;

    /** The intent to open that screen with, after the sender's changes, as far as the maker allows them. */
    public Intent getActivity(Intent fillIn, int flagsMask, int flagsValues) {
        if (activity == null) return null;
        Intent intent = new Intent(activity);
        if ((flags & PendingIntent.FLAG_IMMUTABLE) == 0) {
            if (fillIn != null) intent.fillIn(fillIn, flags);
            // Access to files is for the maker to give.
            int mask = flagsMask & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            intent.setFlags((intent.getFlags() & ~mask) | (flagsValues & mask));
        }
        return intent;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PendingIntentRecord)) return false;
        PendingIntentRecord that = (PendingIntentRecord) o;
        return uid == that.uid &&
                Objects.equals(packageName, that.packageName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uid, packageName);
    }
}
