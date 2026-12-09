package io.papermc.paper.datacomponent.item;
public interface ResolvableProfile {
  static Builder resolvableProfile() { throw new UnsupportedOperationException(); }
  interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<ResolvableProfile> { Builder name(String name); }
}
