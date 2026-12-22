package net.augustus.stream;

import java.nio.ByteBuffer;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.GL11;

final class CleanFramebuffer extends Framebuffer {
   private static final int FRAMEBUFFER_BINDING = 0x8CA6;
   private static final int TEXTURE_BINDING = 0x8069;
   private static final int RGBA8 = 0x8058;
   private static final int CLAMP_TO_EDGE = 0x812F;

   CleanFramebuffer(int width, int height) {
      super(width, height, false);
   }

   @Override
   public void createBindFramebuffer(int width, int height) {
      this.framebufferWidth = width;
      this.framebufferHeight = height;
      this.framebufferTextureWidth = width;
      this.framebufferTextureHeight = height;

      if (!OpenGlHelper.isFramebufferEnabled()) {
         return;
      }

      int previousFramebuffer = GL11.glGetInteger(FRAMEBUFFER_BINDING);
      int previousTexture = GL11.glGetInteger(TEXTURE_BINDING);

      this.framebufferObject = OpenGlHelper.glGenFramebuffers();
      this.framebufferTexture = GL11.glGenTextures();

      GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.framebufferTexture);
      GL11.glTexParameterf(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
      GL11.glTexParameterf(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
      GL11.glTexParameterf(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, (float)CLAMP_TO_EDGE);
      GL11.glTexParameterf(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, (float)CLAMP_TO_EDGE);
      GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, RGBA8, width, height, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer)null);

      OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, this.framebufferObject);
      OpenGlHelper.glFramebufferTexture2D(
         OpenGlHelper.GL_FRAMEBUFFER, OpenGlHelper.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, this.framebufferTexture, 0
      );

      if (OpenGlHelper.glCheckFramebufferStatus(OpenGlHelper.GL_FRAMEBUFFER) != OpenGlHelper.GL_FRAMEBUFFER_COMPLETE) {
         this.deleteFramebuffer();
         OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, previousFramebuffer);
         GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
         throw new IllegalStateException("StreamProof framebuffer is incomplete");
      }

      OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, previousFramebuffer);
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
   }

   @Override
   public void deleteFramebuffer() {
      if (!OpenGlHelper.isFramebufferEnabled()) {
         return;
      }

      int previousFramebuffer = GL11.glGetInteger(FRAMEBUFFER_BINDING);

      if (this.framebufferTexture > -1) {
         GL11.glDeleteTextures(this.framebufferTexture);
         this.framebufferTexture = -1;
      }

      if (this.framebufferObject > -1) {
         OpenGlHelper.glDeleteFramebuffers(this.framebufferObject);
         this.framebufferObject = -1;
      }

      OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, previousFramebuffer);
   }
}
