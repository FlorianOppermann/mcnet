package de.oppermann.mcnet.testsupport;

import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.lang.reflect.Proxy;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import org.slf4j.Logger;
import org.slf4j.helpers.NOPLogger;

/** Kleine Helfer für alle Tests. */
public final class TestSupport {
  /** Logger, der nichts ausgibt. */
  public static final Logger LOG = NOPLogger.NOP_LOGGER;

  private TestSupport() {
  }

  /** Meldung der {@link UserException}, die der Aufruf wirft – null, wenn er durchläuft. */
  public static String errorOf(Callable<?> call) {
    try {
      call.call();
      return null;
    } catch (UserException e) {
      return e.getMessage();
    } catch (ExecutionException e) {
      return Msg.unwrap(e).getMessage();
    } catch (Exception e) {
      return "EX " + e;
    }
  }

  /** Scheduler, der Aufgaben annimmt und nie ausführt (Tests rufen die Ticks selbst auf). */
  public static Scheduler scheduler() {
    ScheduledTask task = fake(ScheduledTask.class, null);
    Scheduler.TaskBuilder[] builder = new Scheduler.TaskBuilder[1];
    builder[0] = fake(Scheduler.TaskBuilder.class, m -> m.getName().equals("schedule") ? task : builder[0]);
    return fake(Scheduler.class, m -> m.getName().equals("buildTask") ? builder[0] : null);
  }

  /** Attrappe für ein Interface: jede Methode liefert, was {@code answer} sagt (null = nichts). */
  @SuppressWarnings("unchecked")
  public static <T> T fake(Class<T> type, java.util.function.Function<java.lang.reflect.Method, Object> answer) {
    return (T) Proxy.newProxyInstance(TestSupport.class.getClassLoader(), new Class<?>[] {type}, (o, m, a) -> switch (m.getName()) {
      case "hashCode" -> System.identityHashCode(o);
      case "equals" -> o == a[0];
      case "toString" -> "Fake" + type.getSimpleName();
      default -> answer == null ? null : answer.apply(m);
    });
  }
}
