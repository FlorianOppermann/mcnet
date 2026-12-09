package org.bukkit.entity;
public interface Mannequin extends LivingEntity {
  void setProfile(io.papermc.paper.datacomponent.item.ResolvableProfile profile); void setImmovable(boolean i); void setDescription(net.kyori.adventure.text.Component d);
}
