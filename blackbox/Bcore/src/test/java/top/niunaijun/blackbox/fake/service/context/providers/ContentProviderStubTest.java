package top.niunaijun.blackbox.fake.service.context.providers;

import static org.junit.Assert.assertArrayEquals;

import android.os.IBinder;
import android.os.IInterface;

import org.junit.Test;

/** Only the caller's package is replaced: the other strings are the guest's request. */
public class ContentProviderStubTest {
    private static final String HOST = "the.host";

    /** Shapes from IContentProvider: Android 6 to 10, Android 11, and Android 12 and later. */
    public interface Provider extends IInterface {
        String openFile(String callingPkg, Object uri, String mode);

        String openFile(String callingPkg, String attributionTag, Object uri, String mode);

        String openFile(Object attributionSource, Object uri, String mode);

        String[] getStreamTypes(Object uri, String mimeTypeFilter);

        String applyBatch(Object attributionSource, String authority, Object operations);
    }

    private static final class Recorder implements Provider {
        Object[] got;

        private String got(Object... args) {
            got = args;
            return null;
        }

        @Override public String openFile(String pkg, Object uri, String mode) { return got(pkg, uri, mode); }

        @Override public String openFile(String pkg, String tag, Object uri, String mode) { return got(pkg, tag, uri, mode); }

        @Override public String openFile(Object source, Object uri, String mode) { return got(source, uri, mode); }

        @Override public String[] getStreamTypes(Object uri, String filter) { got(uri, filter); return null; }

        @Override public String applyBatch(Object source, String authority, Object operations) { return got(source, authority, operations); }

        @Override public IBinder asBinder() { return null; }
    }

    private final Recorder recorder = new Recorder();
    private final Provider provider = (Provider) new ContentProviderStub().wrapper(recorder, HOST);
    private final Integer uri = 1;
    private final Integer source = 2;

    @Test
    public void modeIsKept() {
        provider.openFile("a.guest", uri, "r");
        assertArrayEquals(new Object[]{HOST, uri, "r"}, recorder.got);
        provider.openFile("a.guest", "tag", uri, "rw");
        assertArrayEquals(new Object[]{HOST, "tag", uri, "rw"}, recorder.got);
        provider.openFile(source, uri, "r");
        assertArrayEquals(new Object[]{source, uri, "r"}, recorder.got);
    }

    @Test
    public void typeAndAuthorityAreKept() {
        provider.getStreamTypes(uri, "image/*");
        assertArrayEquals(new Object[]{uri, "image/*"}, recorder.got);
        provider.applyBatch(source, "a.guest.files", uri);
        assertArrayEquals(new Object[]{source, "a.guest.files", uri}, recorder.got);
    }
}
