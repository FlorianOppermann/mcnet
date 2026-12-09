package io.papermc.paper.registry.data.dialog.input;
public interface TextDialogInput extends DialogInput {
  interface Builder { Builder width(int width); Builder initial(String initial); Builder maxLength(int maxLength); TextDialogInput build(); }
}
