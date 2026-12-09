package net.kyori.adventure.text.event;
import net.kyori.adventure.audience.Audience;
public interface ClickCallback<T extends Audience> {
  void accept(T audience);
  interface Options {
    static Builder builder() { throw new UnsupportedOperationException(); }
    interface Builder extends net.kyori.adventure.builder.AbstractBuilder<Options> {
      Builder uses(int useCount);
      Builder lifetime(java.time.temporal.TemporalAmount duration);
    }
  }
}
