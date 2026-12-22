package net.augustus.stream;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLContext;

final class FramebufferCopy {
   private static final int COLOR_ATTACHMENT0 = 0x8CE0;

   private FramebufferCopy() {
   }

   static boolean supported() {
      return OpenGlHelper.isFramebufferEnabled() && GLContext.getCapabilities().GL_ARB_framebuffer_object;
   }

   static void copy(Framebuffer source, Framebuffer destination) {
      copy(source, destination, 0, 0, source.framebufferWidth, source.framebufferHeight);
   }

   static void copy(Framebuffer source, Framebuffer destination, int x, int y, int width, int height) {
      if (source == null || destination == null || width <= 0 || height <= 0) {
         return;
      }

      if (x < 0 || y < 0 || x + width > source.framebufferWidth || y + height > source.framebufferHeight) {
         return;
      }

      int previousRead = GL11.glGetInteger(ARBFramebufferObject.GL_READ_FRAMEBUFFER_BINDING);
      int previousDraw = GL11.glGetInteger(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER_BINDING);
      boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
      if (scissor) {
         GL11.glDisable(GL11.GL_SCISSOR_TEST);
      }

      int sourceY = source.framebufferHeight - (y + height);
      int destinationY = destination.framebufferHeight - (y + height);
      ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_READ_FRAMEBUFFER, source.framebufferObject);
      ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER, destination.framebufferObject);
      int previousReadBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
      GL11.glReadBuffer(COLOR_ATTACHMENT0);
      ARBFramebufferObject.glBlitFramebuffer(
         x, sourceY, x + width, sourceY + height,
         x, destinationY, x + width, destinationY + height,
         GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST
      );
      GL11.glReadBuffer(previousReadBuffer);
      ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_READ_FRAMEBUFFER, previousRead);
      ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_DRAW_FRAMEBUFFER, previousDraw);
      if (scissor) {
         GL11.glEnable(GL11.GL_SCISSOR_TEST);
      }
   }
}
