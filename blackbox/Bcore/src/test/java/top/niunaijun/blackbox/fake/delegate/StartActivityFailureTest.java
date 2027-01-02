package top.niunaijun.blackbox.fake.delegate;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

import org.junit.Test;

/** A screen that cannot be opened must fail in the guest as Android fails it. */
public class StartActivityFailureTest {
    /** Stands for Android's own, whose execStartActivity the SDK does not show. */
    public static class Base extends Instrumentation {
        Throwable failure;
        Intent started;

        public ActivityResult execStartActivity(Context who, IBinder context, IBinder token, Activity target,
                                                Intent intent, int requestCode, Bundle options) throws Throwable {
            started = intent;
            if (failure != null) throw failure;
            return null;
        }
    }

    /** A maker's own, which does not replace the method. */
    public static class Makers extends Base {
    }

    private static BaseInstrumentationDelegate over(Base base) {
        BaseInstrumentationDelegate delegate = new BaseInstrumentationDelegate();
        delegate.mBaseInstrumentation = base;
        return delegate;
    }

    private static void start(Base base, Intent intent) throws Throwable {
        over(base).execStartActivity(null, null, null, (Activity) null, intent, -1, null);
    }

    @Test
    public void theIntentReachesAndroid() throws Throwable {
        for (Base base : new Base[]{new Base(), new Makers()}) {
            Intent intent = new Intent();
            start(base, intent);
            assertSame(intent, base.started);
        }
    }

    @Test
    public void androidsErrorReachesTheGuest() {
        for (Throwable failure : new Throwable[]{new ActivityNotFoundException(), new SecurityException(), new StackOverflowError()}) {
            Base base = new Makers();
            base.failure = failure;
            try {
                start(base, new Intent());
            } catch (Throwable caught) {
                assertSame(failure, caught);
                continue;
            }
            fail("the failure was lost");
        }
    }

    @Test(expected = NoSuchMethodException.class)
    public void aMissingMethodIsNotHidden() throws Throwable {
        over(new Base()).execStartActivity(null, null, null, "who", new Intent(), -1, null);
    }
}
