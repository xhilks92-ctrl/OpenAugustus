package net.augustus.utils;

import net.augustus.utils.input.KeyboardInputUtil;
import org.lwjgl.input.Keyboard;

public final class SteveView {
   private static volatile boolean enabled;
   private static boolean wasDown;

   private SteveView() {
   }

   public static boolean isEnabled() {
      return enabled;
   }

   public static boolean tick(boolean allowed) {
      boolean down = KeyboardInputUtil.isKeyDown(Keyboard.KEY_K);
      boolean toggled = allowed && down && !wasDown;
      wasDown = down;
      if (toggled) {
         enabled = !enabled;
      }

      return toggled;
   }

   public static String message() {
      return enabled ? "Steve-Ansicht: AN" : "Steve-Ansicht: AUS";
   }
}
