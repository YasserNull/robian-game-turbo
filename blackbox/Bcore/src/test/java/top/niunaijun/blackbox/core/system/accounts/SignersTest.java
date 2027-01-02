package top.niunaijun.blackbox.core.system.accounts;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Which apps are signed by one maker. */
public class SignersTest {
    private static final String[] SERVICES = {"first", "second", "third"};

    @Test
    public void aFormerKeyOfTheOtherCounts() {
        assertTrue(Signers.areOfOneMaker(SERVICES, new String[]{"first"}));
        assertTrue(Signers.areOfOneMaker(new String[]{"first"}, SERVICES));
        assertTrue(Signers.areOfOneMaker(SERVICES, SERVICES));
    }

    @Test
    public void anotherMakerDoesNot() {
        assertFalse(Signers.areOfOneMaker(SERVICES, new String[]{"game"}));
        // Both left a key they once shared.
        assertFalse(Signers.areOfOneMaker(SERVICES, new String[]{"first", "game"}));
    }

    @Test
    public void noSignatureIsNoMatch() {
        assertFalse(Signers.areOfOneMaker(null, SERVICES));
        assertFalse(Signers.areOfOneMaker(SERVICES, new String[0]));
        assertFalse(Signers.areOfOneMaker(new String[0], new String[0]));
    }
}
