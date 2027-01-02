package top.niunaijun.blackbox.test;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileDescriptor;
import java.util.UUID;

import top.niunaijun.blackbox.core.NativeCore;

import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class NativeExternalDataRedirectTest {
    @Test
    public void nativeDirectoryAndFileOperationsUseVirtualDestination() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String token = "native-external-" + UUID.randomUUID().toString().replace("-", "");
        File destination = new File(context.getCacheDir(), token);
        assertTrue("could not create test destination", destination.mkdirs());

        String guestRoot = "/storage/emulated/0/Android/data/com.chucklefish.stardewvalley/" + token;
        try {
            // Models IOCore.addRedirect for a virtual app. Native .NET and game runtimes call
            // libc directly and must see the same per-guest destination as Java File calls.
            NativeCore.addIORule(guestRoot, destination.getAbsolutePath());

            String guestDirectory = guestRoot + "/files";
            Os.mkdir(guestDirectory, 0700);
            File expectedDirectory = new File(destination, "files");
            assertTrue("native mkdir did not reach the virtual destination", expectedDirectory.isDirectory());

            String guestFile = guestDirectory + "/save.dat";
            FileDescriptor descriptor = Os.open(
                    guestFile, OsConstants.O_CREAT | OsConstants.O_WRONLY | OsConstants.O_TRUNC, 0600);
            Os.close(descriptor);
            assertTrue("native open did not create the virtual file", new File(expectedDirectory, "save.dat").isFile());
        } finally {
            new File(destination, "files/save.dat").delete();
            new File(destination, "files").delete();
            destination.delete();
        }
    }
}
