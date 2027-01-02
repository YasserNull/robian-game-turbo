package top.niunaijun.jnihook.jni;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.lang.reflect.Modifier;

/**
 * JniHook::InitJniHook looks in ART's memory for exactly these access flags on both methods and both
 * fields. With another flag on one of them it finds nothing and turns every Java native hook off.
 */
public class JniHookLayoutTest {
    private static final int SHARED = Modifier.PUBLIC | Modifier.STATIC | Modifier.FINAL;

    @Test
    public void bothMethodsHaveTheFlagsLookedFor() throws Exception {
        for (String name : new String[]{"nativeOffset", "nativeOffset2"}) {
            assertEquals(name, SHARED | Modifier.NATIVE, JniHook.class.getDeclaredMethod(name).getModifiers());
        }
    }

    @Test
    public void bothFieldsHaveTheFlagsLookedFor() throws Exception {
        for (String name : new String[]{"NATIVE_OFFSET", "NATIVE_OFFSET_2"}) {
            assertEquals(name, SHARED, JniHook.class.getDeclaredField(name).getModifiers());
        }
    }
}
