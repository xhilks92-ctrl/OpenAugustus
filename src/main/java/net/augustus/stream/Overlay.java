package net.augustus.stream;

import net.augustus.ClientManagers;
import net.minecraft.client.shader.Framebuffer;

interface Overlay {
   boolean isUsable();

   void update(Framebuffer source, int frameWidth, int frameHeight, int x, int y, int width, int height, long now);

   void hide();

   static long fullFrameInterval() {
      try {
         double fps = ClientManagers.moduleManager.clickGui.streamProofFps.getValue();
         if (fps > 0.0) {
            return Math.max(4_000_000L, (long)(1_000_000_000.0 / fps) - 1_000_000L);
         }
      } catch (Throwable ignored) {
      }

      return 30_000_000L;
   }
}
