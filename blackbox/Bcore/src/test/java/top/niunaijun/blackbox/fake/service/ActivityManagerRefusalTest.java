package top.niunaijun.blackbox.fake.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.List;

/** What a guest gets when Android refuses a call of IActivityManager. */
public class ActivityManagerRefusalTest {
    public interface Service {
        void setProcessLimit(int max);

        void startWatchingCpu();

        List<String> getRecentTasks();

        boolean bindBackupAgent(String packageName);

        boolean stopServiceToken(String name);

        boolean isUserRunning(int user);

        int startActivity(String intent);

        int getProcessLimit();

        String startService(String intent);
    }

    private final SecurityException refused = new SecurityException("not yours");
    private final Service service = (Service) Proxy.newProxyInstance(Service.class.getClassLoader(),
            new Class<?>[]{Service.class}, (proxy, method, args) -> IActivityManagerProxy.answerRefusal(method, refused));

    @Test
    public void emptyAnswersWhereTheyFit() {
        service.setProcessLimit(1);
        service.startWatchingCpu();
        assertNull(service.getRecentTasks());
        assertEquals(false, service.bindBackupAgent("a.b"));
        assertEquals(true, service.stopServiceToken("a.b"));
    }

    @Test
    public void androidsExceptionElsewhere() {
        refusedBy(() -> service.startActivity("a"));
        refusedBy(() -> service.startService("a"));
        refusedBy(service::getProcessLimit);
        refusedBy(() -> service.isUserRunning(0));
    }

    private void refusedBy(Runnable call) {
        try {
            call.run();
        } catch (SecurityException error) {
            assertSame(refused, error);
            return;
        }
        fail("the refusal was lost");
    }
}
